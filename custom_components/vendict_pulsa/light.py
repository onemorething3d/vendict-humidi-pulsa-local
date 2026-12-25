"""Mood light entities.

The firmware (2.0.4) has one Light Mode (Solid / Pulse / Rainbow / Off), one
Brightness shared by every mode, the Solid colour (Solid Hue/Saturation) and
three Pulse colours (Pulse Color N / Saturation / Use).

  * light.*_mood_light   - on/off (off = Light Mode "Off", on = last mode),
                           brightness, and the colour of the current mode
                           (Solid colour, or Pulse colour 1; none in Rainbow).
  * light.*_solid_color  - Solid colour + brightness. Available only while
                           Light Mode is Solid.
  * light.*_pulse_color_N - Pulse colour N (on/off = "Use") + brightness.
                           Available only while Light Mode is Pulse.
Rainbow has nothing to set besides brightness, so it has no entity of its own.
"""

from __future__ import annotations

from typing import Any

from homeassistant.components.light import (
    ATTR_BRIGHTNESS,
    ATTR_HS_COLOR,
    ColorMode,
    LightEntity,
)
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import MODE_PULSE, MODE_SOLID, P_BRIGHTNESS, P_HUE, P_LIGHT_MODE, P_SATURATION, PULSE_SLOTS
from .coordinator import PulsaConfigEntry, PulsaCoordinator
from .entity import PulsaEntity
from .protocomm import ParamMeta

OFF_WORDS = ("off", "none", "disable", "disabled", "꺼짐", "끄기")


