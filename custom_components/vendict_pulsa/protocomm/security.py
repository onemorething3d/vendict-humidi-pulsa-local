"""protocomm security schemes 0, 1 and 2 (client side).

Reference: ESP-IDF v5.5.6 ``tools/esp_prov/security/security{0,1,2}.py`` and the
device side ``components/protocomm/src/security/security{0,1,2}.c``.

Each scheme is a small state machine: call :meth:`Security.next_request` with
``None`` to get the first ``esp_local_ctrl/session`` payload, then with every
device response until it returns ``None`` (handshake complete).
"""

from __future__ import annotations

import hashlib
import struct
from abc import ABC, abstractmethod

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from .errors import AuthenticationError, DeviceStatusError, HandshakeError
from .pb import constants_pb2, sec0_pb2, sec1_pb2, sec2_pb2, session_pb2
from .srp6a import Srp6aClient

SEC2_DEFAULT_USERNAME = "wifiprov"  # esp_rmaker_local_ctrl.c: sec2_username
_SUCCESS = constants_pb2.Success


class Security(ABC):
    """Common interface of the three schemes."""

    sec_ver: int

    @abstractmethod
    def next_request(self, response: bytes | None) -> bytes | None:
        """Feed the previous response, get the next request (None = done)."""

    @abstractmethod
    def encrypt(self, data: bytes) -> bytes: ...

    @abstractmethod
    def decrypt(self, data: bytes) -> bytes: ...

    @staticmethod
    def _parse(response: bytes, expected_ver: int) -> session_pb2.SessionData:
        msg = session_pb2.SessionData()
        try:
            msg.ParseFromString(response)
        except Exception as err:  # noqa: BLE001 - protobuf raises DecodeError
            raise HandshakeError(f"invalid session response: {err}") from err
        if msg.sec_ver != expected_ver:
            raise HandshakeError(
                f"device answered with security scheme {msg.sec_ver}, expected {expected_ver}"
            )
        return msg


class Security0(Security):
    """No encryption. One round trip to open the session."""

    sec_ver = 0

    def __init__(self) -> None:
        self._step = 0

    def next_request(self, response: bytes | None) -> bytes | None:
        if self._step == 0:
            self._step = 1
            req = session_pb2.SessionData()
            req.sec_ver = session_pb2.SecScheme0
            req.sec0.msg = sec0_pb2.S0_Session_Command
            req.sec0.sc.SetInParent()
            return req.SerializeToString()
        if self._step == 1:
            self._step = 2
            msg = self._parse(response or b"", 0)
            if msg.sec0.sr.status != _SUCCESS:
                raise DeviceStatusError("sec0 session", msg.sec0.sr.status)
            return None
        raise HandshakeError("sec0: unexpected state")

    def encrypt(self, data: bytes) -> bytes:
        return data

    def decrypt(self, data: bytes) -> bytes:
        return data


class Security1(Security):
    """Curve25519 key exchange + PoP + AES-256-CTR.

    The device keeps ONE CTR stream per session and uses it for both
    directions (``nc_off`` in security1.c), so every encrypt/decrypt must happen
    in exactly the order the device does them. A lost response desynchronises
    the stream; the caller must then run a new handshake.
    """

    sec_ver = 1

    def __init__(self, pop: str | bytes | None) -> None:
        self._pop = pop.encode() if isinstance(pop, str) else (pop or b"")
        self._step = 0
        self._priv = X25519PrivateKey.generate()
        self.client_pubkey = self._priv.public_key().public_bytes(
            serialization.Encoding.Raw, serialization.PublicFormat.Raw
        )
        self._device_pubkey = b""
        self._stream = None

    def next_request(self, response: bytes | None) -> bytes | None:
        if self._step == 0:
            self._step = 1
            req = session_pb2.SessionData()
            req.sec_ver = session_pb2.SecScheme1
            req.sec1.msg = sec1_pb2.Session_Command0
            req.sec1.sc0.client_pubkey = self.client_pubkey
            return req.SerializeToString()
        if self._step == 1:
            self._step = 2
            msg = self._parse(response or b"", 1)
            if msg.sec1.sr0.status != _SUCCESS:
                raise DeviceStatusError("sec1 response0", msg.sec1.sr0.status)
            self._device_pubkey = msg.sec1.sr0.device_pubkey
            device_random = msg.sec1.sr0.device_random
            if len(self._device_pubkey) != 32 or len(device_random) != 16:
                raise HandshakeError("sec1: malformed response0")
            shared = self._priv.exchange(X25519PublicKey.from_public_bytes(self._device_pubkey))
            if self._pop:
                digest = hashlib.sha256(self._pop).digest()
                shared = bytes(a ^ b for a, b in zip(shared, digest))
            self._stream = Cipher(algorithms.AES(shared), modes.CTR(device_random)).encryptor()
            req = session_pb2.SessionData()
            req.sec_ver = session_pb2.SecScheme1
            req.sec1.msg = sec1_pb2.Session_Command1
            req.sec1.sc1.client_verify_data = self._stream.update(self._device_pubkey)
            return req.SerializeToString()
        if self._step == 2:
            self._step = 3
            msg = self._parse(response or b"", 1)
            status = msg.sec1.sr1.status
            if status != _SUCCESS:
                # security1.c answers CryptoError when the client proof (=PoP) is wrong
                if status == constants_pb2.CryptoError:
                    raise AuthenticationError("sec1: device rejected the proof (wrong PoP?)")
                raise DeviceStatusError("sec1 response1", status)
            check = self._stream.update(msg.sec1.sr1.device_verify_data)
            if check != self.client_pubkey:
                raise AuthenticationError("sec1: device proof mismatch (wrong PoP?)")
            return None
        raise HandshakeError("sec1: unexpected state")

    def _require(self):
        if self._step != 3 or self._stream is None:
            raise HandshakeError("sec1: session not established")
        return self._stream

    def encrypt(self, data: bytes) -> bytes:
        return self._require().update(data)

    def decrypt(self, data: bytes) -> bytes:
        return self._require().update(data)


