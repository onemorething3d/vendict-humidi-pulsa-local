"""Sensors: Battery (+ any other read-only number/string)."""

from __future__ import annotations

from typing import Any

from homeassistant.components.sensor import SensorDeviceClass, SensorEntity, SensorStateClass
from homeassistant.const import PERCENTAGE, EntityCategory
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import P_BATTERY
from .coordinator import PulsaConfigEntry
from .entity import PulsaEntity, params_for


async def async_setup_entry(
    hass: HomeAssistant, entry: PulsaConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    coordinator = entry.runtime_data
    entities: list[SensorEntity] = [PulsaSensor(coordinator, p) for p in params_for(coordinator, "sensor")]
    entities.append(PulsaSourceSensor(coordinator, None, key="connection"))
    async_add_entities(entities)


class PulsaSensor(PulsaEntity, SensorEntity):
    def __init__(self, coordinator, param) -> None:
        super().__init__(coordinator, param)
        if param.name == P_BATTERY:
            self._attr_device_class = SensorDeviceClass.BATTERY
            self._attr_native_unit_of_measurement = PERCENTAGE
            self._attr_state_class = SensorStateClass.MEASUREMENT

    @property
    def native_value(self) -> Any:
        return self.raw


class PulsaSourceSensor(PulsaEntity, SensorEntity):
    """Diagnostic: whether the last poll used local control or the cloud."""

    _attr_translation_key = "connection"
    _attr_entity_category = EntityCategory.DIAGNOSTIC
    _attr_device_class = SensorDeviceClass.ENUM
    _attr_options = ["local", "cloud"]

    @property
    def native_value(self) -> str | None:
        return self.coordinator.source

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {
            "handshakes": self.coordinator.handshakes,
            "last_local_error": self.coordinator.last_local_error,
        }
