"""Config flow + entities against the fake device."""

from __future__ import annotations

from ipaddress import ip_address

from homeassistant import config_entries
from homeassistant.const import CONF_HOST, CONF_PORT
from homeassistant.core import HomeAssistant
from homeassistant.data_entry_flow import FlowResultType
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.service_info.zeroconf import ZeroconfServiceInfo

from custom_components.vendict_pulsa.const import (
    CONF_DEVICE_NAME,
    CONF_NODE_ID,
    CONF_POP,
    CONF_SECURITY_TYPE,
    DOMAIN,
)

DEV = "Humidifier"


async def _user_flow(hass: HomeAssistant, port: int, **extra):
    result = await hass.config_entries.flow.async_init(DOMAIN, context={"source": config_entries.SOURCE_USER})
    assert result["type"] is FlowResultType.MENU
    result = await hass.config_entries.flow.async_configure(result["flow_id"], {"next_step_id": "local"})
    assert result["type"] is FlowResultType.FORM
    data = {CONF_HOST: "127.0.0.1", CONF_PORT: port, CONF_SECURITY_TYPE: "auto", CONF_POP: "abcd1234", **extra}
    return await hass.config_entries.flow.async_configure(result["flow_id"], data)


async def test_user_flow_creates_entry(hass: HomeAssistant, fake_pulsa) -> None:
    _, port = await fake_pulsa(sec_ver=2)
    result = await _user_flow(hass, port)
    assert result["type"] is FlowResultType.CREATE_ENTRY, result
    assert result["data"][CONF_NODE_ID] == "FAKE0000NODE"
    assert result["data"][CONF_DEVICE_NAME] == DEV
    assert result["result"].unique_id == "FAKE0000NODE"
    await hass.async_block_till_done()


async def test_user_flow_wrong_pop(hass: HomeAssistant, fake_pulsa) -> None:
    _, port = await fake_pulsa(sec_ver=2, pop="other")
    result = await _user_flow(hass, port)
    assert result["type"] is FlowResultType.FORM
    assert result["errors"] == {"base": "invalid_auth"}


async def test_user_flow_cannot_connect(hass: HomeAssistant, fake_pulsa) -> None:
    dev, port = await fake_pulsa()
    result = await _user_flow(hass, 1)  # nothing listens on port 1
    assert result["errors"] == {"base": "cannot_connect"}


async def test_user_flow_unknown_device_name(hass: HomeAssistant, fake_pulsa) -> None:
    _, port = await fake_pulsa()
    result = await _user_flow(hass, port, **{CONF_DEVICE_NAME: "Nope"})
    assert result["errors"] == {CONF_DEVICE_NAME: "no_device"}


def _zc(port: int, node_id: str | None = "FAKE0000NODE") -> ZeroconfServiceInfo:
    return ZeroconfServiceInfo(
        ip_address=ip_address("127.0.0.1"),
        ip_addresses=[ip_address("127.0.0.1")],
        hostname="pulsa.local.",
        name="Pulsa._esp_local_ctrl._tcp.local.",
        port=port,
        type="_esp_local_ctrl._tcp.local.",
        properties={"node_id": node_id} if node_id else {},
    )


async def test_zeroconf_flow(hass: HomeAssistant, fake_pulsa) -> None:
    _, port = await fake_pulsa()
    result = await hass.config_entries.flow.async_init(
        DOMAIN, context={"source": config_entries.SOURCE_ZEROCONF}, data=_zc(port)
    )
    assert result["type"] is FlowResultType.FORM
    assert result["step_id"] == "zeroconf_confirm"
    result = await hass.config_entries.flow.async_configure(
        result["flow_id"], {CONF_SECURITY_TYPE: "1", CONF_POP: "abcd1234"}
    )
    assert result["type"] is FlowResultType.CREATE_ENTRY
    assert result["data"][CONF_PORT] == port
    await hass.async_block_till_done()


async def test_zeroconf_not_rainmaker(hass: HomeAssistant) -> None:
    result = await hass.config_entries.flow.async_init(
        DOMAIN, context={"source": config_entries.SOURCE_ZEROCONF}, data=_zc(8080, None)
    )
    assert result["type"] is FlowResultType.ABORT
    assert result["reason"] == "not_rainmaker"


