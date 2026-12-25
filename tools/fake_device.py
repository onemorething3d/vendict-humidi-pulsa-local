"""Fake esp_local_ctrl device (RainMaker-style) for tests and dry runs.

Implements the DEVICE side of protocomm security 0/1/2 the way ESP-IDF v5.5.6
does (security1.c / security2.c / protocomm_httpd.c cookie handling), plus the
two RainMaker properties ``config`` and ``params``.

The node config below is a TEST FIXTURE ONLY. Real names, enums and bounds
come from the device (see README "실기기 확인 목록").

Run standalone:  python tools/fake_device.py --sec 2 --pop abcd1234 --port 8080
"""

from __future__ import annotations

import argparse
import copy
import hashlib
import json
import os
import secrets
import struct
import sys
from pathlib import Path

from aiohttp import web
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

# append, not insert: the integration dir has select.py/sensor.py etc. that would shadow stdlib
sys.path.append(str(Path(__file__).resolve().parents[1] / "custom_components" / "vendict_pulsa"))
sys.path.insert(0, str(Path(__file__).resolve().parent))
from protocomm import srp6a  # noqa: E402
from protocomm.pb import constants_pb2, esp_local_ctrl_pb2 as lc_pb2, sec0_pb2, sec1_pb2, sec2_pb2, session_pb2  # noqa: E402,F401

from pulsa_fixture import DEVICE, FIXTURE_CONFIG, FIXTURE_PARAMS  # noqa: E402,F401


class DeviceSession:
    """Device-side protocomm security state for one session."""

    def __init__(self, sec_ver: int, pop: str, username: str, patch: int, salt: bytes, verifier: bytes) -> None:
        self.sec_ver, self.pop, self.username, self.patch = sec_ver, pop, username, patch
        self.salt, self.verifier = salt, verifier
        self.ready = sec_ver == 0
        self._stream = None
        self._aes: AESGCM | None = None
        self._nonce = bytearray()

    # -- handshake ---------------------------------------------------------
    def handle(self, data: bytes) -> bytes:
        req = session_pb2.SessionData()
        req.ParseFromString(data)
        if req.sec_ver != self.sec_ver:
            raise ValueError("security scheme mismatch")
        resp = session_pb2.SessionData(sec_ver=self.sec_ver)
        if self.sec_ver == 0:
            resp.sec0.msg = sec0_pb2.S0_Session_Response
            resp.sec0.sr.status = constants_pb2.Success
        elif self.sec_ver == 1:
            self._sec1(req, resp)
        else:
            self._sec2(req, resp)
        return resp.SerializeToString()

    def _sec1(self, req, resp) -> None:
        if req.sec1.msg == sec1_pb2.Session_Command0:
            priv = X25519PrivateKey.generate()
            self._dev_pub = priv.public_key().public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw)
            self._cli_pub = req.sec1.sc0.client_pubkey
            shared = priv.exchange(X25519PublicKey.from_public_bytes(self._cli_pub))
            if self.pop:
                shared = bytes(a ^ b for a, b in zip(shared, hashlib.sha256(self.pop.encode()).digest()))
            rnd = os.urandom(16)
            self._stream = Cipher(algorithms.AES(shared), modes.CTR(rnd)).encryptor()
            resp.sec1.msg = sec1_pb2.Session_Response0
            resp.sec1.sr0.status = constants_pb2.Success
            resp.sec1.sr0.device_pubkey = self._dev_pub
            resp.sec1.sr0.device_random = rnd
        elif req.sec1.msg == sec1_pb2.Session_Command1:
            check = self._stream.update(req.sec1.sc1.client_verify_data)
            if check != self._dev_pub:
                raise PermissionError("Key mismatch")  # device returns ESP_FAIL -> HTTP 500
            resp.sec1.msg = sec1_pb2.Session_Response1
            resp.sec1.sr1.status = constants_pb2.Success
            resp.sec1.sr1.device_verify_data = self._stream.update(self._cli_pub)
            self.ready = True
        else:
            raise ValueError("bad sec1 msg")

    def _sec2(self, req, resp) -> None:
        n, g = srp6a.N_3072, srp6a.G_3072
        if req.sec2.msg == sec2_pb2.S2Session_Command0:
            if req.sec2.sc0.client_username.decode() != self.username:
                raise PermissionError("username mismatch")
            self._A = srp6a.bytes_to_long(req.sec2.sc0.client_pubkey)
            v = srp6a.bytes_to_long(self.verifier)
            self._v = v
            self._b = secrets.randbits(256) | (1 << 255)
            self._B = (srp6a.k_multiplier() * v + pow(g, self._b, n)) % n
            resp.sec2.msg = sec2_pb2.S2Session_Response0
            resp.sec2.sr0.status = constants_pb2.Success
            resp.sec2.sr0.device_pubkey = srp6a.long_to_bytes(self._B)
            resp.sec2.sr0.device_salt = self.salt
        elif req.sec2.msg == sec2_pb2.S2Session_Command1:
            u = srp6a._h(self._A, self._B, width=len(srp6a.long_to_bytes(n)))
            s_val = pow(self._A * pow(self._v, u, n), self._b, n)
            key = hashlib.sha512(srp6a.long_to_bytes(s_val)).digest()
            m = srp6a.calculate_m(self.username, srp6a.bytes_to_long(self.salt), self._A, self._B, key)
            if req.sec2.sc1.client_proof != m:
                raise PermissionError("Failed to authenticate client proof")
            self._nonce = bytearray(os.urandom(12))
            self._aes = AESGCM(key[:32])
            resp.sec2.msg = sec2_pb2.S2Session_Response1
            resp.sec2.sr1.status = constants_pb2.Success
            resp.sec2.sr1.device_proof = srp6a.calculate_h_amk(self._A, m, key)
            resp.sec2.sr1.device_nonce = bytes(self._nonce)
            self.ready = True
        else:
            raise ValueError("bad sec2 msg")

    # -- data ----------------------------------------------------------------
    def _inc(self) -> None:
        if self.patch >= 1:
            self._nonce[8:] = struct.pack(">I", struct.unpack(">I", self._nonce[8:])[0] + 1)

    def decrypt(self, data: bytes) -> bytes:
        if not self.ready:
            raise PermissionError("session not established")
        if self.sec_ver == 0:
            return data
        if self.sec_ver == 1:
            return self._stream.update(data)
        nonce = bytes(self._nonce)
        self._inc()
        return self._aes.decrypt(nonce, data, None)

    def encrypt(self, data: bytes) -> bytes:
        if self.sec_ver == 0:
            return data
        if self.sec_ver == 1:
            return self._stream.update(data)
        out = self._aes.encrypt(bytes(self._nonce), data, None)
        self._inc()
        return out


