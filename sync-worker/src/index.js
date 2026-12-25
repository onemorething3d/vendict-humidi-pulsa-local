// GET /v1/state            -> {rev, data}   (rev 0 and data null when nothing was saved yet)
// PUT /v1/state {rev,data} -> {rev, data}   saved only if rev is still the latest; else 409 with the latest
// POST /v1/logs {entries:[{at,src,dev,line}]} -> {saved}  app connection log lines, per device (kept 30 days, at most 50000)
// GET  /v1/logs?since=ID   -> {entries:[{id,at,src,dev,line}], last}   since=0: the newest 300
// POST   /v1/battery {snaps:[{t,...}]} -> {saved}   battery log snapshots (t = ms, unique; kept 30 days)
// GET    /v1/battery?since=ID          -> {snaps, last, more}   stored after server id ID, in storage order (2000 a page)
// DELETE /v1/battery                   -> {deleted}   the "기록 지우기" button
// Every request needs "Authorization: Bearer <SYNC_TOKEN>".
const MAX_BODY = 256 * 1024;
const LOG_KEEP = 50000;
const LOG_KEEP_MS = 30 * 86400000;
const BATT_KEEP_MS = 30 * 86400000;

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), { status, headers: { "content-type": "application/json", "cache-control": "no-store" } });

async function authorized(req, env) {
  const got = new TextEncoder().encode(req.headers.get("authorization") || "");
  const want = new TextEncoder().encode(`Bearer ${env.SYNC_TOKEN || "\u0000"}`);
  if (!env.SYNC_TOKEN || got.byteLength !== want.byteLength) return false;
  return crypto.subtle.timingSafeEqual(got, want);
}

async function current(env) {
  const row = await env.DB.prepare("SELECT rev, body FROM state WHERE id = 1").first();
  return row ? { rev: row.rev, data: JSON.parse(row.body) } : { rev: 0, data: null };
}

export default {
  async fetch(req, env) {
    if (!(await authorized(req, env))) return json({ error: "unauthorized" }, 401);
    const url = new URL(req.url);
    if (url.pathname === "/v1/logs") return logs(req, env, url);
    if (url.pathname === "/v1/battery") return battery(req, env, url);
    if (url.pathname !== "/v1/state") return json({ error: "not found" }, 404);

    if (req.method === "GET") return json(await current(env));
    if (req.method !== "PUT") return json({ error: "method" }, 405);

    const text = await req.text();
    if (text.length > MAX_BODY) return json({ error: "too large" }, 413);
    let rev, data;
    try { ({ rev, data } = JSON.parse(text)); } catch { return json({ error: "bad json" }, 400); }
    if (!Number.isInteger(rev) || rev < 0 || typeof data !== "object" || data === null) return json({ error: "bad body" }, 400);

    // Learned battery values (v2.62): an app that doesn't know the newer learning method ("method", missing = 0)
    // can't replace values learned with it; its start-over points ("from", "cleared") still move forward.
    const cur = (await current(env)).data;
    const keep = cur && cur.power, inc = data.power;
    if (keep && (keep.method || 0) > ((inc && inc.method) || 0)) {
      data.power = { ...keep, from: Math.max(keep.from || 0, (inc && inc.from) || 0), cleared: Math.max(keep.cleared || 0, (inc && inc.cleared) || 0) };
    }

    const body = JSON.stringify(data);
    const now = Date.now();
    const res = rev === 0
      ? await env.DB.prepare("INSERT OR IGNORE INTO state (id, rev, body, updated_at) VALUES (1, 1, ?, ?)").bind(body, now).run()
      : await env.DB.prepare("UPDATE state SET rev = rev + 1, body = ?, updated_at = ? WHERE id = 1 AND rev = ?").bind(body, now, rev).run();
    if (!res.meta.changes) return json(await current(env), 409);
    return json({ rev: rev + 1, data });
  },
};

async function logs(req, env, url) {
  if (req.method === "GET") {
    const since = Math.max(0, parseInt(url.searchParams.get("since") || "0", 10) || 0);
    const q = since === 0
      ? env.DB.prepare("SELECT * FROM (SELECT id, at, src, dev, line FROM logs ORDER BY id DESC LIMIT 300) ORDER BY id")
      : env.DB.prepare("SELECT id, at, src, dev, line FROM logs WHERE id > ? ORDER BY id LIMIT 500").bind(since);
    const { results } = await q.all();
    const last = results.length ? results[results.length - 1].id : since;
    return json({ entries: results, last });
  }
  if (req.method !== "POST") return json({ error: "method" }, 405);
  const text = await req.text();
  if (text.length > MAX_BODY) return json({ error: "too large" }, 413);
  let entries;
  try { ({ entries } = JSON.parse(text)); } catch { return json({ error: "bad json" }, 400); }
  if (!Array.isArray(entries) || entries.length > 300) return json({ error: "bad body" }, 400);
  const ok = entries.filter((e) => e && Number.isInteger(e.at) && typeof e.src === "string" && typeof e.dev === "string" && typeof e.line === "string");
  if (ok.length) {
    const ins = env.DB.prepare("INSERT INTO logs (at, src, dev, line) VALUES (?, ?, ?, ?)");
    await env.DB.batch([
      ...ok.map((e) => ins.bind(e.at, e.src.slice(0, 40), e.dev.slice(0, 20), e.line.slice(0, 500))),
      env.DB.prepare("DELETE FROM logs WHERE id <= (SELECT MAX(id) FROM logs) - ? OR at < ?").bind(LOG_KEEP, Date.now() - LOG_KEEP_MS),
    ]);
  }
  return json({ saved: ok.length });
}

async function battery(req, env, url) {
  if (req.method === "GET") {
    const since = Math.max(0, parseInt(url.searchParams.get("since") || "0", 10) || 0);
    const limit = 2000;
    const { results } = await env.DB.prepare("SELECT id, snap FROM battery WHERE id > ? ORDER BY id LIMIT ?").bind(since, limit).all();
    const snaps = results.map((r) => JSON.parse(r.snap));
    return json({ snaps, last: results.length ? results[results.length - 1].id : since, more: results.length === limit });
  }
  if (req.method === "DELETE") {
    const r = await env.DB.prepare("DELETE FROM battery").run();
    return json({ deleted: r.meta.changes });
  }
  if (req.method !== "POST") return json({ error: "method" }, 405);
  const text = await req.text();
  if (text.length > MAX_BODY) return json({ error: "too large" }, 413);
  let snaps;
  try { ({ snaps } = JSON.parse(text)); } catch { return json({ error: "bad json" }, 400); }
  if (!Array.isArray(snaps) || snaps.length > 500) return json({ error: "bad body" }, 400);
  const ok = snaps.filter((s) => s && typeof s === "object" && Number.isInteger(s.t) && s.t > 0 && JSON.stringify(s).length <= 1000);
  if (ok.length) {
    // D1: at most 100 bound values per statement and few statements per request -> 50 rows per INSERT.
    const stmts = [];
    for (let i = 0; i < ok.length; i += 50) {
      const part = ok.slice(i, i + 50);
      stmts.push(env.DB.prepare("INSERT OR IGNORE INTO battery (t, snap) VALUES " + part.map(() => "(?, ?)").join(", "))
        .bind(...part.flatMap((s) => [s.t, JSON.stringify(s)])));
    }
    stmts.push(env.DB.prepare("DELETE FROM battery WHERE t < ?").bind(Date.now() - BATT_KEEP_MS));
    await env.DB.batch(stmts);
  }
  return json({ saved: ok.length });
}