async def test_entities_and_control(hass: HomeAssistant, fake_pulsa) -> None:
    dev, port = await fake_pulsa(sec_ver=1)
    result = await _user_flow(hass, port)
    assert result["type"] is FlowResultType.CREATE_ENTRY
    await hass.async_block_till_done()

    reg = er.async_get(hass)
    ids = {e.unique_id: e.entity_id for e in reg.entities.values() if e.platform == DOMAIN}
    def eid(key: str) -> str:
        return ids[f"FAKE0000NODE_humidifier_{key}"]

    power = eid("power")
    assert power == "switch.vendict_pulsa_power"
    assert hass.states.get(power).state == "off"
    assert hass.states.get(eid("mist_level_left")).state == "50.0"
    assert hass.states.get(eid("mist_channel")).state == "Both"
    assert hass.states.get(eid("battery")).state == "87"
    assert hass.states.get(eid("water_low")).state == "off"
    assert hass.states.get(eid("connection")).state == "local"
    light = eid("mood_light")
    assert hass.states.get(light).state == "off"  # Light Mode "Off"

    await hass.services.async_call("switch", "turn_on", {"entity_id": power}, blocking=True)
    await hass.services.async_call("number", "set_value", {"entity_id": eid("mist_level_left"), "value": 85}, blocking=True)
    await hass.services.async_call("select", "select_option", {"entity_id": eid("mist_channel"), "option": "Left"}, blocking=True)
    await hass.services.async_call("light", "turn_on", {"entity_id": light, "hs_color": [120, 50], "brightness": 255}, blocking=True)
    await hass.async_block_till_done()

    p = dev.params[DEV]
    assert p["Power"] is True and p["Mist Level Left"] == 85 and p["Mist Channel"] == "Left"
    assert p["Light Mode"] == "Solid" and p["Solid Hue"] == 120 and p["Solid Saturation"] == 50 and p["Brightness"] == 100
    assert hass.states.get(power).state == "on"
    assert hass.states.get(light).state == "on"

    await hass.services.async_call("light", "turn_off", {"entity_id": light}, blocking=True)
    assert dev.params[DEV]["Light Mode"] == "Off"
    await hass.services.async_call("light", "turn_on", {"entity_id": light}, blocking=True)
    assert dev.params[DEV]["Light Mode"] == "Solid"  # last non-off mode restored

    # phone app steals the session -> next poll re-handshakes transparently
    dev.steal_session()
    coordinator = result["result"].runtime_data
    await coordinator.async_refresh()
    assert coordinator.last_update_success
    assert dev.handshakes >= 2

    assert await hass.config_entries.async_unload(result["result"].entry_id)


async def test_options_cloud_fallback(hass: HomeAssistant, fake_pulsa) -> None:
    from aiohttp.test_utils import TestServer

    from custom_components.vendict_pulsa.const import CONF_CLOUD_BASE_URL, CONF_CLOUD_ENABLED, CONF_CLOUD_TOKEN, CONF_SCAN_INTERVAL
    from fake_device import fake_cloud_app

    dev, port = await fake_pulsa()
    entry = (await _user_flow(hass, port))["result"]
    await hass.async_block_till_done()
    cloud = TestServer(fake_cloud_app(dev, "TOKEN123"), host="127.0.0.1")
    await cloud.start_server()
    try:
        result = await hass.config_entries.options.async_init(entry.entry_id)
        result = await hass.config_entries.options.async_configure(
            result["flow_id"],
            {CONF_SCAN_INTERVAL: 30, CONF_CLOUD_ENABLED: True, CONF_CLOUD_TOKEN: "TOKEN123",
             CONF_CLOUD_BASE_URL: f"http://127.0.0.1:{cloud.port}/prod"},
        )
        assert result["type"] is FlowResultType.CREATE_ENTRY
        await hass.async_block_till_done()  # entry reloads with the cloud client
        coordinator = entry.runtime_data
        assert coordinator.cloud is not None
        assert coordinator.update_interval.total_seconds() == 30

        coordinator.local.transport.port = 1  # local path now fails
        await coordinator.async_refresh()
        assert coordinator.last_update_success and coordinator.source == "cloud"
        await hass.services.async_call("switch", "turn_on", {"entity_id": "switch.vendict_pulsa_uv_sterilize"}, blocking=True)
        assert dev.params[DEV]["UV Sterilize"] is True
    finally:
        await hass.config_entries.async_unload(entry.entry_id)
        await cloud.close()


