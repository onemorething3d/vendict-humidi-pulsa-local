"""Fake Pulsa BLE prov-local-ctrl device for testing web/core.js.

stdin/stdout JSON lines: {"ep": name, "hex": request} -> {"hex": response}
Device side is written independently from core.js: protobuf via the generated
session/sec1 modules, AES-CTR via `cryptography`, rmaker_prov_local_ctrl by hand.
"""
import hashlib, json, os, sys
sys.path.append(os.path.join(os.path.dirname(__file__), "..", "..", "custom_components", "vendict_pulsa"))
from protocomm.pb import session_pb2, sec1_pb2, constants_pb2  # noqa: E402
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

POP = os.environ.get("FAKE_POP", "abcd1234").encode()
PARAMS = {"Humidifier": {"Name": "Humidifier", "Power": False, "Mist Level Left": 40, "Light Mode": "Solid",
                         "Status": "x" * 450, "Battery": 77}}
stream = None
frag = 200

def vint(n):
    out = bytearray()
    while True:
        b = n & 0x7F; n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n: return bytes(out)

def fld(no, v):
    if isinstance(v, bytes): return vint(no << 3 | 2) + vint(len(v)) + v
    return b"" if not v else vint(no << 3) + vint(v)

def parse(b):
    out, i = {}, 0
    def rv():
        nonlocal i
        r = s = 0
        while True:
            x = b[i]; i += 1; r |= (x & 0x7F) << s; s += 7
            if not x & 0x80: return r
    while i < len(b):
        k = rv(); no, wt = k >> 3, k & 7
        if wt == 0: out[no] = rv()
        else:
            n = rv(); out[no] = b[i:i + n]; i += n
    return out

def session(req):
    global stream, priv, devpub, cli
    m = session_pb2.SessionData(); m.ParseFromString(req)
    r = session_pb2.SessionData(); r.sec_ver = 1
    if m.sec1.msg == sec1_pb2.Session_Command0:
        priv = X25519PrivateKey.generate()
        devpub = priv.public_key().public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw)
        rnd = os.urandom(16)
        cli = m.sec1.sc0.client_pubkey
        shared = priv.exchange(X25519PublicKey.from_public_bytes(cli))
        d = hashlib.sha256(POP).digest()
        shared = bytes(a ^ b for a, b in zip(shared, d))
        stream = Cipher(algorithms.AES(shared), modes.CTR(rnd)).encryptor()
        r.sec1.msg = sec1_pb2.Session_Response0
        r.sec1.sr0.status = constants_pb2.Success
        r.sec1.sr0.device_pubkey = devpub
        r.sec1.sr0.device_random = rnd
    else:
        got = stream.update(m.sec1.sc1.client_verify_data)
        r.sec1.msg = sec1_pb2.Session_Response1
        if got != devpub:
            stream = None
            if os.environ.get("FAKE_DROP_ON_BAD_POP"):  # real fw 2.0.4: error, no reply
                raise ValueError("Key mismatch. Close connection")
            r.sec1.sr1.status = constants_pb2.CryptoError
        else:
            r.sec1.sr1.device_verify_data = stream.update(cli)
    return r.SerializeToString()

def handle(ep, req):
    if ep == "prov-session": return session(req)
    plain = stream.update(req)
    if ep == "get_params":
        cmd = parse(parse(plain).get(10, b""))
        off = cmd.get(2, 0)
        data = json.dumps(PARAMS).encode()
        part = data[off:off + frag]
        buf = fld(1, off) + fld(2, part) + fld(3, len(data))
        out = fld(1, 1) + fld(11, fld(2, buf))
    elif ep == "set_params":
        if not plain.startswith(b"{"): return b""
        for dev, vals in json.loads(plain).items(): PARAMS[dev].update(vals)
        out = b'{"status":"success"}'
    else:
        return b""
    return stream.update(out)

for line in sys.stdin:
    q = json.loads(line)
    try:
        print(json.dumps({"hex": handle(q["ep"], bytes.fromhex(q["hex"])).hex()}), flush=True)
    except Exception as e:  # noqa: BLE001
        print(json.dumps({"err": repr(e)}), flush=True)
