"""Binary sensors: Charging, Water Low (+ any other read-only bool)."""

from __future__ import annotations

from homeassistant.components.binary_sensor import BinarySensorDeviceClass, BinarySensorEntity
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import P_CHARGING, P_WATER_LOW
from .coordinator import PulsaConfigEntry
from .entity import PulsaEntity, params_for, truthy

DEVICE_CLASSES = {
    P_CHARGING: BinarySensorDeviceClass.BATTERY_CHARGING,
    P_WATER_LOW: BinarySensorDeviceClass.PROBLEM,
}


async def async_setup_entry(
    hass: HomeAssistant, entry: PulsaConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    coordinator = entry.runtime_data
    async_add_entities(PulsaBinarySensor(coordinator, p) for p in params_for(coordinator, "binary_sensor"))


class PulsaBinarySensor(PulsaEntity, BinarySensorEntity):
    def __init__(self, coordinator, param) -> None:
        super().__init__(coordinator, param)
        self._attr_device_class = DEVICE_CLASSES.get(param.name)
        if param.name == P_WATER_LOW:
            self._attr_icon = "mdi:water-alert"

    @property
    def is_on(self) -> bool | None:
        return truthy(self.raw)