class FakeDevice:
    def __init__(self, sec_ver: int = 1, pop: str = "abcd1234", *, patch: int = 1, username: str = "wifiprov",
                 report_sec_ver: bool = True, config: dict | None = None, params: dict | None = None,
                 fail_mode: str = "close") -> None:
        self.sec_ver, self.pop, self.patch, self.username = sec_ver, pop, patch, username
        self.report_sec_ver = report_sec_ver
        # "close": like esp_http_server when a handler returns ESP_FAIL (socket closed,
        # no response). "500": answer HTTP 500 instead.
        self.fail_mode = fail_mode
        self.config = copy.deepcopy(config or FIXTURE_CONFIG)
        self.params = copy.deepcopy(params or FIXTURE_PARAMS)
        self.params.setdefault("Local Control", {"POP": pop, "Type": sec_ver})
        self.salt, self.verifier = srp6a.generate_salt_and_verifier(username, pop) if pop else (b"", b"")
        self.cookie_session_id: int | None = None
        self.session: DeviceSession | None = None
        self.set_log: list[dict] = []
        self.handshakes = 0

    def steal_session(self) -> None:
        """Simulate the phone app connecting: our cookie becomes stale."""
        self.cookie_session_id = secrets.randbits(32)
        self.session = DeviceSession(self.sec_ver, self.pop, self.username, self.patch, self.salt, self.verifier)

    def app(self) -> web.Application:
        app = web.Application()
        for ep in ("version", "session", "control"):
            app.router.add_post(f"/esp_local_ctrl/{ep}", self._handler)
        return app

    async def _handler(self, request: web.Request) -> web.Response:
        body = await request.read()
        cookie = request.headers.get("Cookie")
        same = cookie is not None and self.cookie_session_id is not None and cookie == f"session={self.cookie_session_id}"
        if not same:
            self.cookie_session_id = secrets.randbits(32)
            self.session = DeviceSession(self.sec_ver, self.pop, self.username, self.patch, self.salt, self.verifier)
        if not body:
            return self._fail(request)
        ep = request.path.rsplit("/", 1)[-1]
        try:
            if ep == "version":
                out = json.dumps({"local_ctrl": {"ver": "v1.0", **({"sec_ver": self.sec_ver} if self.report_sec_ver else {}),
                                                 "sec_patch_ver": self.patch}}).encode()
            elif ep == "session":
                out = self.session.handle(body)
                if self.session.ready:
                    self.handshakes += 1
            else:
                out = self.session.encrypt(self._control(self.session.decrypt(body)))
        except Exception:  # noqa: BLE001 - protocomm handler returned ESP_FAIL
            return self._fail(request)
        headers = {} if same else {"Set-Cookie": f"session={self.cookie_session_id}"}
        return web.Response(body=out, headers=headers)

    def _fail(self, request: web.Request) -> web.Response:
        if self.fail_mode == "close" and request.transport is not None:
            request.transport.close()
        return web.Response(status=500)

    def _props(self) -> list[tuple[str, int, int, bytes]]:
        return [
            ("config", 1, 1, json.dumps(self.config).encode()),
            ("params", 2, 0, json.dumps(self.params).encode()),
        ]

    def _control(self, data: bytes) -> bytes:
        req = lc_pb2.LocalCtrlMessage()
        req.ParseFromString(data)
        resp = lc_pb2.LocalCtrlMessage()
        props = self._props()
        if req.msg == lc_pb2.TypeCmdGetPropertyCount:
            resp.msg = lc_pb2.TypeRespGetPropertyCount
            resp.resp_get_prop_count.status = constants_pb2.Success
            resp.resp_get_prop_count.count = len(props)
        elif req.msg == lc_pb2.TypeCmdGetPropertyValues:
            resp.msg = lc_pb2.TypeRespGetPropertyValues
            if any(i >= len(props) for i in req.cmd_get_prop_vals.indices):
                resp.resp_get_prop_vals.status = constants_pb2.InvalidArgument
            else:
                resp.resp_get_prop_vals.status = constants_pb2.Success
                for i in req.cmd_get_prop_vals.indices:
                    name, typ, flags, value = props[i]
                    resp.resp_get_prop_vals.props.add(status=constants_pb2.Success, name=name, type=typ, flags=flags, value=value)
        elif req.msg == lc_pb2.TypeCmdSetPropertyValues:
            resp.msg = lc_pb2.TypeRespSetPropertyValues
            status = constants_pb2.Success
            for p in req.cmd_set_prop_vals.props:
                if p.index >= len(props) or props[p.index][2] & 1:
                    status = constants_pb2.InvalidArgument
                    break
                change = json.loads(p.value)
                self.set_log.append(change)
                for dev, vals in change.items():
                    self.params.setdefault(dev, {}).update(vals)
            resp.resp_set_prop_vals.status = status
        return resp.SerializeToString()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--sec", type=int, default=1, choices=(0, 1, 2))
    ap.add_argument("--pop", default="abcd1234")
    ap.add_argument("--patch", type=int, default=1)
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8080)
    a = ap.parse_args()
    dev = FakeDevice(a.sec, a.pop, patch=a.patch)
    print(f"fake Pulsa on http://{a.host}:{a.port} sec{a.sec} patch{a.patch}")
    web.run_app(dev.app(), host=a.host, port=a.port, print=None)


