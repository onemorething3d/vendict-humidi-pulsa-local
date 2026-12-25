"""Selects: Mist Channel, Light Mode, Mist Preset (options = device valid_strs)."""

from __future__ import annotations

from homeassistant.components.select import SelectEntity
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import PulsaConfigEntry
from .entity import PulsaEntity, params_for


async def async_setup_entry(
    hass: HomeAssistant, entry: PulsaConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    coordinator = entry.runtime_data
    async_add_entities(PulsaSelect(coordinator, p) for p in params_for(coordinator, "select"))


class PulsaSelect(PulsaEntity, SelectEntity):
    def __init__(self, coordinator, param) -> None:
        super().__init__(coordinator, param)
        # Device strings are shown as-is (no translation: they come from the firmware).
        self._attr_options = list(param.valid_strs or [])

    @property
    def current_option(self) -> str | None:
        value = self.raw
        return str(value) if value is not None and str(value) in self._attr_options else None

    async def async_select_option(self, option: str) -> None:
        await self._set(option)
