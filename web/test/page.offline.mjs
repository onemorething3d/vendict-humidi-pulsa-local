// Offline check: load once online, then cut the network AND stop the server, reload, connect.
// Based on page.e2e.mjs. End-to-end check of index.html in real Chrome with a mocked navigator.bluetooth
// whose characteristics talk to test/fake_ble_device.py. Run: node test/page.e2e.mjs
import { createRequire } from "node:module";
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { spawn } from "node:child_process";
import { createInterface } from "node:readline";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";
import os from "node:os";
import assert from "node:assert/strict";

const require = createRequire(join(os.homedir(), "ky-dashboard", "package.json"));
const { chromium } = require("playwright-core");
const WEB = join(dirname(fileURLToPath(import.meta.url)), "..");
const PY = join(WEB, "..", ".venv", "bin", "python");

const types = { ".html": "text/html", ".js": "text/javascript", ".webmanifest": "application/manifest+json" };
const srv = createServer(async (req, res) => {
  const p = new URL(req.url, "http://x").pathname;
  if (p === "/pulsa/pop.txt") return res.end("abcd1234");
  if (/^\/icon-\d+\.png$/.test(p)) { res.writeHead(204); return res.end(); } // lives in homenet public/
  try {
    const f = join(WEB, p.replace(/^\/pulsa\/?/, "") || "index.html");
    const body = await readFile(f.endsWith("/") ? f + "index.html" : f);
    res.writeHead(200, { "content-type": types[f.slice(f.lastIndexOf("."))] || "application/octet-stream" });
    res.end(body);
  } catch { res.writeHead(404); res.end(); }
}).listen(0);
const port = srv.address().port;

const dev = spawn(PY, ["-I", join(WEB, "test", "fake_ble_device.py")], { env: { ...process.env, FAKE_POP: "abcd1234" } });
dev.stderr.on("data", (d) => process.stderr.write(d));
const lines = createInterface({ input: dev.stdout })[Symbol.asyncIterator]();
let calls = 0;
const devXfer = async (ep, hex) => {
  calls++;
  dev.stdin.write(JSON.stringify({ ep, hex }) + "\n");
  const r = JSON.parse((await lines.next()).value);
  if (r.err) throw new Error(r.err);
  return r.hex;
};

const browser = await chromium.launch({ executablePath: "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome", headless: true });
const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, serviceWorkers: "allow" });
await ctx.exposeBinding("__dev", (_s, ep, hex) => devXfer(ep, hex));
await ctx.addInitScript(() => {
  const EPS = ["prov-session", "proto-ver", "get_params", "set_params", "get_config"];
  const hex = (u) => [...u].map((x) => x.toString(16).padStart(2, "0")).join("");
  const unhex = (h) => Uint8Array.from(h.match(/../g) || [], (x) => parseInt(x, 16));
  const listeners = [];
  const chars = EPS.map((name, i) => {
    let last = "";
    return {
      uuid: "021aff5" + i + "-0382-4aea-bff4-6b3f1c5adfb4-fake",
      async getDescriptor() { return { async readValue() { return new DataView(new TextEncoder().encode(name).buffer); } }; },
      async writeValueWithResponse(b) { last = await window.__dev(name, hex(new Uint8Array(b))); },
      async readValue() { return new DataView(unhex(last).buffer); },
    };
  });
  const device = {
    name: "VDT-SH05_TEST",
    addEventListener(t, f) { if (t === "gattserverdisconnected") listeners.push(f); },
    gatt: {
      connected: false,
      async connect() { this.connected = true; return this; },
      disconnect() { if (!this.connected) return; this.connected = false; listeners.forEach((f) => f()); },
      async getPrimaryService() { return { async getCharacteristics() { return chars; } }; },
    },
  };
  window.__fakeDevice = device;
  Object.defineProperty(navigator, "bluetooth", { value: { async requestDevice() { return device; } } });
});

const page = await ctx.newPage();
const errors = [];
page.on("pageerror", (e) => errors.push(e.message));
await page.goto(`http://localhost:${port}/pulsa/`);
await page.waitForFunction(() => document.querySelector("#offline").textContent === "오프라인 준비됨", null, { timeout: 20000 });
console.log("ok: online load -> 오프라인 준비됨");

await ctx.setOffline(true);
await new Promise((r) => srv.close(r)); // server gone too
srv.closeAllConnections?.();
await page.reload();
assert.equal(await page.textContent("h1"), "펄사");
await page.click("#connect");
await page.waitForFunction(() => document.querySelector("#stateText").textContent === "연결됨" && document.querySelector("#power").textContent !== "전원", null, { timeout: 15000 });
await page.click("#power");
await page.waitForTimeout(500);
console.log("ok: offline reload, connect with stored PoP, write:", await page.textContent("#power"));
assert.deepEqual(errors, []);
await browser.close(); dev.kill();