class Security2(Security):
    """SRP6a (username/PoP) + AES-256-GCM.

    ``sec_patch_ver`` comes from ``esp_local_ctrl/version``. With patch 1 the
    last 4 bytes of the nonce are a big-endian counter incremented after every
    encrypt AND every decrypt (shared counter, as in security2.c). With patch 0
    the device reuses the same nonce for every message.
    """

    sec_ver = 2

    def __init__(self, pop: str, username: str = SEC2_DEFAULT_USERNAME, sec_patch_ver: int = 0) -> None:
        if not pop:
            raise ValueError("security 2 needs the PoP (used as SRP password)")
        self.username = username
        self.sec_patch_ver = sec_patch_ver
        self._srp = Srp6aClient(username, pop)
        self._step = 0
        self._aes: AESGCM | None = None
        self._nonce = bytearray()

    def next_request(self, response: bytes | None) -> bytes | None:
        if self._step == 0:
            self._step = 1
            req = session_pb2.SessionData()
            req.sec_ver = session_pb2.SecScheme2
            req.sec2.msg = sec2_pb2.S2Session_Command0
            req.sec2.sc0.client_username = self.username.encode()
            req.sec2.sc0.client_pubkey = self._srp.public_key
            return req.SerializeToString()
        if self._step == 1:
            self._step = 2
            msg = self._parse(response or b"", 2)
            if msg.sec2.sr0.status != _SUCCESS:
                raise DeviceStatusError("sec2 response0", msg.sec2.sr0.status)
            try:
                proof = self._srp.process_challenge(msg.sec2.sr0.device_salt, msg.sec2.sr0.device_pubkey)
            except ValueError as err:
                raise HandshakeError(str(err)) from err
            req = session_pb2.SessionData()
            req.sec_ver = session_pb2.SecScheme2
            req.sec2.msg = sec2_pb2.S2Session_Command1
            req.sec2.sc1.client_proof = proof
            return req.SerializeToString()
        if self._step == 2:
            self._step = 3
            msg = self._parse(response or b"", 2)
            status = msg.sec2.sr1.status
            if status != _SUCCESS:
                if status == constants_pb2.CryptoError:
                    raise AuthenticationError("sec2: device rejected the proof (wrong PoP/username?)")
                raise DeviceStatusError("sec2 response1", status)
            if not self._srp.verify_session(msg.sec2.sr1.device_proof):
                raise AuthenticationError("sec2: device proof mismatch")
            nonce = msg.sec2.sr1.device_nonce
            if len(nonce) != 12:
                raise HandshakeError("sec2: malformed device nonce")
            self._nonce = bytearray(nonce)
            assert self._srp.key is not None
            self._aes = AESGCM(self._srp.key[:32])
            return None
        raise HandshakeError("sec2: unexpected state")

    def _increment_nonce(self) -> None:
        if self.sec_patch_ver >= 1:
            counter = struct.unpack(">I", self._nonce[8:])[0] + 1
            if counter > 0xFFFFFFFF:
                raise HandshakeError("sec2: nonce counter overflow")
            self._nonce[8:] = struct.pack(">I", counter)

    def _require(self) -> AESGCM:
        if self._step != 3 or self._aes is None:
            raise HandshakeError("sec2: session not established")
        return self._aes

    def encrypt(self, data: bytes) -> bytes:
        out = self._require().encrypt(bytes(self._nonce), data, None)
        self._increment_nonce()
        return out

    def decrypt(self, data: bytes) -> bytes:
        aes = self._require()
        nonce = bytes(self._nonce)
        self._increment_nonce()  # the device increments even when we fail; stay in step
        return aes.decrypt(nonce, data, None)


def make_security(
    sec_ver: int, pop: str | None, *, username: str = SEC2_DEFAULT_USERNAME, sec_patch_ver: int = 0
) -> Security:
    if sec_ver == 0:
        return Security0()
    if sec_ver == 1:
        return Security1(pop)
    if sec_ver == 2:
        return Security2(pop or "", username=username, sec_patch_ver=sec_patch_ver)
    raise ValueError(f"unknown security scheme {sec_ver}")
