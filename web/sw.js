// Offline cache for the Pulsa BLE page: network first (3 s), cache when offline.
const CACHE = "pulsa-v5";
const FILES = ["./", "./index.html", "./core.js?v=5", "./manifest.webmanifest"];
self.addEventListener("install", (e) => e.waitUntil(caches.open(CACHE).then((c) => c.addAll(FILES)).then(() => self.skipWaiting())));
self.addEventListener("activate", (e) => e.waitUntil(
  caches.keys().then((ks) => Promise.all(ks.filter((k) => k !== CACHE).map((k) => caches.delete(k)))).then(() => self.clients.claim())));
self.addEventListener("fetch", (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== "GET" || url.origin !== location.origin || url.pathname.endsWith("/pop.txt")) return;
  e.respondWith(caches.open(CACHE).then(async (c) => {
    const hit = await c.match(e.request);
    const net = fetch(e.request).then((r) => {
      if (r.ok && !r.redirected) c.put(e.request, r.clone()); // never cache the login redirect
      return r.ok && !r.redirected ? r : hit || r;
    });
    if (!hit) return net;
    return Promise.race([net.catch(() => hit), new Promise((res) => setTimeout(() => res(hit), 3000))]);
  }));
});
