"""protocomm / esp_local_ctrl tests against the fake device (no Home Assistant)."""

from __future__ import annotations

import importlib
import json
import sys
import types
from pathlib import Path

import pytest
from aiohttp.test_utils import TestServer

from fake_device import DEVICE, DeviceSession, FakeDevice
from protocomm import (
    AuthenticationError,
    LocalCtrlClient,
    NodeMeta,
    Security0,
    Security1,
    Security2,
    srp6a,
)
from protocomm.pb import esp_local_ctrl_pb2 as lc_pb2, session_pb2

REF = Path(__file__).resolve().parents[2] / "_ref" / "esp-idf" / "tools" / "esp_prov"


# --------------------------------------------------------------------- helpers
def handshake_direct(client_sec, device: DeviceSession) -> None:
    resp = None
    while (req := client_sec.next_request(resp)) is not None:
        resp = device.handle(req)


def make_session(sec_ver: int, pop: str = "abcd1234", patch: int = 1) -> DeviceSession:
    salt, verifier = srp6a.generate_salt_and_verifier("wifiprov", pop) if pop else (b"", b"")
    return DeviceSession(sec_ver, pop, "wifiprov", patch, salt, verifier)


@pytest.fixture
async def device_server():
    servers = []

    async def start(dev: FakeDevice):
        server = TestServer(dev.app(), host="127.0.0.1")
        await server.start_server()
        servers.append(server)
        return server

    yield start
    for s in servers:
        await s.close()


# ------------------------------------------------------------- protobuf layer
def test_local_ctrl_message_roundtrip():
    msg = lc_pb2.LocalCtrlMessage(msg=lc_pb2.TypeCmdSetPropertyValues)
    msg.cmd_set_prop_vals.props.add(index=1, value=b'{"Humidifier":{"Power":true}}')
    data = msg.SerializeToString()
    back = lc_pb2.LocalCtrlMessage()
    back.ParseFromString(data)
    assert back.WhichOneof("payload") == "cmd_set_prop_vals"
    assert back.cmd_set_prop_vals.props[0].index == 1
    assert json.loads(back.cmd_set_prop_vals.props[0].value) == {"Humidifier": {"Power": True}}


def test_wire_bytes_match_protocol():
    # field numbers from esp_local_ctrl.proto: msg=1, cmd_get_prop_count=10
    msg = lc_pb2.LocalCtrlMessage(msg=lc_pb2.TypeCmdGetPropertyCount)
    msg.cmd_get_prop_count.SetInParent()
    assert msg.SerializeToString() == bytes([0x52, 0x00])  # msg=0 omitted, field 10 len 0
    sd = session_pb2.SessionData(sec_ver=session_pb2.SecScheme1)
    sd.sec1.sc0.client_pubkey = b"\x01" * 32
    raw = sd.SerializeToString()
    assert raw[:2] == bytes([0x10, 0x01])  # field 2 (sec_ver) = 1
    assert raw[2] == 0x5A  # field 11 (sec1), length-delimited


# ---------------------------------------------------------- security (direct)
@pytest.mark.parametrize("pop", ["abcd1234", ""])
def test_sec1_roundtrip(pop):
    dev = make_session(1, pop)
    cli = Security1(pop)
    handshake_direct(cli, dev)
    for payload in (b"hello", b"x" * 100, b"\x00" * 7):
        assert dev.decrypt(cli.encrypt(payload)) == payload
        assert cli.decrypt(dev.encrypt(payload[::-1])) == payload[::-1]


def test_sec1_wrong_pop_rejected():
    dev = make_session(1, "right")
    cli = Security1("wrong")
    with pytest.raises(PermissionError):
        handshake_direct(cli, dev)


@pytest.mark.parametrize("patch", [0, 1])
def test_sec2_roundtrip(patch):
    dev = make_session(2, "abcd1234", patch)
    cli = Security2("abcd1234", sec_patch_ver=patch)
    handshake_direct(cli, dev)
    for payload in (b"one", b"two", b"three" * 50):
        assert dev.decrypt(cli.encrypt(payload)) == payload
        assert cli.decrypt(dev.encrypt(payload)) == payload


