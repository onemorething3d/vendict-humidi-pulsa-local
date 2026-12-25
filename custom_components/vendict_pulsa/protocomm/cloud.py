"""Minimal ESP RainMaker REST client (Vendict private deployment).

Endpoints (from the app, v1.19.6):
    GET /v1/user/nodes?node_details=true            all nodes with config+params
    GET /v1/user/nodes?node_id=<id>&node_details=true
    GET /v1/user/nodes/params?node_id=<id>
    PUT /v1/user/nodes/params?node_id=<id>          body {"<device>": {"<param>": v}}

    POST /v1/login2  {"user_name","password"}      -> accesstoken/refreshtoken/idtoken
    POST /v1/login2  {"user_name","refreshtoken"}  -> new accesstoken

Confirmed on the real device (2026-12-05, fw 2.0.4): the Vendict backend
(``/api/app/my/rainmaker/user/sync``) hands the app a per-user RainMaker
account, and the app logs in with ``/v1/login2``. The access token goes in the
``Authorization`` header without a prefix and lives about an hour, so with a
user name and password the client logs in by itself and refreshes on 401.
A bare token (no credentials) still works until it expires.
"""

from __future__ import annotations

import asyncio
from typing import Any

import aiohttp

from .errors import ProtocommError

DEFAULT_BASE_URL = "https://f51xcgb0l4.execute-api.ap-northeast-2.amazonaws.com/prod"
API_VERSION = "v1"


class CloudError(ProtocommError):
    pass


class CloudAuthError(CloudError):
    pass


class RainMakerCloud:
    def __init__(
        self,
        token: str | None = None,
        *,
        username: str | None = None,
        password: str | None = None,
        base_url: str = DEFAULT_BASE_URL,
        auth_prefix: str = "",
        session: aiohttp.ClientSession | None = None,
        timeout: float = 10.0,
    ) -> None:
        self.base = base_url.rstrip("/") + "/" + API_VERSION
        self.token = token
        self.username = username
        self.password = password
        self.refresh_token: str | None = None
        self._login_lock = asyncio.Lock()
        self.auth_prefix = auth_prefix  # "" (RainMaker default) or "Bearer "
        self._session = session
        self._own = session is None
        self.timeout = timeout

    def _s(self) -> aiohttp.ClientSession:
        if self._session is None or self._session.closed:
            self._session = aiohttp.ClientSession()
            self._own = True
        return self._session

    @property
    def can_login(self) -> bool:
        return bool(self.username and self.password)

    async def _post_login(self, body: dict[str, str]) -> dict[str, Any]:
        try:
            async with self._s().post(
                self.base + "/login2",
                json=body,
                headers={"Content-Type": "application/json"},
                timeout=aiohttp.ClientTimeout(total=self.timeout),
            ) as resp:
                text = await resp.text()
                if resp.status in (400, 401, 403):
                    raise CloudAuthError(f"cloud login rejected (HTTP {resp.status})")
                if resp.status >= 400:
                    raise CloudError(f"cloud login: HTTP {resp.status}: {text[:200]}")
                data = await resp.json(content_type=None) if text else {}
        except (aiohttp.ClientError, asyncio.TimeoutError) as err:
            raise CloudError(f"cloud login: {err}") from err
        if not isinstance(data, dict) or not data.get("accesstoken"):
            raise CloudAuthError("cloud login returned no access token")
        return data

    async def login(self, *, force_password: bool = False) -> None:
        """Get a fresh access token (refresh token first, then password)."""
        if not self.can_login:
            raise CloudAuthError("access token expired and no cloud user name/password configured")
        async with self._login_lock:
            if self.refresh_token and not force_password:
                try:
                    data = await self._post_login({"user_name": self.username, "refreshtoken": self.refresh_token})
                    self.token = data["accesstoken"]
                    return
                except CloudAuthError:
                    self.refresh_token = None
            data = await self._post_login({"user_name": self.username, "password": self.password})
            self.token = data["accesstoken"]
            self.refresh_token = data.get("refreshtoken") or None

    async def _request(self, method: str, path: str, params: dict[str, str], body: Any = None) -> Any:
        if not self.token:
            await self.login()
        try:
            return await self._request_once(method, path, params, body)
        except CloudAuthError:
            if not self.can_login:
                raise
        await self.login()
        return await self._request_once(method, path, params, body)

    async def _request_once(self, method: str, path: str, params: dict[str, str], body: Any = None) -> Any:
        headers = {"Authorization": f"{self.auth_prefix}{self.token}", "Content-Type": "application/json"}
        try:
            async with self._s().request(
                method,
                self.base + path,
                params=params,
                json=body,
                headers=headers,
                timeout=aiohttp.ClientTimeout(total=self.timeout),
            ) as resp:
                text = await resp.text()
                if resp.status in (401, 403):
                    raise CloudAuthError(f"cloud auth failed (HTTP {resp.status})")
                if resp.status >= 400:
                    raise CloudError(f"cloud {method} {path}: HTTP {resp.status}: {text[:200]}")
                return await resp.json(content_type=None) if text else None
        except (aiohttp.ClientError, asyncio.TimeoutError) as err:
            raise CloudError(f"cloud {method} {path}: {err}") from err

    async def list_nodes(self) -> list[dict[str, Any]]:
        data = await self._request("GET", "/user/nodes", {"node_details": "true"})
        return list((data or {}).get("node_details") or [])

    async def get_node(self, node_id: str) -> dict[str, Any]:
        data = await self._request("GET", "/user/nodes", {"node_id": node_id, "node_details": "true"})
        nodes = (data or {}).get("node_details") or []
        if not nodes:
            raise CloudError(f"node {node_id} not found in cloud account")
        return nodes[0]

    async def get_node_config(self, node_id: str) -> dict[str, Any]:
        return (await self.get_node(node_id)).get("config") or {}

    async def get_params(self, node_id: str) -> dict[str, Any]:
        return await self._request("GET", "/user/nodes/params", {"node_id": node_id}) or {}

    async def set_params(self, node_id: str, params: dict[str, Any]) -> None:
        await self._request("PUT", "/user/nodes/params", {"node_id": node_id}, params)

    async def close(self) -> None:
        if self._own and self._session is not None and not self._session.closed:
            await self._session.close()
        self._session = None
