"""SRP6a client used by protocomm security scheme 2.

Ported from ESP-IDF ``tools/esp_prov/security/srp6a.py`` (v5.5.6). protocomm sec2
fixes the parameters to SHA-512 and the RFC 5054 3072-bit group, so only those
are kept here.
"""

from __future__ import annotations

import hashlib
import os
import secrets

# RFC 5054 3072-bit group, g = 5 (identical to esp_prov NG_3072).
N_3072 = int(
    "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E"
    "3404DDEF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF"
    "5CB6F406B7EDEE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D3"
    "9A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08"
    "CA18217C32905E462E36CE3BE39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF69558171839"
    "95497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33A85521ABDF1CBA64ECFB850458DB"
    "EF0A8AEA71575D060C7DB3970F85A6E1E4C7ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA"
    "06D98A0864D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E208E24FA074E5AB31"
    "43DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF",
    16,
)
G_3072 = 5
_HASH = hashlib.sha512


def long_to_bytes(n: int) -> bytes:
    """Big-endian bytes without leading zeros (esp_prov ``utils.long_to_bytes``)."""
    if n == 0:
        return b"\x00"
    return n.to_bytes((n.bit_length() + 7) // 8, "big")


def bytes_to_long(b: bytes) -> int:
    return int.from_bytes(b, "big")


def _h(*args: int | bytes | None, width: int | None = None) -> int:
    """esp_prov ``H``: hash of the concatenation, each item optionally left-padded."""
    h = _HASH()
    for item in args:
        if item is None:
            continue
        data = long_to_bytes(item) if isinstance(item, int) else item
        if width is not None:
            h.update(bytes(width - len(data)))
        h.update(data)
    return int(h.hexdigest(), 16)


def _h_n_xor_g(n: int, g: int) -> bytes:
    bin_n = long_to_bytes(n)
    bin_g = long_to_bytes(g)
    hn = _HASH(bin_n).digest()
    hg = _HASH(bytes(len(bin_n) - len(bin_g)) + bin_g).digest()
    return bytes(a ^ b for a, b in zip(hn, hg))


def calculate_x(salt: int | bytes, username: str, password: str) -> int:
    return _h(salt, _h(username.encode() + b":" + password.encode()))


def calculate_m(username: str, salt: int, a_pub: int, b_pub: int, key: bytes) -> bytes:
    h = _HASH()
    h.update(_h_n_xor_g(N_3072, G_3072))
    h.update(_HASH(username.encode()).digest())
    h.update(long_to_bytes(salt))
    h.update(long_to_bytes(a_pub))
    h.update(long_to_bytes(b_pub))
    h.update(key)
    return h.digest()


def calculate_h_amk(a_pub: int, m: bytes, key: bytes) -> bytes:
    h = _HASH()
    h.update(long_to_bytes(a_pub))
    h.update(m)
    h.update(key)
    return h.digest()


def k_multiplier() -> int:
    return _h(N_3072, G_3072, width=len(long_to_bytes(N_3072)))


def generate_salt_and_verifier(username: str, password: str, salt_len: int = 16) -> tuple[bytes, bytes]:
    """Device-side helper (used by the fake device in tests)."""
    salt = long_to_bytes(bytes_to_long(os.urandom(salt_len)))
    verifier = long_to_bytes(pow(G_3072, calculate_x(salt, username, password), N_3072))
    return salt, verifier


class Srp6aClient:
    """Client side of SRP6a exactly as esp_prov implements it."""

    def __init__(self, username: str, password: str) -> None:
        self.username = username
        self.password = password
        self.k = k_multiplier()
        n_len = (N_3072.bit_length() + 7) // 8
        for _ in range(10000):
            # esp_prov: 32 random bytes with the top bit forced on.
            self.a = secrets.randbits(256) | (1 << 255)
            self.A = pow(G_3072, self.a, N_3072)
            if (self.A.bit_length() + 7) // 8 == n_len:
                break
        else:  # pragma: no cover - astronomically unlikely
            raise RuntimeError("SRP6a: failed to generate A with full byte length")
        self.key: bytes | None = None
        self._h_amk: bytes | None = None
        self.authenticated = False

    @property
    def public_key(self) -> bytes:
        return long_to_bytes(self.A)

    def process_challenge(self, salt_bytes: bytes, b_bytes: bytes) -> bytes:
        """Return the client proof M for the device's salt and public key B."""
        salt = bytes_to_long(salt_bytes)
        b_pub = bytes_to_long(b_bytes)
        if b_pub % N_3072 == 0:
            raise ValueError("SRP6a: invalid device public key")
        u = _h(self.A, b_pub, width=len(long_to_bytes(N_3072)))
        if u == 0:
            raise ValueError("SRP6a: invalid scrambling parameter")
        x = calculate_x(salt, self.username, self.password)
        v = pow(G_3072, x, N_3072)
        s = pow(b_pub - self.k * v, self.a + u * x, N_3072)
        self.key = _HASH(long_to_bytes(s)).digest()
        m = calculate_m(self.username, salt, self.A, b_pub, self.key)
        self._h_amk = calculate_h_amk(self.A, m, self.key)
        return m

    def verify_session(self, device_proof: bytes) -> bool:
        self.authenticated = self._h_amk is not None and secrets.compare_digest(self._h_amk, device_proof)
        return self.authenticated
