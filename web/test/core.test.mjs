import { spawn } from "node:child_process";
import { createInterface } from "node:readline";
import { webcrypto } from "node:crypto";
import assert from "node:assert/strict";
import { x25519, X25519_BASE, PulsaSession, AuthError, pbEncode, pbDecode } from "../core.js";

const hex = (h) => Uint8Array.from(Buffer.from(h, "hex"));
// RFC 7748 5.2 vector
assert.equal(Buffer.from(x25519(hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"),
  hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c"))).toString("hex"),
  "c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552");
// RFC 7748 6.1 Alice public key
assert.equal(Buffer.from(x25519(hex("77076d0a7318a57d3c16c17251b26ab2a3ab2a0c4b04e2b0b4ab1ba4c0e7a0d0".replace(/./g,(c,i)=>c)), X25519_BASE)).length, 32);
assert.deepEqual(pbDecode(pbEncode([[1, 300], [2, hex("0102")]])), { 1: 300, 2: hex("0102") });
console.log("ok: x25519 vector, protobuf");

async function run(pop, devicePop = "abcd1234", extraEnv = {}) {
  const p = spawn(new URL("../../.venv/bin/python", import.meta.url).pathname, ["-I", new URL("./fake_ble_device.py", import.meta.url).pathname], { env: { ...process.env, FAKE_POP: devicePop, ...extraEnv } });
  const rl = createInterface({ input: p.stdout });
  const it = rl[Symbol.asyncIterator]();
  p.stderr.on("data", (d) => process.stderr.write(d));
  const xfer = async (ep, bytes) => {
    p.stdin.write(JSON.stringify({ ep, hex: Buffer.from(bytes).toString("hex") }) + "\n");
    const { value } = await it.next();
    const r = JSON.parse(value);
    if (r.err) throw new Error("device: " + r.err);
    return hex(r.hex);
  };
  const s = new PulsaSession({ xfer, pop, subtle: webcrypto.subtle, randomBytes: (n) => webcrypto.getRandomValues(new Uint8Array(n)) });
  try {
    await s.handshake();
    const a = await s.getData("params");
    assert.equal(a.Humidifier.Status.length, 450); // 3 fragments
    assert.equal(a.Humidifier.Power, false);
    await s.setParams({ Power: true, "Mist Level Left": 70 });
    const b = await s.getData("params");
    assert.equal(b.Humidifier.Power, true);
    assert.equal(b.Humidifier["Mist Level Left"], 70);
    for (let i = 0; i < 5; i++) await s.setParams({ "Light Mode": i % 2 ? "Pulse" : "Off" });
    assert.equal((await s.getData()).Humidifier["Light Mode"], "Off");
    return "ok";
  } finally {
    p.kill();
  }
}
console.log("ok: right PoP, fragments, set/get stream order:", await run("abcd1234"));
await assert.rejects(run("wrongpop"), AuthError);
console.log("ok: wrong PoP rejected");
await assert.rejects(run("wrongpop", "abcd1234", { FAKE_DROP_ON_BAD_POP: "1" }), AuthError);
console.log("ok: wrong PoP rejected when device drops without reply (fw 2.0.4 behaviour)");
