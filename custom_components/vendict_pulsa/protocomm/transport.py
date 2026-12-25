"""HTTP transport for esp_local_ctrl (protocomm_httpd).

protocomm_httpd (ESP-IDF ``protocomm_httpd.c``) identifies the session by the
cookie it hands out (``Set-Cookie: session=<u32>``) and compares the request's
``Cookie`` header with ``strcmp`` - so we send exactly ``session=<id>`` and
nothing else, and never let an aiohttp cookie jar add its own cookies.

A request without our cookie (or with a stale one) makes the device drop the
current session and open a new, unauthenticated one.
"""

from __future__ import annotations

import asyncio
import logging

import aiohttp

from .errors import SessionLostError, TransportError

_LOGGER = logging.getLogger(__name__)

DEFAULT_PORT = 8080  # CONFIG_ESP_RMAKER_LOCAL_CTRL_HTTP_PORT default
DEFAULT_TIMEOUT = 5.0
# SRP6a (sec2) makes the ESP32 do 3072-bit modular exponentiation per step.
HANDSHAKE_TIMEOUT = 15.0
EP_VERSION = "esp_local_ctrl/version"
EP_SESSION = "esp_local_ctrl/session"
EP_CONTROL = "esp_local_ctrl/control"
_HEADERS = {"Content-Type": "application/x-www-form-urlencoded", "Accept": "text/plain"}


class HttpTransport:
    """POSTs raw protocomm payloads and keeps the session cookie."""

    def __init__(
        self,
        host: str,
        port: int = DEFAULT_PORT,
        *,
        session: aiohttp.ClientSession | None = None,
        timeout: float = DEFAULT_TIMEOUT,
    ) -> None:
        self.host = host
        self.port = port
        self.timeout = timeout
        self._session = session
        self._own_session = session is None
        self.cookie: str | None = None

    @property
    def base_url(self) -> str:
        host = f"[{self.host}]" if ":" in self.host else self.host
        return f"http://{host}:{self.port}"

    def _get_session(self) -> aiohttp.ClientSession:
        if self._session is None or self._session.closed:
            self._session = aiohttp.ClientSession(
                cookie_jar=aiohttp.DummyCookieJar(),
                connector=aiohttp.TCPConnector(limit=1),
            )
            self._own_session = True
        return self._session

    def reset(self) -> None:
        """Forget the cookie: the next request starts a new device session."""
        self.cookie = None

    async def post(
        self, endpoint: str, data: bytes, *, expect_same_session: bool = False, timeout: float | None = None
    ) -> bytes:
        """POST ``data`` to ``/<endpoint>`` and return the raw body.

        With ``expect_same_session`` a new ``Set-Cookie`` (the device opened a
        fresh session for us) or an HTTP error raises :class:`SessionLostError`.
        """
        if not data:
            # protocomm_httpd rejects requests without a body ("Content length not found")
            raise ValueError("protocomm requests must not be empty")
        headers = dict(_HEADERS)
        if self.cookie:
            headers["Cookie"] = self.cookie
        url = f"{self.base_url}/{endpoint}"
        try:
            async with self._get_session().post(
                url,
                data=data,
                headers=headers,
                timeout=aiohttp.ClientTimeout(total=timeout or self.timeout),
                allow_redirects=False,
            ) as resp:
                body = await resp.read()
                new_cookie = _session_cookie(resp.headers.getall("Set-Cookie", []))
                status = resp.status
        except (aiohttp.ClientError, asyncio.TimeoutError, OSError) as err:
            raise TransportError(f"{url}: {err.__class__.__name__}: {err}") from err

        if status != 200:
            if expect_same_session:
                raise SessionLostError(f"{url}: HTTP {status} (session dropped?)")
            raise TransportError(f"{url}: HTTP {status}")
        if new_cookie:
            changed = self.cookie is not None and new_cookie != self.cookie
            self.cookie = new_cookie
            if changed and expect_same_session:
                raise SessionLostError(f"{url}: device started a new session")
        _LOGGER.debug("POST %s -> %d bytes", endpoint, len(body))
        return body

    async def close(self) -> None:
        if self._own_session and self._session is not None and not self._session.closed:
            await self._session.close()
        self._session = None


def _session_cookie(values: list[str]) -> str | None:
    for value in values:
        first = value.split(";", 1)[0].strip()
        if first.startswith("session="):
            return first
    return None
