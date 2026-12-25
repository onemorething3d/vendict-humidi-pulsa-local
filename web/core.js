// Vendict Pulsa (VDT-SH05) direct BLE control — protocol core.
//
// The humidifier keeps the ESP network-provisioning BLE service up when it has
// no Wi-Fi, with RainMaker's "prov local control" endpoints next to it:
//   prov-session (sec1: X25519 + PoP + AES-256-CTR), get_params, set_params, get_config
// Reference: esp-rainmaker components/esp_rainmaker/src/core/esp_rmaker_prov_local_ctrl.c
//            esp-idf protocomm security1.c, proto/session.proto, proto/sec1.proto
//
// Pure functions + a Session class that talks through an injected
// `xfer(endpointName, bytes) -> Promise<bytes>` so it can be tested without BLE.

export const SERVICE_UUID = "021a9004-0382-4aea-bff4-6b3f1c5adfb4";
// Seen on the device (2026-12-05, fw 2.0.4). Names are re-read from the 0x2901
// descriptors at connect; this table is only the fallback.
export const ENDPOINT_UUIDS = {
  "prov-ctrl": "021aff4f-0382-4aea-bff4-6b3f1c5adfb4",
  "prov-scan": "021aff50-0382-4aea-bff4-6b3f1c5adfb4",
  "prov-session": "021aff51-0382-4aea-bff4-6b3f1c5adfb4",
  "prov-config": "021aff52-0382-4aea-bff4-6b3f1c5adfb4",
  "proto-ver": "021aff53-0382-4aea-bff4-6b3f1c5adfb4",
  "ch_resp": "021aff54-0382-4aea-bff4-6b3f1c5adfb4",
  "get_params": "021aff55-0382-4aea-bff4-6b3f1c5adfb4",
  "set_params": "021aff56-0382-4aea-bff4-6b3f1c5adfb4",
  "get_config": "021aff57-0382-4aea-bff4-6b3f1c5adfb4",
};
export const DEVICE_NAME = "Humidifier";

const enc = new TextEncoder();
const dec = new TextDecoder();

// ---------------------------------------------------------------- protobuf --
function varint(n) {
  const out = [];
  let v = BigInt(n);
  if (v < 0n) v += 1n << 64n;
  do {
    let b = Number(v & 0x7fn);
    v >>= 7n;
    if (v) b |= 0x80;
    out.push(b);
  } while (v);
  return out;
}
function concat(...parts) {
  const len = parts.reduce((a, p) => a + p.length, 0);
  const out = new Uint8Array(len);
  let o = 0;
  for (const p of parts) {
    out.set(p, o);
    o += p.length;
  }
  return out;
}
/** Encode fields [[no, value], ...]; numbers -> varint, Uint8Array -> length-delimited. 0 is omitted (proto3). */
export function pbEncode(fields) {
  const parts = [];
  for (const [no, val] of fields) {
    if (val === undefined || val === null) continue;
    if (val instanceof Uint8Array) {
      parts.push(Uint8Array.from([...varint((no << 3) | 2), ...varint(val.length)]), val);
    } else {
      if (!val) continue;
      parts.push(Uint8Array.from([...varint(no << 3), ...varint(val)]));
    }
  }
  return concat(...parts);
}
/** Decode into {fieldNo: value} (last wins). varints -> Number, length-delimited -> Uint8Array. */
export function pbDecode(buf) {
  const out = {};
  let i = 0;
  const rv = () => {
    let r = 0n,
      s = 0n,
      b;
    do {
      if (i >= buf.length) throw new Error("protobuf: truncated varint");
      b = buf[i++];
      r |= BigInt(b & 0x7f) << s;
      s += 7n;
    } while (b & 0x80);
    return r;
  };
  while (i < buf.length) {
    const key = Number(rv());
    const no = key >> 3,
      wt = key & 7;
    if (wt === 0) out[no] = Number(rv());
    else if (wt === 2) {
      const n = Number(rv());
      if (i + n > buf.length) throw new Error("protobuf: truncated field");
      out[no] = buf.slice(i, i + n);
      i += n;
    } else if (wt === 1) i += 8;
    else if (wt === 5) i += 4;
    else throw new Error("protobuf: bad wire type " + wt);
  }
  return out;
}

