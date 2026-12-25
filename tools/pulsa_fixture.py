"""TEST FIXTURE ONLY - a guessed Pulsa node config for tests and the fake device.

Real names, enums and bounds come from the device; nothing in the integration
depends on these values.
"""

DEVICE = "Humidifier"  # fixture name only

FIXTURE_CONFIG = {
    "node_id": "FAKE0000NODE",
    "config_version": "2020-03-20",
    "info": {"name": "Pulsa (fake)", "fw_version": "0.0.0-test", "type": "Humidifier", "model": "VDT-SH05"},
    "devices": [
        {
            "name": DEVICE,
            "type": "esp.device.humidifier",
            "primary": "Power",
            "params": [
                {"name": "Name", "type": "esp.param.name", "data_type": "string", "properties": ["read", "write"]},
                {"name": "Power", "type": "esp.param.power", "data_type": "bool", "properties": ["read", "write"], "ui_type": "esp.ui.toggle"},
                {"name": "Mist Channel", "data_type": "string", "properties": ["read", "write"], "valid_strs": ["Both", "Left", "Right", "Alternate"]},
                {"name": "Mist Level Left", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 10, "max": 100, "step": 5}},
                {"name": "Mist Level Right", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 10, "max": 100, "step": 5}},
                {"name": "Mist Preset", "data_type": "string", "properties": ["read", "write"], "valid_strs": ["Manual", "Sleep", "Auto"]},
                {"name": "Light Mode", "data_type": "string", "properties": ["read", "write"], "valid_strs": ["Solid", "Pulse", "Rainbow", "Off"]},
                {"name": "Brightness", "type": "esp.param.brightness", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 0, "max": 100, "step": 1}},
                {"name": "Solid Hue", "type": "esp.param.hue", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 0, "max": 360, "step": 1}},
                {"name": "Solid Saturation", "type": "esp.param.saturation", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 0, "max": 100, "step": 1}},
                {"name": "Pulse Color 1", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 0, "max": 360, "step": 1}},
                {"name": "Pulse Color 1 Saturation", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 0, "max": 100, "step": 1}},
                {"name": "Pulse Color 1 Use", "data_type": "bool", "properties": ["read", "write"]},
                {"name": "Pulse Color 2", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 0, "max": 360, "step": 1}},
                {"name": "Pulse Color 2 Saturation", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 0, "max": 100, "step": 1}},
                {"name": "Pulse Color 2 Use", "data_type": "bool", "properties": ["read", "write"]},
                {"name": "Pulse Color 3", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 0, "max": 360, "step": 1}},
                {"name": "Pulse Color 3 Saturation", "data_type": "int", "properties": ["read", "write"], "bounds": {"min": 0, "max": 100, "step": 1}},
                {"name": "Pulse Color 3 Use", "data_type": "bool", "properties": ["read", "write"]},
                {"name": "UV Sterilize", "data_type": "bool", "properties": ["read", "write"]},
                {"name": "Battery", "data_type": "int", "properties": ["read"], "bounds": {"min": 0, "max": 100}},
                {"name": "Charging", "data_type": "bool", "properties": ["read"]},
                {"name": "Battery Saver", "data_type": "bool", "properties": ["read", "write"]},
                {"name": "Water Low", "data_type": "bool", "properties": ["read"]},
            ],
        }
    ],
    "services": [
        {
            "name": "Local Control",
            "type": "esp.service.local_control",
            "params": [
                {"name": "POP", "type": "esp.param.local_control_pop", "data_type": "string", "properties": ["read"]},
                {"name": "Type", "type": "esp.param.local_control_type", "data_type": "int", "properties": ["read"]},
            ],
        }
    ],
}

FIXTURE_PARAMS = {
    DEVICE: {
        "Name": "Pulsa", "Power": False, "Mist Channel": "Both", "Mist Level Left": 50,
        "Mist Level Right": 50, "Mist Preset": "Manual", "Light Mode": "Off", "Brightness": 60,
        "Solid Hue": 200, "Solid Saturation": 80,
        "Pulse Color 1": 10, "Pulse Color 1 Saturation": 90, "Pulse Color 1 Use": True,
        "Pulse Color 2": 120, "Pulse Color 2 Saturation": 70, "Pulse Color 2 Use": False,
        "Pulse Color 3": 240, "Pulse Color 3 Saturation": 100, "Pulse Color 3 Use": True,
        "UV Sterilize": False, "Battery": 87,
        "Charging": False, "Battery Saver": False, "Water Low": False,
    },
}
