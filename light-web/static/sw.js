/* FEAT-086 — garde la page elle-même, pour l'ouvrir sans réseau. Rien de Drive ne passe par ici ; les épisodes sont gardés par le fil de lecture. */
const VERSION = "@VERSION@", CACHE = `lmp-page-${VERSION}`, SLOW = 5000;
const FILES = ["./", `main.js?v=${VERSION}`, `worker.js?v=${VERSION}`, `audio.js?v=${VERSION}`, `decoder.wasm?v=${VERSION}`, `menu.wasm?v=${VERSION}`, `style.css?v=${VERSION}`, "manifest.webmanifest", "icon-180.png", "icon-512.png", "licenses.txt"];

/** Tout, de la même version, ou rien : pendant une publication, le serveur peut mélanger l'ancienne et la nouvelle. */
async function keep() {
  const cache = await caches.open(CACHE);
  try {
    await Promise.all(FILES.map(async (f) => {
      const r = await fetch(f, { cache: "reload" });
      if (!r.ok) throw new Error(`${f} : ${r.status}`);
      if (/^(\.\/|main|worker)/.test(f) && !(await r.clone().text()).includes(VERSION.split("-")[0])) throw new Error(`${f} : autre version`);
      await cache.put(f, r);
    }));
  } catch (e) { await caches.delete(CACHE); throw e; }
}
self.addEventListener("install", (e) => e.waitUntil(keep()));
self.addEventListener("activate", (e) => e.waitUntil((async () => { for (const k of await caches.keys()) if (k.startsWith("lmp-page-") && k !== CACHE) await caches.delete(k); })()));

/** La dernière version tant que le réseau répond ; sinon celle qui est gardée. */
async function page(request) {
  const kept = async () => (await caches.open(CACHE)).match("./");
  try { return await Promise.race([fetch(request), new Promise((_, no) => setTimeout(() => no(new Error("lent")), SLOW))]); }
  catch { return (await kept()) ?? fetch(request); }
}
self.addEventListener("fetch", (e) => {
  const u = new URL(e.request.url);
  if (e.request.method !== "GET" || u.origin !== location.origin) return;
  if (e.request.mode === "navigate") { if (u.pathname === new URL("./", location.href).pathname) e.respondWith(page(e.request)); return; }
  e.respondWith((async () => (await (await caches.open(CACHE)).match(e.request)) ?? fetch(e.request))());
});
