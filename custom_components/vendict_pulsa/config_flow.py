"""Config flow: local (host or mDNS, PoP + security type) or RainMaker cloud login."""

from __future__ import annotations

import logging
from collections.abc import Mapping
from typing import Any

import voluptuous as vol

from homeassistant.config_entries import ConfigFlow, ConfigFlowResult, OptionsFlow
from homeassistant.const import CONF_HOST, CONF_PORT
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers import selector
from homeassistant.helpers.service_info.zeroconf import ZeroconfServiceInfo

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
    DEFAULT_CLOUD_SCAN_INTERVAL,
    DEFAULT_NAME,
    DEFAULT_PORT,
    DEFAULT_SCAN_INTERVAL,
    DOMAIN,
    MAX_SCAN_INTERVAL,
    MIN_SCAN_INTERVAL,
    SECURITY_AUTO,
)
from .coordinator import make_local_client
from homeassistant.helpers.aiohttp_client import async_create_clientsession

from .protocomm import DEFAULT_BASE_URL, AuthenticationError, CloudAuthError, NodeMeta, ProtocommError, RainMakerCloud

_LOGGER = logging.getLogger(__name__)

SECURITY_SELECTOR = selector.SelectSelector(
    selector.SelectSelectorConfig(
        options=[SECURITY_AUTO, "0", "1", "2"],
        translation_key="security_type",
        mode=selector.SelectSelectorMode.DROPDOWN,
    )
)
PASSWORD = selector.TextSelector(selector.TextSelectorConfig(type=selector.TextSelectorType.PASSWORD))


class CannotConnect(Exception):
    pass


class InvalidAuth(Exception):
    pass


class NoDevice(Exception):
    pass


class NoNode(Exception):
    pass


async def validate(hass: HomeAssistant, data: dict[str, Any]) -> tuple[NodeMeta, str]:
    """Connect, read the node config and resolve the RainMaker device name."""
    client = make_local_client(hass, data)
    try:
        meta = NodeMeta.from_config(await client.get_node_config())
        await client.get_params()
    except AuthenticationError as err:
        raise InvalidAuth(str(err)) from err
    except ProtocommError as err:
        raise CannotConnect(str(err)) from err
    finally:
        await client.close()
    try:
        device = meta.device(data.get(CONF_DEVICE_NAME) or None)
    except KeyError as err:
        raise NoDevice(str(err)) from err
    return meta, device.name


async def validate_cloud(hass: HomeAssistant, data: dict[str, Any]) -> tuple[NodeMeta, str]:
    """Log in to RainMaker, pick the node and resolve the device name."""
    cloud = RainMakerCloud(
        username=data[CONF_CLOUD_USERNAME],
        password=data[CONF_CLOUD_PASSWORD],
        base_url=data.get(CONF_CLOUD_BASE_URL) or DEFAULT_BASE_URL,
        session=async_create_clientsession(hass),
    )
    try:
        nodes = await cloud.list_nodes()
        wanted = data.get(CONF_NODE_ID) or None
        if wanted:
            nodes = [n for n in nodes if n.get("id") == wanted]
        if len(nodes) != 1:
            raise NoNode(f"{len(nodes)} matching nodes")
        config = nodes[0].get("config") or await cloud.get_node_config(nodes[0]["id"])
    except CloudAuthError as err:
        raise InvalidAuth(str(err)) from err
    except ProtocommError as err:
        raise CannotConnect(str(err)) from err
    meta = NodeMeta.from_config(config)
    meta.node_id = meta.node_id or nodes[0].get("id")
    try:
        device = meta.device(data.get(CONF_DEVICE_NAME) or None)
    except KeyError as err:
        raise NoDevice(str(err)) from err
    return meta, device.name


def _cloud_schema(defaults: Mapping[str, Any]) -> vol.Schema:
    return vol.Schema(
        {
            vol.Required(CONF_CLOUD_USERNAME, default=defaults.get(CONF_CLOUD_USERNAME, vol.UNDEFINED)): str,
            vol.Required(CONF_CLOUD_PASSWORD, description={"suggested_value": defaults.get(CONF_CLOUD_PASSWORD)}): PASSWORD,
            vol.Optional(CONF_NODE_ID, description={"suggested_value": defaults.get(CONF_NODE_ID)}): str,
            vol.Optional(CONF_DEVICE_NAME, description={"suggested_value": defaults.get(CONF_DEVICE_NAME)}): str,
            vol.Optional(CONF_CLOUD_BASE_URL, default=defaults.get(CONF_CLOUD_BASE_URL, DEFAULT_BASE_URL)): str,
        }
    )