async def async_setup_entry(
    hass: HomeAssistant, entry: PulsaConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    coordinator = entry.runtime_data
    params = coordinator.device.params
    entities: list[LightEntity] = []
    if P_LIGHT_MODE in params or P_BRIGHTNESS in params:
        entities.append(PulsaMoodLight(coordinator))
    if P_LIGHT_MODE in params and P_HUE in params and P_SATURATION in params:
        entities.append(PulsaSolidLight(coordinator))
    if P_LIGHT_MODE in params:
        for n, (hue, sat, use) in enumerate(PULSE_SLOTS, start=1):
            if hue in params and sat in params:
                entities.append(PulsaPulseLight(coordinator, n, hue, sat, use))
    async_add_entities(entities)


def _scale(value: float, src: tuple[float, float], dst: tuple[float, float]) -> float:
    (a, b), (c, d) = src, dst
    if b == a:
        return d
    return c + (value - a) * (d - c) / (b - a)


class _PulsaLightBase(PulsaEntity, LightEntity):
    """Shared helpers: Light Mode, Brightness and hue/saturation conversion."""

    def __init__(self, coordinator: PulsaCoordinator, key: str) -> None:
        super().__init__(coordinator, None, key=key)
        params = coordinator.device.params
        self._mode: ParamMeta | None = params.get(P_LIGHT_MODE)
        self._bri: ParamMeta | None = params.get(P_BRIGHTNESS)
        modes = list(self._mode.valid_strs or []) if self._mode else []
        self._off_mode = next((m for m in modes if m.strip().lower() in OFF_WORDS), None)
        self._solid_mode = next((m for m in modes if m.lower() == MODE_SOLID.lower()), None)
        self._pulse_mode = next((m for m in modes if m.lower() == MODE_PULSE.lower()), None)

    def _v(self, meta: ParamMeta | None) -> Any:
        return self.coordinator.value(meta.name) if meta else None

    @property
    def light_mode(self) -> str | None:
        mode = self._v(self._mode)
        return None if mode is None else str(mode)

    def _bri_range(self) -> tuple[float, float]:
        assert self._bri is not None
        lo = float(self._bri.min if self._bri.min is not None else 0)
        hi = float(self._bri.max if self._bri.max is not None else 100)
        return lo, hi

    @property
    def brightness(self) -> int | None:
        bri = self._v(self._bri)
        if bri is None or self._bri is None:
            return None
        return max(1, min(255, round(_scale(float(bri), self._bri_range(), (0, 255)))))

    def _bri_change(self, kwargs: dict[str, Any], changes: dict[str, Any]) -> None:
        if ATTR_BRIGHTNESS in kwargs and self._bri:
            lo, hi = self._bri_range()
            value = int(round(_scale(kwargs[ATTR_BRIGHTNESS], (0, 255), (lo, hi))))
            changes[self._bri.name] = max(int(lo), min(int(hi), value))

    def _hs_get(self, hue: ParamMeta | None, sat: ParamMeta | None) -> tuple[float, float] | None:
        h, s = self._v(hue), self._v(sat)
        if h is None or s is None or sat is None:
            return None
        sat_max = float(sat.max) if sat.max else 100.0
        return float(h), float(s) * 100.0 / sat_max

    @staticmethod
    def _hs_set(kwargs: dict[str, Any], hue: ParamMeta, sat: ParamMeta, changes: dict[str, Any]) -> None:
        if ATTR_HS_COLOR not in kwargs:
            return
        h, s = kwargs[ATTR_HS_COLOR]
        hue_max = int(hue.max) if hue.max is not None else 360
        sat_max = float(sat.max) if sat.max else 100.0
        changes[hue.name] = int(round(h)) % (hue_max + 1)
        changes[sat.name] = int(round(s * sat_max / 100.0))


class PulsaMoodLight(_PulsaLightBase):
    """Master switch for the mood light; colour follows the current mode."""

    _attr_translation_key = "mood_light"

    def __init__(self, coordinator: PulsaCoordinator) -> None:
        super().__init__(coordinator, "mood_light")
        params = coordinator.device.params
        self._hue = params.get(P_HUE)
        self._sat = params.get(P_SATURATION)
        p1 = PULSE_SLOTS[0]
        self._p_hue, self._p_sat = params.get(p1[0]), params.get(p1[1])
        modes = list(self._mode.valid_strs or []) if self._mode else []
        on_modes = [m for m in modes if m != self._off_mode]
        self._default_on_mode = self._solid_mode or (on_modes[0] if on_modes else None)
        self._last_on_mode: str | None = None
        if self._hue and self._sat:
            mode = ColorMode.HS
        elif self._bri:
            mode = ColorMode.BRIGHTNESS
        else:
            mode = ColorMode.ONOFF
        self._attr_supported_color_modes = {mode}
        self._attr_color_mode = mode

    @callback
    def _handle_coordinator_update(self) -> None:
        mode = self.light_mode
        if mode is not None and mode != self._off_mode:
            self._last_on_mode = mode
        super()._handle_coordinator_update()

    @property
    def available(self) -> bool:
        return super().available and (self._v(self._mode) is not None or self._v(self._bri) is not None)

    @property
    def is_on(self) -> bool | None:
        if self._off_mode is not None:
            mode = self.light_mode
            return None if mode is None else mode != self._off_mode
        bri = self._v(self._bri)
        if bri is None:
            return None
        return float(bri) > self._bri_range()[0]

    @property
    def hs_color(self) -> tuple[float, float] | None:
        mode = self.light_mode
        if mode is not None and mode == self._pulse_mode:
            return self._hs_get(self._p_hue, self._p_sat)
        if mode is not None and mode == self._solid_mode:
            return self._hs_get(self._hue, self._sat)
        return None  # Rainbow / Off: no single colour

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {"light_mode": self.light_mode}

    async def async_turn_on(self, **kwargs: Any) -> None:
        changes: dict[str, Any] = {}
        mode = self.light_mode
        if ATTR_HS_COLOR in kwargs:
            if mode is not None and mode == self._pulse_mode and self._p_hue and self._p_sat:
                self._hs_set(kwargs, self._p_hue, self._p_sat, changes)
            elif self._hue and self._sat:
                self._hs_set(kwargs, self._hue, self._sat, changes)
                if self._solid_mode and self._mode:
                    changes[self._mode.name] = self._solid_mode
        self._bri_change(kwargs, changes)
        if self._mode is not None and self._off_mode is not None and self._mode.name not in changes:
            if mode == self._off_mode:
                target = self._last_on_mode or self._default_on_mode
                if target:
                    changes[self._mode.name] = target
        if self._off_mode is None and self._bri and self._bri.name not in changes and not self.is_on:
            changes[self._bri.name] = int(self._bri_range()[1])
        if changes:
            await self.coordinator.async_set_values(changes)

    async def async_turn_off(self, **kwargs: Any) -> None:
        if self._off_mode is not None and self._mode is not None:
            await self.coordinator.async_set_values({self._mode.name: self._off_mode})
        elif self._bri is not None:
            await self.coordinator.async_set_values({self._bri.name: int(self._bri_range()[0])})


class PulsaSolidLight(_PulsaLightBase):
    """Solid colour + brightness; available only while Light Mode is Solid."""

    _attr_translation_key = "solid_color"
    _attr_supported_color_modes = {ColorMode.HS}
    _attr_color_mode = ColorMode.HS

    def __init__(self, coordinator: PulsaCoordinator) -> None:
        super().__init__(coordinator, "solid_color")
        params = coordinator.device.params
        self._hue: ParamMeta = params[P_HUE]
        self._sat: ParamMeta = params[P_SATURATION]

    @property
    def available(self) -> bool:
        return super().available and self._solid_mode is not None and self.light_mode == self._solid_mode

    @property
    def is_on(self) -> bool:
        return True

    @property
    def hs_color(self) -> tuple[float, float] | None:
        return self._hs_get(self._hue, self._sat)

    async def async_turn_on(self, **kwargs: Any) -> None:
        changes: dict[str, Any] = {}
        self._hs_set(kwargs, self._hue, self._sat, changes)
        self._bri_change(kwargs, changes)
        if changes:
            await self.coordinator.async_set_values(changes)

    async def async_turn_off(self, **kwargs: Any) -> None:
        if self._off_mode is not None and self._mode is not None:
            await self.coordinator.async_set_values({self._mode.name: self._off_mode})


class PulsaPulseLight(_PulsaLightBase):
    """Pulse colour N: on/off = "Pulse Color N Use"; available only in Pulse mode."""

    _attr_supported_color_modes = {ColorMode.HS}
    _attr_color_mode = ColorMode.HS

    def __init__(self, coordinator: PulsaCoordinator, n: int, hue: str, sat: str, use: str) -> None:
        super().__init__(coordinator, f"pulse_light_{n}")
        self._attr_translation_key = f"pulse_color_{n}"
        params = coordinator.device.params
        self._hue: ParamMeta = params[hue]
        self._sat: ParamMeta = params[sat]
        self._use: ParamMeta | None = params.get(use)

    @property
    def available(self) -> bool:
        return super().available and self._pulse_mode is not None and self.light_mode == self._pulse_mode

    @property
    def is_on(self) -> bool | None:
        if self._use is None:
            return True
        use = self._v(self._use)
        return None if use is None else bool(use)

    @property
    def hs_color(self) -> tuple[float, float] | None:
        return self._hs_get(self._hue, self._sat)

    async def async_turn_on(self, **kwargs: Any) -> None:
        changes: dict[str, Any] = {}
        self._hs_set(kwargs, self._hue, self._sat, changes)
        self._bri_change(kwargs, changes)
        if self._use is not None and not self.is_on:
            changes[self._use.name] = True
        if changes:
            await self.coordinator.async_set_values(changes)

    async def async_turn_off(self, **kwargs: Any) -> None:
        if self._use is not None:
            await self.coordinator.async_set_values({self._use.name: False})
