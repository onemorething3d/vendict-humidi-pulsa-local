"""Numbers: left/right mist level (bounds from the node config)."""

from __future__ import annotations

from homeassistant.components.number import NumberEntity, NumberMode
from homeassistant.const import PERCENTAGE
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import P_MIST_LEFT, P_MIST_RIGHT
from .coordinator import PulsaConfigEntry
from .entity import PulsaEntity, params_for

MIST_DEFAULTS = (10.0, 100.0, 5.0)  # used only when the device reports no bounds


async def async_setup_entry(
    hass: HomeAssistant, entry: PulsaConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    coordinator = entry.runtime_data
    async_add_entities(PulsaNumber(coordinator, p) for p in params_for(coordinator, "number"))


class PulsaNumber(PulsaEntity, NumberEntity):
    _attr_mode = NumberMode.SLIDER

    def __init__(self, coordinator, param) -> None:
        super().__init__(coordinator, param)
        mist = param.name in (P_MIST_LEFT, P_MIST_RIGHT)
        lo, hi, step = MIST_DEFAULTS if mist else (0.0, 100.0, 1.0)
        self._attr_native_min_value = float(param.min) if param.min is not None else lo
        self._attr_native_max_value = float(param.max) if param.max is not None else hi
        self._attr_native_step = float(param.step) if param.step else step
        if mist:
            self._attr_native_unit_of_measurement = PERCENTAGE
            self._attr_icon = "mdi:weather-fog"

    @property
    def native_value(self) -> float | None:
        try:
            return float(self.raw) if self.raw is not None else None
        except (TypeError, ValueError):
            return None

    async def async_set_native_value(self, value: float) -> None:
        dt = (self.param.data_type or "int").lower()
        await self._set(float(value) if dt == "float" else int(round(value)))
