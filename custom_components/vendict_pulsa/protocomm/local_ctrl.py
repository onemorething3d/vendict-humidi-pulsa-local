"""esp_local_ctrl client (HTTP + protocomm security 0/1/2).

Flow (matches ESP-IDF ``esp_local_ctrl.py`` and the RainMaker apps):

1. ``POST /esp_local_ctrl/version``  -> ``{"local_ctrl":{"ver","sec_ver","sec_patch_ver"}}``
   (older firmware may answer a plain version string)
2. ``POST /esp_local_ctrl/session`` x N  (security handshake, same cookie)
3. ``POST /esp_local_ctrl/control``     (encrypted ``LocalCtrlMessage``)

RainMaker registers two properties: ``config`` (type 1, read-only, node config
JSON) and ``params`` (type 2, node params JSON). Setting ``params`` with
``{"<device>": {"<param>": value}}`` changes values. Indices are looked up by
name, never hard-coded.
"""

from __future__ import annotations

import asyncio
import json
import logging
from dataclasses import dataclass
from typing import Any

import aiohttp

from .errors import AuthenticationError, DeviceStatusError, HandshakeError, ProtocommError, SessionLostError, TransportError
from .pb import constants_pb2, esp_local_ctrl_pb2 as lc_pb2
from .security import SEC2_DEFAULT_USERNAME, Security, make_security
from .transport import DEFAULT_PORT, DEFAULT_TIMEOUT, EP_CONTROL, EP_SESSION, EP_VERSION, HANDSHAKE_TIMEOUT, HttpTransport

_LOGGER = logging.getLogger(__name__)

PROP_CONFIG = "config"
PROP_PARAMS = "params"
FLAG_READONLY = 1


@dataclass(slots=True)
class Property:
    index: int
    name: str
    type: int
    flags: int
    value: bytes

    @property
    def readonly(self) -> bool:
        return bool(self.flags & FLAG_READONLY)

    def json(self) -> Any:
        return json.loads(self.value.decode("utf-8"))


@dataclass(slots=True)
class VersionInfo:
    raw: str
    ver: str | None = None
    sec_ver: int | None = None
    sec_patch_ver: int = 0

    @classmethod
    def parse(cls, body: bytes) -> VersionInfo:
        text = body.decode("latin-1")
        try:
            info = json.loads(text)
        except ValueError:
            return cls(raw=text, ver=text.strip() or None)
        lc = info.get("local_ctrl", {}) if isinstance(info, dict) else {}
        sec_ver = lc.get("sec_ver")
        return cls(
            raw=text,
            ver=lc.get("ver"),
            sec_ver=int(sec_ver) if sec_ver is not None else None,
            sec_patch_ver=int(lc.get("sec_patch_ver", 0) or 0),
        )