// ------------------------------------------------------------------ X25519 --
// RFC 7748 Montgomery ladder with BigInt (one exchange per connection, speed is fine).
const P = (1n << 255n) - 19n;
const A24 = 121665n;
const mod = (a) => ((a % P) + P) % P;
function powmod(b, e) {
  let r = 1n;
  b = mod(b);
  while (e > 0n) {
    if (e & 1n) r = (r * b) % P;
    b = (b * b) % P;
    e >>= 1n;
  }
  return r;
}
const leToBig = (b) => b.reduceRight((acc, x) => (acc << 8n) | BigInt(x), 0n);
function bigToLe(n) {
  const out = new Uint8Array(32);
  for (let i = 0; i < 32; i++) {
    out[i] = Number(n & 255n);
    n >>= 8n;
  }
  return out;
}
export function x25519(scalar, u) {
  const k = Uint8Array.from(scalar);
  k[0] &= 248;
  k[31] &= 127;
  k[31] |= 64;
  const kk = leToBig(k);
  const x1 = leToBig(u) & ((1n << 255n) - 1n);
  let x2 = 1n,
    z2 = 0n,
    x3 = x1,
    z3 = 1n,
    swap = 0n;
  for (let t = 254; t >= 0; t--) {
    const kt = (kk >> BigInt(t)) & 1n;
    swap ^= kt;
    if (swap) {
      [x2, x3] = [x3, x2];
      [z2, z3] = [z3, z2];
    }
    swap = kt;
    const A = mod(x2 + z2),
      AA = (A * A) % P,
      B = mod(x2 - z2),
      BB = (B * B) % P,
      E = mod(AA - BB),
      C = mod(x3 + z3),
      D = mod(x3 - z3),
      DA = (D * A) % P,
      CB = (C * B) % P;
    x3 = mod((DA + CB) ** 2n);
    z3 = mod(x1 * mod((DA - CB) ** 2n));
    x2 = (AA * BB) % P;
    z2 = mod(E * (AA + A24 * E));
  }
  if (swap) {
    [x2, x3] = [x3, x2];
    [z2, z3] = [z3, z2];
  }
  return bigToLe(mod(x2 * powmod(z2, P - 2n)));
}
export const X25519_BASE = (() => {
  const b = new Uint8Array(32);
  b[0] = 9;
  return b;
})();

// ---------------------------------------------------- AES-256-CTR stream --
// security1.c keeps ONE CTR stream (nc_off) for the whole session and both
// directions, so every encrypt/decrypt must follow the device's order.
export class CtrStream {
  constructor(subtle, key, iv) {
    this.subtle = subtle;
    this.keyRaw = key;
    this.iv = leToBigBE(iv);
    this.off = 0;
    this.key = null;
  }
  async update(data) {
    if (!data.length) return new Uint8Array(0);
    if (!this.key) this.key = await this.subtle.importKey("raw", this.keyRaw, "AES-CTR", false, ["encrypt"]);
    const block = Math.floor(this.off / 16),
      skip = this.off % 16;
    const ctr = bigToBE16((this.iv + BigInt(block)) & ((1n << 128n) - 1n));
    const ks = new Uint8Array(
      await this.subtle.encrypt({ name: "AES-CTR", counter: ctr, length: 128 }, this.key, new Uint8Array(skip + data.length)),
    ).subarray(skip);
    this.off += data.length;
    return data.map((b, i) => b ^ ks[i]);
  }
}
function leToBigBE(b) {
  return b.reduce((acc, x) => (acc << 8n) | BigInt(x), 0n);
}
function bigToBE16(n) {
  const out = new Uint8Array(16);
  for (let i = 15; i >= 0; i--) {
    out[i] = Number(n & 255n);
    n >>= 8n;
  }
  return out;
}

// ----------------------------------------------------------------- session --
export class AuthError extends Error {}
const STATUS = ["Success", "InvalidSecScheme", "InvalidProto", "TooManySessions", "InvalidArgument", "InternalError", "CryptoError", "InvalidSession"];

/**
 * One sec1 session over an injected transport.
 * xfer(name, bytes) must write `bytes` to endpoint `name` and resolve with what
 * the device answers on that endpoint.
 */
export class PulsaSession {
  constructor({ xfer, pop, subtle, randomBytes, log = () => {} }) {
    this.xfer = xfer;
    this.pop = pop || "";
    this.subtle = subtle;
    this.randomBytes = randomBytes;
    this.log = log;
    this.stream = null;
  }