def test_sec2_patch_mismatch_fails():
    dev = make_session(2, "abcd1234", 1)
    cli = Security2("abcd1234", sec_patch_ver=0)
    handshake_direct(cli, dev)
    assert dev.decrypt(cli.encrypt(b"first")) == b"first"  # same nonce for the first message
    with pytest.raises(Exception):
        cli.decrypt(dev.encrypt(b"second"))


def test_sec2_wrong_pop_rejected():
    dev = make_session(2, "right")
    cli = Security2("wrong")
    with pytest.raises(PermissionError):
        handshake_direct(cli, dev)


def test_sec0():
    dev = make_session(0, "")
    cli = Security0()
    handshake_direct(cli, dev)
    assert dev.decrypt(cli.encrypt(b"abc")) == b"abc"


def test_srp_known_answer():
    """Device and client derive the same key with a fixed salt (independent math check)."""
    salt = bytes.fromhex("8d2f1c5a3e4b6071a9b8c7d6e5f40312")
    verifier = srp6a.long_to_bytes(pow(srp6a.G_3072, srp6a.calculate_x(salt, "wifiprov", "pop"), srp6a.N_3072))
    dev = DeviceSession(2, "pop", "wifiprov", 1, salt, verifier)
    cli = Security2("pop")
    handshake_direct(cli, dev)
    assert cli._srp.authenticated


# ------------------------------------------- cross-check with ESP-IDF esp_prov
@pytest.fixture
def esp_prov_security():
    """Import the ORIGINAL esp_prov security classes (ESP-IDF v5.5.6) if the
    reference checkout exists. Their `proto` module is replaced by our pb2
    modules (same .proto files)."""
    if not REF.exists():
        pytest.skip("ESP-IDF reference checkout (_ref/) not present")
    from protocomm.pb import constants_pb2, sec0_pb2, sec1_pb2, sec2_pb2

    saved = {k: sys.modules.get(k) for k in ("proto", "utils", "security")}
    sys.modules["proto"] = types.SimpleNamespace(
        session_pb2=session_pb2, sec0_pb2=sec0_pb2, sec1_pb2=sec1_pb2, sec2_pb2=sec2_pb2, constants_pb2=constants_pb2
    )
    sys.modules.pop("utils", None)
    sys.modules.pop("security", None)
    sys.path.insert(0, str(REF))
    try:
        yield importlib.import_module("security")
    finally:
        sys.path.remove(str(REF))
        for k, v in saved.items():
            if v is None:
                sys.modules.pop(k, None)
            else:
                sys.modules[k] = v
        for k in [k for k in sys.modules if k.startswith("security.") or k.startswith("utils.")]:
            sys.modules.pop(k, None)


def _esp_prov_handshake(sec, device: DeviceSession) -> None:
    resp = None
    while True:
        req = sec.security_session(resp)
        if req is None:
            return
        out = device.handle(req.encode("latin-1"))
        resp = out.decode("latin-1")


def test_reference_esp_prov_sec1_against_fake_device(esp_prov_security):
    dev = make_session(1, "abcd1234")
    sec = esp_prov_security.Security1("abcd1234", False)
    _esp_prov_handshake(sec, dev)
    assert dev.decrypt(sec.encrypt_data(b"ping")) == b"ping"
    assert sec.decrypt_data(dev.encrypt(b"pong")) == b"pong"


@pytest.mark.parametrize("patch", [0, 1])
def test_reference_esp_prov_sec2_against_fake_device(esp_prov_security, patch):
    dev = make_session(2, "abcd1234", patch)
    sec = esp_prov_security.Security2(patch, "wifiprov", "abcd1234", False)
    _esp_prov_handshake(sec, dev)
    assert dev.decrypt(sec.encrypt_data(b"ping")) == b"ping"
    assert sec.decrypt_data(dev.encrypt(b"pong")) == b"pong"
    assert dev.decrypt(sec.encrypt_data(b"again")) == b"again"


def test_reference_sec2_and_ours_produce_same_proof(esp_prov_security):
    """Feed identical a, salt and B to esp_prov's Srp6a and ours: same M and key."""
    ref_srp = importlib.import_module("security.srp6a")
    ref = ref_srp.Srp6a("wifiprov", "abcd1234")
    ours = srp6a.Srp6aClient("wifiprov", "abcd1234")
    ours.a, ours.A = ref.a, ref.A
    salt, verifier = srp6a.generate_salt_and_verifier("wifiprov", "abcd1234")
    b = 0x1234567890ABCDEF << 200
    v = srp6a.bytes_to_long(verifier)
    big_b = srp6a.long_to_bytes((srp6a.k_multiplier() * v + pow(srp6a.G_3072, b, srp6a.N_3072)) % srp6a.N_3072)
    assert ref.process_challenge(salt, big_b) == ours.process_challenge(salt, big_b)
    assert ref.K == ours.key


