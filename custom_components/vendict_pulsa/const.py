"""Constants for the Vendict Humidi Pulsa integration."""

from __future__ import annotations

from typing import Final

DOMAIN: Final = "vendict_pulsa"
MANUFACTURER: Final = "Vendict"
MODEL: Final = "VDT-SH05"
DEFAULT_NAME: Final = "Vendict Pulsa"

CONF_SECURITY_TYPE: Final = "security_type"  # "auto" | "0" | "1" | "2"
CONF_POP: Final = "pop"
CONF_DEVICE_NAME: Final = "device_name"  # RainMaker device name inside the node
CONF_NODE_ID: Final = "node_id"
CONF_SCAN_INTERVAL: Final = "scan_interval"
CONF_CLOUD_ENABLED: Final = "cloud_enabled"
CONF_CLOUD_TOKEN: Final = "cloud_token"
CONF_CLOUD_BASE_URL: Final = "cloud_base_url"
CONF_CLOUD_AUTH_PREFIX: Final = "cloud_auth_prefix"
CONF_CLOUD_USERNAME: Final = "cloud_username"  # per-user RainMaker account the app logs in with
CONF_CLOUD_PASSWORD: Final = "cloud_password"

SECURITY_AUTO: Final = "auto"
DEFAULT_PORT: Final = 8080
DEFAULT_SCAN_INTERVAL: Final = 15
MIN_SCAN_INTERVAL: Final = 2
MAX_SCAN_INTERVAL: Final = 300
DEFAULT_CLOUD_SCAN_INTERVAL: Final = 5

# After a write the RainMaker cloud keeps returning the old value for a moment.
# Written values are held (shown as written) until the device reports them,
# re-sent once if still missing, and dropped after PENDING_HOLD seconds.
CONFIRM_DELAYS: Final = (1.0, 2.0, 3.5, 6.0, 10.0)  # extra polls after a write
RESEND_AFTER: Final = 4.0
PENDING_HOLD: Final = 12.0

# RainMaker param names as used by the Vendict app (v1.19.6).
P_POWER: Final = "Power"
P_MIST_CHANNEL: Final = "Mist Channel"
P_MIST_LEFT: Final = "Mist Level Left"
P_MIST_RIGHT: Final = "Mist Level Right"
P_MIST_PRESET: Final = "Mist Preset"
P_LIGHT_MODE: Final = "Light Mode"
P_BRIGHTNESS: Final = "Brightness"
P_HUE: Final = "Solid Hue"
P_SATURATION: Final = "Solid Saturation"
P_UV: Final = "UV Sterilize"
P_BATTERY: Final = "Battery"
P_CHARGING: Final = "Charging"
P_BATTERY_SAVER: Final = "Battery Saver"
P_WATER_LOW: Final = "Water Low"

MODE_SOLID: Final = "Solid"
MODE_PULSE: Final = "Pulse"
MODE_RAINBOW: Final = "Rainbow"
MODE_OFF: Final = "Off"

# Pulse colours: (hue param, saturation param, "use" toggle) for slots 1..3.
PULSE_SLOTS: Final = tuple(
    (f"Pulse Color {n}", f"Pulse Color {n} Saturation", f"Pulse Color {n} Use") for n in (1, 2, 3)
)

# Params handled by a dedicated entity (everything else gets a generic,
# disabled-by-default entity so unexpected params are still visible).
LIGHT_PARAMS: Final = {P_BRIGHTNESS, P_HUE, P_SATURATION} | {p for slot in PULSE_SLOTS for p in slot}
IGNORED_PARAMS: Final = {"Name"}
