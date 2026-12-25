"""Diagnostics (download from the device page). PoP and tokens are redacted."""

from __future__ import annotations

from typing import Any

from homeassistant.components.diagnostics import async_redact_data
from homeassistant.core import HomeAssistant

from .const import CONF_CLOUD_PASSWORD, CONF_CLOUD_TOKEN, CONF_CLOUD_USERNAME, CONF_POP
from .coordinator import PulsaConfigEntry

TO_REDACT = {CONF_POP, CONF_CLOUD_TOKEN, CONF_CLOUD_USERNAME, CONF_CLOUD_PASSWORD, "POP", "pop"}


async def async_get_config_entry_diagnostics(hass: HomeAssistant, entry: PulsaConfigEntry) -> dict[str, Any]:
    c = entry.runtime_data
    v = c.local.version if c.local else None
    return {
        "entry": {"data": async_redact_data(dict(entry.data), TO_REDACT),
                  "options": async_redact_data(dict(entry.options), TO_REDACT)},
        "device_name": c.device_name,
        "source": c.source,
        "last_local_error": c.last_local_error,
        "handshakes": c.handshakes,
        "version": {"raw": v.raw, "sec_ver": v.sec_ver, "sec_patch_ver": v.sec_patch_ver} if v else None,
        "node_config": async_redact_data(c.meta.raw, TO_REDACT) if c.meta else None,
        "params": async_redact_data(c.data or {}, TO_REDACT),
    }
