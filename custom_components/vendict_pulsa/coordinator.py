"""DataUpdateCoordinator: local esp_local_ctrl first (if a host is set), RainMaker cloud fallback."""

from __future__ import annotations

import logging
import time
from datetime import timedelta
from typing import Any

import aiohttp

from homeassistant.config_entries import ConfigEntry
from homeassistant.const import CONF_HOST, CONF_PORT
from homeassistant.core import CALLBACK_TYPE, HassJob, HomeAssistant, callback
from homeassistant.exceptions import ConfigEntryAuthFailed, HomeAssistantError
from homeassistant.helpers.aiohttp_client import async_create_clientsession
from homeassistant.helpers.event import async_call_later
from homeassistant.helpers.update_coordinator import DataUpdateCoordinator, UpdateFailed

from .const import (
    CONF_CLOUD_AUTH_PREFIX,
    CONF_CLOUD_BASE_URL,
    CONF_CLOUD_ENABLED,
    CONF_CLOUD_PASSWORD,
    CONF_CLOUD_TOKEN,
    CONF_CLOUD_USERNAME,
    CONF_DEVICE_NAME,
    CONF_NODE_ID,
    CONF_POP,
    CONF_SCAN_INTERVAL,
    CONF_SECURITY_TYPE,
    CONFIRM_DELAYS,
    DEFAULT_PORT,
    DEFAULT_SCAN_INTERVAL,
    DOMAIN,
    PENDING_HOLD,
    RESEND_AFTER,
    SECURITY_AUTO,
)
from .protocomm import (
    DEFAULT_BASE_URL,
    AuthenticationError,
    CloudAuthError,
    DeviceMeta,
    LocalCtrlClient,
    NodeMeta,
    ProtocommError,
    RainMakerCloud,
)

_LOGGER = logging.getLogger(__name__)

type PulsaConfigEntry = ConfigEntry[PulsaCoordinator]


def security_from_conf(value: Any) -> int | None:
    if value in (None, "", SECURITY_AUTO):
        return None
    return int(value)


def make_local_client(hass: HomeAssistant, data: dict[str, Any]) -> LocalCtrlClient:
    return LocalCtrlClient(
        data[CONF_HOST],
        int(data.get(CONF_PORT) or DEFAULT_PORT),
        security_type=security_from_conf(data.get(CONF_SECURITY_TYPE)),
        pop=data.get(CONF_POP) or None,
        # protocomm_httpd compares the Cookie header verbatim: no cookie jar.
        session=async_create_clientsession(hass, cookie_jar=aiohttp.DummyCookieJar()),
    )


