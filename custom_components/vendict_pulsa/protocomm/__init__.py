"""Pure-Python ESP protocomm / esp_local_ctrl / RainMaker client.

No Home Assistant imports here: tools/pulsa_cli.py uses this package directly.
"""

from .cloud import DEFAULT_BASE_URL, CloudAuthError, CloudError, RainMakerCloud
from .errors import (
    AuthenticationError,
    DeviceStatusError,
    HandshakeError,
    ProtocommError,
    SessionLostError,
    TransportError,
)
from .local_ctrl import PROP_CONFIG, PROP_PARAMS, LocalCtrlClient, Property, VersionInfo
from .model import DeviceMeta, NodeMeta, ParamMeta
from .security import SEC2_DEFAULT_USERNAME, Security0, Security1, Security2, make_security
from .transport import DEFAULT_PORT, DEFAULT_TIMEOUT

MDNS_SERVICE_TYPE = "_esp_local_ctrl._tcp.local."

__all__ = [
    "AuthenticationError",
    "CloudAuthError",
    "CloudError",
    "DEFAULT_BASE_URL",
    "DEFAULT_PORT",
    "DEFAULT_TIMEOUT",
    "DeviceMeta",
    "DeviceStatusError",
    "HandshakeError",
    "LocalCtrlClient",
    "MDNS_SERVICE_TYPE",
    "NodeMeta",
    "PROP_CONFIG",
    "PROP_PARAMS",
    "ParamMeta",
    "Property",
    "ProtocommError",
    "RainMakerCloud",
    "SEC2_DEFAULT_USERNAME",
    "Security0",
    "Security1",
    "Security2",
    "SessionLostError",
    "TransportError",
    "VersionInfo",
    "make_security",
]
