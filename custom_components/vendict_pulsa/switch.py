"""Switches: Power, UV Sterilize, Battery Saver (+ any other writable bool)."""

from __future__ import annotations

from typing import Any

from homeassistant.components.switch import SwitchEntity
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import P_POWER
from .coordinator import PulsaConfigEntry
from .entity import PulsaEntity, params_for, truthy


async def async_setup_entry(
    hass: HomeAssistant, entry: PulsaConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    coordinator = entry.runtime_data
    async_add_entities(PulsaSwitch(coordinator, p) for p in params_for(coordinator, "switch"))


class PulsaSwitch(PulsaEntity, SwitchEntity):
    @property
    def is_on(self) -> bool | None:
        return truthy(self.raw)

    @property
    def icon(self) -> str | None:
        return "mdi:air-humidifier" if self.param and self.param.name == P_POWER else None

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._set(True)

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._set(False)