class PulsaCoordinator(DataUpdateCoordinator[dict[str, Any]]):
    """Holds node metadata and the latest params of the configured device."""

    config_entry: PulsaConfigEntry

    def __init__(self, hass: HomeAssistant, entry: PulsaConfigEntry) -> None:
        interval = int(entry.options.get(CONF_SCAN_INTERVAL, DEFAULT_SCAN_INTERVAL))
        super().__init__(
            hass,
            _LOGGER,
            config_entry=entry,
            name=f"{DOMAIN} {entry.title}",
            update_interval=timedelta(seconds=interval),
        )
        # Local control is optional: the Pulsa (fw 2.0.4) advertises a Local
        # Control service but keeps no port open, so cloud-only entries have no host.
        self.local: LocalCtrlClient | None = make_local_client(hass, dict(entry.data)) if entry.data.get(CONF_HOST) else None
        self.cloud: RainMakerCloud | None = None
        conf = {**entry.data, **entry.options}
        has_auth = conf.get(CONF_CLOUD_TOKEN) or (conf.get(CONF_CLOUD_USERNAME) and conf.get(CONF_CLOUD_PASSWORD))
        if conf.get(CONF_CLOUD_ENABLED) and has_auth and entry.data.get(CONF_NODE_ID):
            self.cloud = RainMakerCloud(
                conf.get(CONF_CLOUD_TOKEN) or None,
                username=conf.get(CONF_CLOUD_USERNAME) or None,
                password=conf.get(CONF_CLOUD_PASSWORD) or None,
                base_url=conf.get(CONF_CLOUD_BASE_URL) or DEFAULT_BASE_URL,
                auth_prefix=conf.get(CONF_CLOUD_AUTH_PREFIX) or "",
                session=async_create_clientsession(hass),
            )
        self.node_id: str | None = entry.data.get(CONF_NODE_ID)
        self.meta: NodeMeta | None = None
        self.device_name: str = entry.data.get(CONF_DEVICE_NAME) or ""
        self.source: str | None = None  # "local" | "cloud"
        self.last_local_error: str | None = None
        # param -> [wanted value, written at (monotonic), re-sent?]
        self._pending: dict[str, list[Any]] = {}
        self._confirm_unsubs: list[CALLBACK_TYPE] = []

    # ----------------------------------------------------------- lifecycle
    async def _async_setup(self) -> None:
        """Load the node config once (local, else cloud)."""
        config: dict[str, Any] | None = None
        try:
            config = await self._local().get_node_config()
        except AuthenticationError as err:
            raise ConfigEntryAuthFailed(str(err)) from err
        except ProtocommError as err:
            self.last_local_error = str(err)
            if self.cloud is None or not self.node_id:
                raise UpdateFailed(f"cannot read node config locally: {err}") from err
            try:
                config = await self.cloud.get_node_config(self.node_id)
            except CloudAuthError as cerr:
                raise ConfigEntryAuthFailed(f"local failed ({err}); cloud login rejected ({cerr})") from cerr
            except ProtocommError as cerr:
                raise UpdateFailed(f"local failed ({err}); cloud failed ({cerr})") from cerr
        self.meta = NodeMeta.from_config(config)
        self.node_id = self.meta.node_id or self.node_id
        try:
            self.device_name = self.meta.device(self.device_name or None).name
        except KeyError as err:
            raise UpdateFailed(str(err)) from err

    async def async_shutdown(self) -> None:
        self._cancel_confirms()
        await super().async_shutdown()
        if self.local:
            await self.local.close()
        if self.cloud:
            await self.cloud.close()

    # -------------------------------------------------------------- polling
    async def _async_update_data(self) -> dict[str, Any]:
        try:
            params = await self._local().get_params()
            self.source = "local"
            self.last_local_error = None
        except AuthenticationError as err:
            raise ConfigEntryAuthFailed(str(err)) from err
        except ProtocommError as err:
            self.last_local_error = str(err)
            if self.cloud is None or not self.node_id:
                raise UpdateFailed(f"local control failed: {err}") from err
            _LOGGER.debug("local poll failed (%s); using cloud", err)
            try:
                params = await self.cloud.get_params(self.node_id)
            except CloudAuthError as cerr:
                raise ConfigEntryAuthFailed(f"cloud login rejected ({cerr})") from cerr
            except ProtocommError as cerr:
                raise UpdateFailed(f"local failed ({err}); cloud failed ({cerr})") from cerr
            self.source = "cloud"
        return await self._merge_pending(params)

    # -------------------------------------------------------------- helpers
    def _local(self) -> LocalCtrlClient:
        if self.local is None:
            raise ProtocommError("local control not configured (cloud only)")
        return self.local

    @property
    def handshakes(self) -> int:
        return self.local.handshakes if self.local else 0

    @property
    def device(self) -> DeviceMeta:
        assert self.meta is not None
        return self.meta.device(self.device_name)

    def value(self, param: str) -> Any:
        return ((self.data or {}).get(self.device_name) or {}).get(param)

    async def _write(self, changes: dict[str, Any]) -> None:
        """Send params to the device: local control if configured, else the cloud."""
        payload = {self.device_name: changes}
        try:
            await self._local().set_params(payload)
        except AuthenticationError as err:
            self.config_entry.async_start_reauth(self.hass)
            raise HomeAssistantError(f"local control rejected: {err}") from err
        except ProtocommError as err:
            if self.cloud is None or not self.node_id:
                raise HomeAssistantError(f"could not set {changes}: {err}") from err
            try:
                await self.cloud.set_params(self.node_id, payload)
            except ProtocommError as cerr:
                raise HomeAssistantError(f"could not set {changes}: local {err}; cloud {cerr}") from cerr

    async def async_set_values(self, changes: dict[str, Any]) -> None:
        """Write params, show them at once, then confirm with a few quick polls.

        The cloud answers reads with the old value for a moment after a write,
        so an immediate re-read would flip the entity back. Written values are
        held until the device reports them (see _merge_pending).
        """
        await self._write(changes)
        now = time.monotonic()
        for name, value in changes.items():
            self._pending[name] = [value, now, False]
        data = dict(self.data or {})
        data[self.device_name] = {**(data.get(self.device_name) or {}), **changes}
        self.async_set_updated_data(data)
        self._schedule_confirms()

    # ------------------------------------------------------ write confirmation
    async def _merge_pending(self, params: dict[str, Any]) -> dict[str, Any]:
        if not self._pending:
            return params
        dev = dict(params.get(self.device_name) or {})
        now = time.monotonic()
        resend: dict[str, Any] = {}
        for name, item in list(self._pending.items()):
            want, written, resent = item
            got = dev.get(name)
            if _same(got, want):
                del self._pending[name]
            elif now - written >= PENDING_HOLD:
                _LOGGER.warning(
                    "%s still reports %s=%r %.0fs after writing %r; showing the device value",
                    self.device_name, name, got, now - written, want,
                )
                del self._pending[name]
            else:
                dev[name] = want
                if not resent and now - written >= RESEND_AFTER:
                    item[2] = True
                    resend[name] = want
        if resend:
            _LOGGER.debug("re-sending %s (not applied yet)", resend)
            try:
                await self._write(resend)
            except HomeAssistantError as err:
                _LOGGER.warning("re-sending %s failed: %s", resend, err)
        return {**params, self.device_name: dev}

    @callback
    def _cancel_confirms(self) -> None:
        for unsub in self._confirm_unsubs:
            unsub()
        self._confirm_unsubs.clear()

    @callback
    def _schedule_confirms(self) -> None:
        self._cancel_confirms()
        job = HassJob(self._async_confirm, "vendict_pulsa confirm", cancel_on_shutdown=True)
        self._confirm_unsubs = [async_call_later(self.hass, delay, job) for delay in CONFIRM_DELAYS]

    async def _async_confirm(self, _now: Any) -> None:
        await self.async_refresh()


def _same(got: Any, want: Any) -> bool:
    if got is None:
        return False
    if isinstance(want, bool) or isinstance(got, bool):
        return bool(got) == bool(want)
    if isinstance(want, (int, float)) and isinstance(got, (int, float)):
        return float(got) == float(want)
    return str(got) == str(want)
