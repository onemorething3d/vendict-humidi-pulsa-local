"""Errors raised by the protocomm / esp_local_ctrl client."""

from __future__ import annotations


class ProtocommError(Exception):
    """Base error."""


class TransportError(ProtocommError):
    """The device could not be reached or answered with an HTTP error."""


class SessionLostError(ProtocommError):
    """The device dropped our protocomm session (e.g. the phone app connected).

    protocomm_httpd keeps only one session. When another client connects, the
    device answers our next request with a fresh ``Set-Cookie`` and an
    unauthenticated session, so we must run the handshake again.
    """


class HandshakeError(ProtocommError):
    """Security handshake failed for a reason other than authentication."""


class AuthenticationError(HandshakeError):
    """The device rejected our proof (wrong PoP / security type)."""


class DeviceStatusError(ProtocommError):
    """The device answered with a non-success protocomm Status."""

    def __init__(self, what: str, status: int) -> None:
        super().__init__(f"{what}: device status {status}")
        self.status = status