async def test_reauth_when_pop_changes(hass: HomeAssistant, fake_pulsa) -> None:
    from custom_components.vendict_pulsa.protocomm import srp6a

    dev, port = await fake_pulsa(sec_ver=2)
    entry = (await _user_flow(hass, port))["result"]
    await hass.async_block_till_done()
    # device gets a new PoP (e.g. re-provisioned)
    dev.pop = "newpop99"
    dev.salt, dev.verifier = srp6a.generate_salt_and_verifier("wifiprov", "newpop99")
    dev.steal_session()
    await entry.runtime_data.async_refresh()
    await hass.async_block_till_done()
    flows = hass.config_entries.flow.async_progress_by_handler(DOMAIN)
    assert flows and flows[0]["context"]["source"] == "reauth"
    result = await hass.config_entries.flow.async_configure(
        flows[0]["flow_id"], {CONF_SECURITY_TYPE: "auto", CONF_POP: "newpop99"}
    )
    assert result["type"] is FlowResultType.ABORT and result["reason"] == "reauth_successful"
    assert entry.data[CONF_POP] == "newpop99"
    await hass.async_block_till_done()
    assert entry.runtime_data.last_update_success
    await hass.config_entries.async_unload(entry.entry_id)


# ------------------------------------------------------------------ cloud only
async def _cloud(dev_kwargs: dict | None = None):
    from aiohttp.test_utils import TestServer

    from fake_device import FakeDevice, fake_cloud_app

    dev = FakeDevice(**{"sec_ver": 1, "pop": "abcd1234", **(dev_kwargs or {})})
    server = TestServer(fake_cloud_app(dev, "TOKEN123", login=("rmuser", "rmpass")), host="127.0.0.1")
    await server.start_server()
    return dev, server


async def _cloud_flow(hass: HomeAssistant, port: int, password: str = "rmpass"):
    from custom_components.vendict_pulsa.const import CONF_CLOUD_BASE_URL, CONF_CLOUD_PASSWORD, CONF_CLOUD_USERNAME

    result = await hass.config_entries.flow.async_init(DOMAIN, context={"source": config_entries.SOURCE_USER})
    result = await hass.config_entries.flow.async_configure(result["flow_id"], {"next_step_id": "cloud"})
    assert result["step_id"] == "cloud"
    return await hass.config_entries.flow.async_configure(
        result["flow_id"],
        {CONF_CLOUD_USERNAME: "rmuser", CONF_CLOUD_PASSWORD: password,
         CONF_CLOUD_BASE_URL: f"http://127.0.0.1:{port}/prod"},
    )


async def test_cloud_flow_and_control(hass: HomeAssistant, socket_enabled) -> None:
    dev, server = await _cloud()
    try:
        result = await _cloud_flow(hass, server.port)
        assert result["type"] is FlowResultType.CREATE_ENTRY, result
        assert result["data"] == {CONF_NODE_ID: "FAKE0000NODE", CONF_DEVICE_NAME: DEV}
        assert CONF_HOST not in result["data"]
        entry = result["result"]
        await hass.async_block_till_done()
        coordinator = entry.runtime_data
        assert coordinator.local is None and coordinator.source == "cloud"
        assert coordinator.update_interval.total_seconds() == 5
        want = "on" if dev.params[DEV]["Power"] else "off"
        assert hass.states.get("switch.vendict_pulsa_power").state == want

        dev.cloud_tokens.clear()  # access token expired -> client refreshes by itself
        await hass.services.async_call("switch", "turn_on", {"entity_id": "switch.vendict_pulsa_power"}, blocking=True)
        assert dev.params[DEV]["Power"] is True
        assert dev.cloud_logins >= 2
        await hass.services.async_call(
            "select", "select_option", {"entity_id": "select.vendict_pulsa_light_mode", "option": "Off"}, blocking=True
        )
        assert dev.params[DEV]["Light Mode"] == "Off"
    finally:
        await hass.config_entries.async_unload(entry.entry_id)
        await server.close()


async def test_cloud_flow_wrong_password(hass: HomeAssistant, socket_enabled) -> None:
    _, server = await _cloud()
    try:
        result = await _cloud_flow(hass, server.port, password="nope")
        assert result["type"] is FlowResultType.FORM
        assert result["errors"] == {"base": "invalid_auth"}
    finally:
        await server.close()