class LocalCtrlClient:
    """Async client. All calls are serialised (sec1 uses one shared CTR stream)."""

    def __init__(
        self,
        host: str,
        port: int = DEFAULT_PORT,
        *,
        security_type: int | None = None,
        pop: str | None = None,
        sec2_username: str = SEC2_DEFAULT_USERNAME,
        session: aiohttp.ClientSession | None = None,
        timeout: float = DEFAULT_TIMEOUT,
    ) -> None:
        self.transport = HttpTransport(host, port, session=session, timeout=timeout)
        self.security_type = security_type
        self.pop = pop
        self.sec2_username = sec2_username
        self.version: VersionInfo | None = None
        self._sec: Security | None = None
        self._props: dict[str, int] = {}
        self._lock = asyncio.Lock()
        self.handshakes = 0  # for diagnostics

    @property
    def connected(self) -> bool:
        return self._sec is not None

    # ------------------------------------------------------------------ session
    async def connect(self) -> None:
        async with self._lock:
            await self._connect()

    async def _connect(self) -> None:
        self._sec = None
        self.transport.reset()
        self.version = VersionInfo.parse(await self.transport.post(EP_VERSION, b"---"))
        sec_ver = self.security_type if self.security_type is not None else self.version.sec_ver
        if sec_ver is None:
            raise HandshakeError(
                "device did not report its security scheme; set security_type (0/1/2) explicitly"
            )
        if self.security_type is not None and self.version.sec_ver is not None and self.version.sec_ver != self.security_type:
            _LOGGER.warning(
                "configured security %s but device reports %s; using configured value",
                self.security_type,
                self.version.sec_ver,
            )
        sec = make_security(
            sec_ver, self.pop, username=self.sec2_username, sec_patch_ver=self.version.sec_patch_ver
        )
        response: bytes | None = None
        step = 0
        while (request := sec.next_request(response)) is not None:
            try:
                response = await self.transport.post(
                    EP_SESSION, request, timeout=max(HANDSHAKE_TIMEOUT, self.transport.timeout)
                )
            except TransportError as err:
                # the device closes the request with an error on a bad proof
                if step >= 1 and sec_ver in (1, 2):
                    raise AuthenticationError(
                        f"handshake rejected at step {step + 1} - wrong PoP or security type? ({err})"
                    ) from err
                raise
            step += 1
        self._sec = sec
        self.handshakes += 1
        self._props = {}
        _LOGGER.debug("esp_local_ctrl session established (sec%s, patch %s)", sec_ver, self.version.sec_patch_ver)

    async def close(self) -> None:
        self._sec = None
        await self.transport.close()

    async def _call(self, message: lc_pb2.LocalCtrlMessage) -> lc_pb2.LocalCtrlMessage:
        """Encrypt, send, decrypt. Re-handshake once if the session was dropped."""
        for attempt in (1, 2):
            if self._sec is None:
                await self._connect()
            assert self._sec is not None
            try:
                body = await self.transport.post(
                    EP_CONTROL, self._sec.encrypt(message.SerializeToString()), expect_same_session=True
                )
                plain = self._sec.decrypt(body)
                resp = lc_pb2.LocalCtrlMessage()
                resp.ParseFromString(plain)
                return resp
            except (SessionLostError, TransportError, ProtocommError) as err:
                self._sec = None
                if attempt == 2 or isinstance(err, AuthenticationError):
                    raise
                _LOGGER.debug("control request failed (%s); re-handshaking", err)
            except Exception as err:  # decrypt/parse failure => stream out of sync
                self._sec = None
                if attempt == 2:
                    raise ProtocommError(f"bad control response: {err}") from err
                _LOGGER.debug("bad control response (%s); re-handshaking", err)
        raise AssertionError("unreachable")

    # --------------------------------------------------------------- raw props
    async def get_property_count(self) -> int:
        async with self._lock:
            return await self._get_property_count()

    async def _get_property_count(self) -> int:
        msg = lc_pb2.LocalCtrlMessage(msg=lc_pb2.TypeCmdGetPropertyCount)
        msg.cmd_get_prop_count.SetInParent()
        resp = await self._call(msg)
        _check(resp.resp_get_prop_count.status, "get_prop_count")
        return resp.resp_get_prop_count.count

    async def get_properties(self, indices: list[int] | None = None) -> list[Property]:
        async with self._lock:
            return await self._get_properties(indices)

    async def _get_properties(self, indices: list[int] | None = None) -> list[Property]:
        if indices is None:
            indices = list(range(await self._get_property_count()))
        msg = lc_pb2.LocalCtrlMessage(msg=lc_pb2.TypeCmdGetPropertyValues)
        msg.cmd_get_prop_vals.indices.extend(indices)
        resp = await self._call(msg)
        _check(resp.resp_get_prop_vals.status, "get_prop_vals")
        props = [
            Property(index=i, name=p.name, type=p.type, flags=p.flags, value=p.value)
            for i, p in zip(indices, resp.resp_get_prop_vals.props)
        ]
        for p in props:
            self._props[p.name] = p.index
        return props

    async def set_properties(self, values: dict[int, bytes]) -> None:
        async with self._lock:
            await self._set_properties(values)

    async def _set_properties(self, values: dict[int, bytes]) -> None:
        msg = lc_pb2.LocalCtrlMessage(msg=lc_pb2.TypeCmdSetPropertyValues)
        for index, value in values.items():
            msg.cmd_set_prop_vals.props.add(index=index, value=value)
        resp = await self._call(msg)
        _check(resp.resp_set_prop_vals.status, "set_prop_vals")

    # ------------------------------------------------------------ RainMaker API
    async def _index(self, name: str) -> int:
        if name not in self._props:
            await self._get_properties()
        if name not in self._props:
            raise ProtocommError(f"device has no property named {name!r} (have {sorted(self._props)})")
        return self._props[name]

    async def _get_json(self, name: str) -> Any:
        for _attempt in (1, 2):
            index = await self._index(name)
            prop = (await self._get_properties([index]))[0]
            if prop.name == name:
                return prop.json()
            self._props = {}  # property table changed (new session / firmware); look up again
        raise ProtocommError(f"property {name!r} moved")

    async def get_node_config(self) -> dict[str, Any]:
        async with self._lock:
            return await self._get_json(PROP_CONFIG)

    async def get_params(self) -> dict[str, Any]:
        async with self._lock:
            return await self._get_json(PROP_PARAMS)

    async def set_params(self, params: dict[str, Any]) -> None:
        """``params`` = ``{"<device>": {"<param>": value}}``."""
        payload = json.dumps(params, separators=(",", ":")).encode()
        async with self._lock:
            index = await self._index(PROP_PARAMS)
            await self._set_properties({index: payload})


def _check(status: int, what: str) -> None:
    if status != constants_pb2.Success:
        raise DeviceStatusError(what, status)