def _schema(defaults: Mapping[str, Any], *, with_host: bool = True) -> vol.Schema:
    fields: dict[Any, Any] = {}
    if with_host:
        fields[vol.Required(CONF_HOST, default=defaults.get(CONF_HOST, vol.UNDEFINED))] = str
        fields[vol.Required(CONF_PORT, default=defaults.get(CONF_PORT, DEFAULT_PORT))] = vol.Coerce(int)
    fields[vol.Required(CONF_SECURITY_TYPE, default=str(defaults.get(CONF_SECURITY_TYPE, SECURITY_AUTO)))] = SECURITY_SELECTOR
    fields[vol.Optional(CONF_POP, description={"suggested_value": defaults.get(CONF_POP)})] = PASSWORD
    fields[vol.Optional(CONF_DEVICE_NAME, description={"suggested_value": defaults.get(CONF_DEVICE_NAME)})] = str
    return vol.Schema(fields)


class PulsaConfigFlow(ConfigFlow, domain=DOMAIN):
    VERSION = 1

    def __init__(self) -> None:
        self._discovered: dict[str, Any] = {}

    @staticmethod
    @callback
    def async_get_options_flow(config_entry) -> PulsaOptionsFlow:
        return PulsaOptionsFlow()

    async def _try(self, data: dict[str, Any], errors: dict[str, str], *, cloud: bool = False) -> tuple[NodeMeta, str] | None:
        try:
            return await (validate_cloud if cloud else validate)(self.hass, data)
        except InvalidAuth:
            errors["base"] = "invalid_auth"
        except CannotConnect as err:
            _LOGGER.debug("cannot connect: %s", err)
            errors["base"] = "cannot_connect"
        except NoDevice:
            errors[CONF_DEVICE_NAME] = "no_device"
        except NoNode:
            errors[CONF_NODE_ID] = "no_node"
        except Exception:  # noqa: BLE001
            _LOGGER.exception("unexpected error validating Pulsa")
            errors["base"] = "unknown"
        return None

    async def _create(self, data: dict[str, Any], meta: NodeMeta, device: str) -> ConfigFlowResult:
        node_id = meta.node_id or data.get(CONF_NODE_ID) or f"{data[CONF_HOST]}:{data[CONF_PORT]}"
        await self.async_set_unique_id(node_id, raise_on_progress=False)
        self._abort_if_unique_id_configured(updates={CONF_HOST: data[CONF_HOST], CONF_PORT: data[CONF_PORT]})
        entry_data = {**data, CONF_NODE_ID: node_id, CONF_DEVICE_NAME: device}
        title = (meta.info or {}).get("name") or DEFAULT_NAME
        return self.async_create_entry(title=title, data=entry_data)

    # ------------------------------------------------------------------ user
    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        return self.async_show_menu(step_id="user", menu_options=["cloud", "local"])

    async def async_step_local(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            if (res := await self._try(user_input, errors)) is not None:
                return await self._create(user_input, *res)
        return self.async_show_form(step_id="local", data_schema=_schema(user_input or {}), errors=errors)

    async def async_step_cloud(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            if (res := await self._try(user_input, errors, cloud=True)) is not None:
                meta, device = res
                await self.async_set_unique_id(meta.node_id, raise_on_progress=False)
                self._abort_if_unique_id_configured()
                data = {CONF_NODE_ID: meta.node_id, CONF_DEVICE_NAME: device}
                options = {
                    CONF_SCAN_INTERVAL: DEFAULT_CLOUD_SCAN_INTERVAL,
                    CONF_CLOUD_ENABLED: True,
                    CONF_CLOUD_USERNAME: user_input[CONF_CLOUD_USERNAME],
                    CONF_CLOUD_PASSWORD: user_input[CONF_CLOUD_PASSWORD],
                    CONF_CLOUD_BASE_URL: user_input.get(CONF_CLOUD_BASE_URL) or DEFAULT_BASE_URL,
                }
                title = (meta.info or {}).get("name") or DEFAULT_NAME
                return self.async_create_entry(title=title, data=data, options=options)
        return self.async_show_form(step_id="cloud", data_schema=_cloud_schema(user_input or {}), errors=errors)

    # -------------------------------------------------------------- zeroconf
    async def async_step_zeroconf(self, discovery_info: ZeroconfServiceInfo) -> ConfigFlowResult:
        props = discovery_info.properties or {}
        node_id = props.get("node_id")
        if not node_id:
            # Plain esp_local_ctrl device without RainMaker; not ours.
            return self.async_abort(reason="not_rainmaker")
        await self.async_set_unique_id(node_id)
        self._abort_if_unique_id_configured(
            updates={CONF_HOST: discovery_info.host, CONF_PORT: discovery_info.port or DEFAULT_PORT}
        )
        name = discovery_info.name.split(".", 1)[0]
        self._discovered = {
            CONF_HOST: discovery_info.host,
            CONF_PORT: discovery_info.port or DEFAULT_PORT,
            CONF_NODE_ID: node_id,
            "name": name,
        }
        sec = props.get("sec_version")
        if sec in ("0", "1", "2"):
            self._discovered[CONF_SECURITY_TYPE] = sec
        self.context["title_placeholders"] = {"name": name}
        return await self.async_step_zeroconf_confirm()

    async def async_step_zeroconf_confirm(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            data = {
                CONF_HOST: self._discovered[CONF_HOST],
                CONF_PORT: self._discovered[CONF_PORT],
                CONF_NODE_ID: self._discovered[CONF_NODE_ID],
                **user_input,
            }
            if (res := await self._try(data, errors)) is not None:
                return await self._create(data, *res)
        return self.async_show_form(
            step_id="zeroconf_confirm",
            data_schema=_schema(user_input or self._discovered, with_host=False),
            description_placeholders={
                "name": self._discovered.get("name", ""),
                "host": f"{self._discovered.get(CONF_HOST)}:{self._discovered.get(CONF_PORT)}",
            },
            errors=errors,
        )

    # ---------------------------------------------------------------- reauth
    async def async_step_reauth(self, entry_data: Mapping[str, Any]) -> ConfigFlowResult:
        return await self.async_step_reauth_confirm()

    async def async_step_reauth_confirm(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        entry = self._get_reauth_entry()
        if not entry.data.get(CONF_HOST):
            return await self.async_step_reauth_cloud()
        errors: dict[str, str] = {}
        if user_input is not None:
            data = {**entry.data, **user_input}
            if await self._try(data, errors) is not None:
                return self.async_update_reload_and_abort(entry, data_updates=user_input)
        return self.async_show_form(
            step_id="reauth_confirm",
            data_schema=vol.Schema(
                {
                    vol.Required(CONF_SECURITY_TYPE, default=str(entry.data.get(CONF_SECURITY_TYPE, SECURITY_AUTO))): SECURITY_SELECTOR,
                    vol.Optional(CONF_POP): PASSWORD,
                }
            ),
            errors=errors,
        )

    async def async_step_reauth_cloud(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        entry = self._get_reauth_entry()
        errors: dict[str, str] = {}
        if user_input is not None:
            data = {**entry.data, **entry.options, **user_input}
            if await self._try(data, errors, cloud=True) is not None:
                self.hass.config_entries.async_update_entry(entry, options={**entry.options, **user_input})
                await self.hass.config_entries.async_reload(entry.entry_id)
                return self.async_abort(reason="reauth_successful")
        return self.async_show_form(
            step_id="reauth_cloud",
            data_schema=vol.Schema(
                {
                    vol.Required(CONF_CLOUD_USERNAME, default=entry.options.get(CONF_CLOUD_USERNAME, vol.UNDEFINED)): str,
                    vol.Required(CONF_CLOUD_PASSWORD): PASSWORD,
                }
            ),
            errors=errors,
        )

    # ----------------------------------------------------------- reconfigure
    async def async_step_reconfigure(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        entry = self._get_reconfigure_entry()
        errors: dict[str, str] = {}
        if user_input is not None:
            data = {**entry.data, **user_input}
            if (res := await self._try(data, errors)) is not None:
                meta, device = res
                if meta.node_id and entry.unique_id and meta.node_id != entry.unique_id:
                    return self.async_abort(reason="wrong_device")
                return self.async_update_reload_and_abort(
                    entry, data_updates={**user_input, CONF_DEVICE_NAME: device}
                )
        return self.async_show_form(
            step_id="reconfigure", data_schema=_schema(user_input or entry.data), errors=errors
        )


class PulsaOptionsFlow(OptionsFlow):
    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is not None:
            return self.async_create_entry(data=user_input)
        o = self.config_entry.options
        schema = vol.Schema(
            {
                vol.Required(CONF_SCAN_INTERVAL, default=o.get(CONF_SCAN_INTERVAL, DEFAULT_SCAN_INTERVAL)): vol.All(
                    vol.Coerce(int), vol.Range(min=MIN_SCAN_INTERVAL, max=MAX_SCAN_INTERVAL)
                ),
                vol.Required(CONF_CLOUD_ENABLED, default=o.get(CONF_CLOUD_ENABLED, False)): bool,
                vol.Optional(CONF_CLOUD_USERNAME, description={"suggested_value": o.get(CONF_CLOUD_USERNAME)}): str,
                vol.Optional(CONF_CLOUD_PASSWORD, description={"suggested_value": o.get(CONF_CLOUD_PASSWORD)}): PASSWORD,
                vol.Optional(CONF_CLOUD_TOKEN, description={"suggested_value": o.get(CONF_CLOUD_TOKEN)}): PASSWORD,
                vol.Optional(CONF_CLOUD_BASE_URL, default=o.get(CONF_CLOUD_BASE_URL, DEFAULT_BASE_URL)): str,
                vol.Optional(CONF_CLOUD_AUTH_PREFIX, description={"suggested_value": o.get(CONF_CLOUD_AUTH_PREFIX, "")}): str,
            }
        )
        return self.async_show_form(step_id="init", data_schema=schema)