# ------------------------------------------------------------ light modes
async def test_light_entities_follow_mode(hass: HomeAssistant, fake_pulsa) -> None:
    dev, port = await fake_pulsa()
    entry = (await _user_flow(hass, port))["result"]
    await hass.async_block_till_done()
    coordinator = entry.runtime_data
    mood, solid = "light.vendict_pulsa_mood_light", "light.vendict_pulsa_solid_color"
    pulses = [f"light.vendict_pulsa_pulse_color_{n}" for n in (1, 2, 3)]
    reg = er.async_get(hass)
    # Pulse params no longer get generic (disabled) entities.
    assert not [e for e in reg.entities.values() if e.platform == DOMAIN and e.entity_id.startswith("number.vendict_pulsa_pulse")]

    async def mode(value: str) -> None:
        dev.params[DEV]["Light Mode"] = value
        await coordinator.async_refresh()
        await hass.async_block_till_done()

    def avail(eid: str) -> bool:
        return hass.states.get(eid).state != "unavailable"

    await mode("Solid")
    assert avail(solid) and not any(avail(p) for p in pulses)
    assert hass.states.get(mood).attributes["hs_color"] == (200.0, 80.0)
    await hass.services.async_call("light", "turn_on", {"entity_id": solid, "hs_color": [30, 40], "brightness": 128}, blocking=True)
    p = dev.params[DEV]
    assert (p["Solid Hue"], p["Solid Saturation"], p["Brightness"], p["Light Mode"]) == (30, 40, 50, "Solid")

    await mode("Pulse")
    assert not avail(solid) and all(avail(p) for p in pulses)
    assert [hass.states.get(p).state for p in pulses] == ["on", "off", "on"]
    assert hass.states.get(mood).attributes["hs_color"] == (10.0, 90.0)  # pulse colour 1
    await hass.services.async_call("light", "turn_on", {"entity_id": pulses[1], "hs_color": [60, 50]}, blocking=True)
    p = dev.params[DEV]
    assert (p["Pulse Color 2"], p["Pulse Color 2 Saturation"], p["Pulse Color 2 Use"]) == (60, 50, True)
    assert p["Solid Hue"] == 30  # solid colour untouched
    await hass.services.async_call("light", "turn_off", {"entity_id": pulses[2]}, blocking=True)
    assert dev.params[DEV]["Pulse Color 3 Use"] is False
    # colour on the master light while in Pulse edits pulse colour 1 and keeps the mode
    await hass.services.async_call("light", "turn_on", {"entity_id": mood, "hs_color": [300, 20]}, blocking=True)
    p = dev.params[DEV]
    assert (p["Pulse Color 1"], p["Pulse Color 1 Saturation"], p["Light Mode"]) == (300, 20, "Pulse")

    await mode("Rainbow")
    assert not avail(solid) and not any(avail(p) for p in pulses)
    assert hass.states.get(mood).state == "on" and hass.states.get(mood).attributes.get("hs_color") is None

    assert await hass.config_entries.async_unload(entry.entry_id)


async def test_written_value_held_until_device_reports_it(hass: HomeAssistant, fake_pulsa) -> None:
    from unittest.mock import patch

    from custom_components.vendict_pulsa import coordinator as coord_mod
    from custom_components.vendict_pulsa.const import PENDING_HOLD, RESEND_AFTER

    dev, port = await fake_pulsa()
    entry = (await _user_flow(hass, port))["result"]
    await hass.async_block_till_done()
    coordinator = entry.runtime_data
    power = "switch.vendict_pulsa_power"
    t0 = coord_mod.time.monotonic()

    with patch.object(coord_mod.time, "monotonic", return_value=t0):
        await hass.services.async_call("switch", "turn_on", {"entity_id": power}, blocking=True)
    assert hass.states.get(power).state == "on"

    dev.params[DEV]["Power"] = False  # cloud still answers with the old value
    with patch.object(coord_mod.time, "monotonic", return_value=t0 + 1):
        await coordinator.async_refresh()
    assert hass.states.get(power).state == "on"  # held, not flipped back

    with patch.object(coord_mod.time, "monotonic", return_value=t0 + RESEND_AFTER + 0.1):
        await coordinator.async_refresh()  # still missing -> re-sent once
    assert dev.params[DEV]["Power"] is True

    dev.params[DEV]["Power"] = False  # device really refuses
    with patch.object(coord_mod.time, "monotonic", return_value=t0 + PENDING_HOLD + 1):
        await coordinator.async_refresh()
    await hass.async_block_till_done()
    assert hass.states.get(power).state == "off"  # gives up and shows the device value
    assert not coordinator._pending

    assert await hass.config_entries.async_unload(entry.entry_id)