  async handshake() {
    const priv = this.randomBytes(32);
    const pub = x25519(priv, X25519_BASE);
    // SessionData{sec_ver=1, sec1{msg=Session_Command0, sc0{client_pubkey}}}
    const cmd0 = pbEncode([[2, 1], [11, pbEncode([[1, 0], [20, pbEncode([[1, pub]])]])]]);
    const r0 = pbDecode(await this.xfer("prov-session", cmd0));
    if ((r0[2] || 0) !== 1 || !r0[11]) throw new Error("기기가 sec1이 아닌 응답을 보냈어요 (sec_ver=" + (r0[2] || 0) + ")");
    const s0 = pbDecode(pbDecode(r0[11])[21] || new Uint8Array(0));
    if (s0[1]) throw new Error("세션 응답0 오류: " + (STATUS[s0[1]] || s0[1]));
    const devPub = s0[2],
      devRand = s0[3];
    if (!devPub || devPub.length !== 32 || !devRand || devRand.length !== 16) throw new Error("세션 응답0 형식이 이상해요");
    let shared = x25519(priv, devPub);
    if (this.pop) {
      const h = new Uint8Array(await this.subtle.digest("SHA-256", enc.encode(this.pop)));
      shared = shared.map((b, i) => b ^ h[i]);
    }
    const stream = new CtrStream(this.subtle, shared, devRand);
    const verify = await stream.update(devPub);
    const cmd1 = pbEncode([[2, 1], [11, pbEncode([[1, 2], [22, pbEncode([[2, verify]])]])]]);
    let raw1;
    try {
      raw1 = await this.xfer("prov-session", cmd1);
    } catch (e) {
      // ESP-IDF security1.c closes the session without a reply when the proof
      // (derived from the PoP) does not match, so a failure exactly here means a wrong PoP.
      throw new AuthError("기기가 PoP 확인 단계에서 거절했어요 (" + e.message + ")");
    }
    const r1 = pbDecode(raw1);
    const s1 = pbDecode(pbDecode(r1[11] || new Uint8Array(0))[23] || new Uint8Array(0));
    if (s1[1] === 6) throw new AuthError("기기가 PoP를 거부했어요");
    if (s1[1]) throw new Error("세션 응답1 오류: " + (STATUS[s1[1]] || s1[1]));
    const check = await stream.update(s1[3] || new Uint8Array(0));
    if (check.length !== 32 || check.some((b, i) => b !== pub[i])) throw new AuthError("기기 확인값이 맞지 않아요 (PoP가 다를 수 있어요)");
    this.stream = stream;
    this.log("세션 연결됨 (sec1)");
  }

  async call(name, plain) {
    if (!this.stream) throw new Error("세션이 없어요");
    const req = await this.stream.update(plain);
    const resp = await this.xfer(name, req);
    return this.stream.update(resp);
  }

  /** get_params / get_config with 200-byte fragments. Returns the parsed JSON. */
  async getData(kind = "params") {
    const ep = kind === "config" ? "get_config" : "get_params";
    const dataType = kind === "config" ? 1 : 0;
    let offset = 0,
      total = null;
    const chunks = [];
    for (let guard = 0; guard < 200; guard++) {
      // RMakerLocalCtrlPayload{msg=TypeCmdGetData(0), cmdGetData(10){DataType, Offset}}
      const req = pbEncode([[1, 0], [10, pbEncode([[1, dataType], [2, offset]])]]);
      const plain = await this.call(ep, req);
      if (plain[0] === 0x7b) return JSON.parse(dec.decode(plain)); // older firmware: raw JSON
      const msg = pbDecode(plain);
      const resp = pbDecode(msg[11] || new Uint8Array(0));
      if (resp[1]) throw new Error(ep + " 오류 상태 " + resp[1]);
      const buf = pbDecode(resp[2] || new Uint8Array(0));
      const part = buf[2] || new Uint8Array(0);
      total = buf[3] || 0;
      if ((buf[1] || 0) !== offset) throw new Error(ep + " 조각 위치가 어긋났어요");
      chunks.push(part);
      offset += part.length;
      if (offset >= total || !part.length) break;
    }
    return JSON.parse(dec.decode(concat(...chunks)));
  }

  /** set_params with a raw JSON body ({"Humidifier":{...}}); device answers {"status":"success"}. */
  async setParams(values, device = DEVICE_NAME) {
    const body = enc.encode(JSON.stringify({ [device]: values }));
    const plain = await this.call("set_params", body);
    const text = dec.decode(plain);
    if (!text.includes("success")) throw new Error("set_params 응답: " + (text || "(빈 응답)"));
    return true;
  }
}