# ----------------------------------------------------------- client over HTTP
@pytest.mark.parametrize(("sec", "patch"), [(0, 0), (1, 0), (1, 1), (2, 0), (2, 1)])
async def test_client_end_to_end(device_server, sec, patch):
    dev = FakeDevice(sec, "abcd1234" if sec else "", patch=patch)
    server = await device_server(dev)
    client = LocalCtrlClient("127.0.0.1", server.port, pop=dev.pop)  # security type auto from /version
    try:
        props = await client.get_properties()
        assert [(p.name, p.type, p.readonly) for p in props] == [("config", 1, True), ("params", 2, False)]
        meta = NodeMeta.from_config(await client.get_node_config())
        assert meta.device().name == DEVICE
        await client.set_params({DEVICE: {"Power": True, "Mist Level Left": 70}})
        params = await client.get_params()
        assert params[DEVICE]["Power"] is True
        assert params[DEVICE]["Mist Level Left"] == 70
        assert dev.handshakes == 1
    finally:
        await client.close()


async def test_client_rehandshakes_when_phone_steals_session(device_server):
    dev = FakeDevice(1, "abcd1234")
    server = await device_server(dev)
    client = LocalCtrlClient("127.0.0.1", server.port, security_type=1, pop="abcd1234")
    try:
        await client.get_params()
        dev.steal_session()
        params = await client.get_params()
        assert DEVICE in params
        assert dev.handshakes == 2
    finally:
        await client.close()


async def test_client_wrong_pop(device_server):
    dev = FakeDevice(2, "right-pop")
    server = await device_server(dev)
    client = LocalCtrlClient("127.0.0.1", server.port, pop="wrong-pop")
    try:
        with pytest.raises(AuthenticationError):
            await client.connect()
    finally:
        await client.close()


async def test_client_needs_security_type_when_not_reported(device_server):
    dev = FakeDevice(1, "abcd1234", report_sec_ver=False)
    server = await device_server(dev)
    client = LocalCtrlClient("127.0.0.1", server.port, pop="abcd1234")
    try:
        with pytest.raises(Exception, match="security"):
            await client.connect()
        client.security_type = 1
        assert DEVICE in await client.get_params()
    finally:
        await client.close()


def test_model_local_control_values():
    from fake_device import FIXTURE_CONFIG

    meta = NodeMeta.from_config(FIXTURE_CONFIG)
    assert meta.local_control() == ("Local Control", "POP", "Type")
    assert meta.local_control_values({"Local Control": {"POP": "p", "Type": 2}}) == {
        "service": "Local Control",
        "pop": "p",
        "type": 2,
    }
    lvl = meta.device().params["Mist Level Left"]
    assert lvl.coerce("55") == 55
    with pytest.raises(ValueError):
        lvl.coerce(5)
    assert meta.device().params["Power"].coerce("on") is True
    with pytest.raises(ValueError):
        meta.device().params["Mist Channel"].coerce("Up")


@pytest.mark.parametrize("fail_mode", ["close", "500"])
@pytest.mark.parametrize("sec", [1, 2])
async def test_failure_styles(device_server, fail_mode, sec):
    """Real esp_http_server closes the socket when a protocomm handler fails;
    both that and an HTTP 500 must give the same client behaviour."""
    dev = FakeDevice(sec, "right-pop", fail_mode=fail_mode)
    server = await device_server(dev)
    bad = LocalCtrlClient("127.0.0.1", server.port, pop="wrong-pop")
    good = LocalCtrlClient("127.0.0.1", server.port, pop="right-pop")
    try:
        with pytest.raises(AuthenticationError):
            await bad.connect()
        assert DEVICE in await good.get_params()
        for _ in range(3):  # phone app takes the session repeatedly
            dev.steal_session()
            await good.set_params({DEVICE: {"Power": True}})
        assert dev.params[DEVICE]["Power"] is True
        assert good.handshakes == 4
    finally:
        await bad.close()
        await good.close()