if __name__ == "__main__":
    main()


def fake_cloud_app(dev: FakeDevice, token: str, login: tuple[str, str] | None = None) -> web.Application:
    """Minimal RainMaker REST stand-in sharing the fake device's state.

    ``token`` is always accepted; with ``login=(user, password)`` it also serves
    ``POST /v1/login2`` (password and refreshtoken grants) and accepts the
    tokens it hands out (``dev.cloud_tokens``; clear it to expire them).
    """
    dev.cloud_tokens = set()
    dev.cloud_logins = 0

    def auth(request: web.Request) -> None:
        got = request.headers.get("Authorization")
        if got != token and got not in dev.cloud_tokens:
            raise web.HTTPUnauthorized()

    async def login2(request: web.Request) -> web.Response:
        body = await request.json()
        if login is None or body.get("user_name") != login[0]:
            raise web.HTTPUnauthorized()
        if body.get("password") != login[1] and body.get("refreshtoken") != "REFRESH":
            raise web.HTTPUnauthorized()
        dev.cloud_logins += 1
        new = f"AT{dev.cloud_logins}"
        dev.cloud_tokens.add(new)
        return web.json_response({"status": "success", "accesstoken": new, "refreshtoken": "REFRESH", "idtoken": "x"})

    async def nodes(request: web.Request) -> web.Response:
        auth(request)
        return web.json_response({"node_details": [{"id": dev.config["node_id"], "config": dev.config, "params": dev.params}]})

    async def get_params(request: web.Request) -> web.Response:
        auth(request)
        return web.json_response(dev.params)

    async def put_params(request: web.Request) -> web.Response:
        auth(request)
        for d, vals in (await request.json()).items():
            dev.params.setdefault(d, {}).update(vals)
        return web.json_response({"status": "success"})

    app = web.Application()
    app.router.add_post("/prod/v1/login2", login2)
    app.router.add_get("/prod/v1/user/nodes", nodes)
    app.router.add_get("/prod/v1/user/nodes/params", get_params)
    app.router.add_put("/prod/v1/user/nodes/params", put_params)
    return app
