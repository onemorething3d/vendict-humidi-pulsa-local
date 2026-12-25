"""Base entity and the param → platform mapping."""

from __future__ import annotations

import re
from typing import Any

from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.update_coordinator import CoordinatorEntity

from .const import (
    DEFAULT_NAME,
    DOMAIN,
    IGNORED_PARAMS,
    LIGHT_PARAMS,
    MANUFACTURER,
    MODEL,
    P_BATTERY,
    P_BATTERY_SAVER,
    P_CHARGING,
    P_LIGHT_MODE,
    P_MIST_CHANNEL,
    P_MIST_LEFT,
    P_MIST_PRESET,
    P_MIST_RIGHT,
    P_POWER,
    P_UV,
    P_WATER_LOW,
)
from .coordinator import PulsaCoordinator
from .protocomm import ParamMeta

# param name -> (platform, translation_key)
KNOWN: dict[str, tuple[str, str]] = {
    P_POWER: ("switch", "power"),
    P_UV: ("switch", "uv_sterilize"),
    P_BATTERY_SAVER: ("switch", "battery_saver"),
    P_MIST_LEFT: ("number", "mist_level_left"),
    P_MIST_RIGHT: ("number", "mist_level_right"),
    P_MIST_CHANNEL: ("select", "mist_channel"),
    P_LIGHT_MODE: ("select", "light_mode"),
    P_MIST_PRESET: ("select", "mist_preset"),
    P_BATTERY: ("sensor", "battery"),
    P_CHARGING: ("binary_sensor", "charging"),
    P_WATER_LOW: ("binary_sensor", "water_low"),
}


def slug(text: str) -> str:
    return re.sub(r"[^a-z0-9]+", "_", text.lower()).strip("_")


def platform_for(p: ParamMeta) -> str | None:
    """Platform for a param, based on its known role or its metadata."""
    if p.name in IGNORED_PARAMS or p.name in LIGHT_PARAMS:
        return None
    dt = (p.data_type or "").lower()
    if p.name in KNOWN:
        platform = KNOWN[p.name][0]
        # A "select" param without valid_strs but with numeric bounds is a number.
        if platform == "select" and not p.valid_strs:
            return "number" if dt in ("int", "float") else None
        return platform
    if dt == "bool":
        return "switch" if p.writable else "binary_sensor"
    if dt in ("int", "float"):
        return "number" if p.writable and p.min is not None and p.max is not None else "sensor"
    if dt == "string" and p.valid_strs and p.writable:
        return "select"
    if dt == "string":
        return "sensor"
    return None


def params_for(coordinator: PulsaCoordinator, platform: str) -> list[ParamMeta]:
    return [p for p in coordinator.device.params.values() if platform_for(p) == platform]


def truthy(value: Any) -> bool | None:
    if value is None:
        return None
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)):
        return value != 0
    return str(value).strip().lower() in ("1", "true", "on", "yes", "low", "charging")


class PulsaEntity(CoordinatorEntity[PulsaCoordinator]):
    """One RainMaker param of the Pulsa."""

    _attr_has_entity_name = True

    def __init__(self, coordinator: PulsaCoordinator, param: ParamMeta | None, key: str | None = None) -> None:
        super().__init__(coordinator)
        self.param = param
        name = param.name if param else (key or "entity")
        node = coordinator.node_id or coordinator.config_entry.entry_id
        self._attr_unique_id = f"{node}_{slug(coordinator.device_name)}_{slug(key or name)}"
        known = KNOWN.get(name) if param else None
        if known:
            self._attr_translation_key = known[1]
        elif param is not None:
            self._attr_name = param.name
            self._attr_entity_registry_enabled_default = False
        info = coordinator.meta.info if coordinator.meta else {}
        self._attr_device_info = DeviceInfo(
            identifiers={(DOMAIN, node)},
            manufacturer=MANUFACTURER,
            model=MODEL,
            name=DEFAULT_NAME,
            sw_version=info.get("fw_version"),
            serial_number=coordinator.node_id,
        )

    @property
    def raw(self) -> Any:
        return self.coordinator.value(self.param.name) if self.param else None

    @property
    def available(self) -> bool:
        if not super().available:
            return False
        return self.param is None or self.raw is not None

    async def _set(self, value: Any) -> None:
        assert self.param is not None
        await self.coordinator.async_set_values({self.param.name: value})
