import assert from "node:assert/strict";
import { test } from "node:test";
import { authorizeUrl, parseReturn, SCOPE, clientIdIn } from "../src/core/auth.ts";
import { volumeOf, firstEpisode, episodesIn } from "../src/core/disc.ts";
import { Drive, DriveError } from "../src/core/drive.ts";
import { Presenter } from "../src/core/presenter.ts";
import { ReadAhead, WINDOW, CHUNK, PARALLEL } from "../src/core/readahead.ts";
import { Timeline } from "../src/core/timeline.ts";

test("volumes Pony Canyon : étiquettes et numéros d'épisode de Light", () => {
  assert.deepEqual(["DBZ_VOL_18", "DRAGON_BALL_Z_18", "Dragonball Z 7.iso", "DBGT_01", "SAINT_SEIYA_3", "DBZ_VOL_99"].map(volumeOf), [18, 18, 7, null, null, null]);
  assert.deepEqual([1, 18, 23, 24, 26, 42, 49].map(firstEpisode), [1, 103, 133, 138, 148, 244, 286]);
  assert.deepEqual([0, 18, 24, 50].map(episodesIn), [0, 6, 5, 0]);
});

test("connexion : adresse demandée, retour valide, refus, état inattendu", () => {
  const u = new URL(authorizeUrl("1-a.apps.googleusercontent.com", "https://x.github.io/p/", "s1"));
  assert.equal(u.searchParams.get("response_type"), "token");
  assert.equal(u.searchParams.get("redirect_uri"), "https://x.github.io/p/");
  const ok = `#state=s1&access_token=T&expires_in=3599&scope=${encodeURIComponent(SCOPE)}`;
  assert.deepEqual(parseReturn(ok, "s1", 1000), { value: "T", expiresAt: 3_600_000 });
  assert.match(parseReturn(ok, "autre", 0) as string, /inattendue/);
  assert.match(parseReturn(ok, null, 0) as string, /inattendue/);
  assert.match(parseReturn("#state=s1&access_token=T&scope=email", "s1", 0) as string, /pas été autorisée/);
  assert.match(parseReturn("#error=access_denied&state=s1", "s1", 0) as string, /annulée/);
  assert.equal(parseReturn("", "s1", 0), null);
  assert.ok(clientIdIn("12-ab.apps.googleusercontent.com") && !clientIdIn("12-ab"));
});

/** Drive simulé : [answers] donne la réponse de chaque essai ; le temps avance avec les attentes. */
function drive(answers: (() => Response | Promise<Response>)[]) {
  let now = 0, n = 0;
  const seen: (string | null)[] = [];
  const d = new Drive(() => "T", {
    fetch: async (_u, o) => { seen.push(new Headers(o?.headers).get("range")); return answers[Math.min(n++, answers.length - 1)]!(); },
    now: () => now, sleep: async (ms) => { now += ms; }, log: () => {},
  });
  return { d, seen, calls: () => n };
}
const part = (n: number) => () => new Response(new Uint8Array(n), { status: 206 });
const kind = (k: string) => (e: unknown) => e instanceof DriveError && e.kind === k;

test("Drive : panne passagère réessayée, plage courte refusée, erreurs nommées", async () => {
  const a = drive([() => Promise.reject(new TypeError("x")), () => new Response("", { status: 503 }), part(5), part(10)]);
  assert.equal((await a.d.source({ id: "f", size: 1000 }).read(100, 10)).length, 10);
  assert.equal(a.calls(), 4); assert.equal(a.seen[0], "bytes=100-109"); assert.equal(a.d.retries, 3);
  const read = (r: () => Response | Promise<Response>) => { const x = drive([r]); return x.d.source({ id: "f", size: 1000 }).read(0, 10); };
  await assert.rejects(read(() => new Response("", { status: 401 })), kind("auth"));
  await assert.rejects(read(() => new Response("", { status: 404 })), kind("missing"));
  await assert.rejects(read(() => new Response('{"reason":"downloadQuotaExceeded"}', { status: 403 })), kind("quota"));
  await assert.rejects(read(() => Promise.reject(new TypeError("x"))), kind("network"));       // abandon après 30 s
});

const cell = (first: number, n: number) => ({ first, last: first + n - 1, lastVobu: first, vobus: [first], times: [] as [number, number][] });
test("lecture anticipée : ordre gardé, cellules disjointes, mémoire et parallélisme bornés", async () => {
  const t = new Timeline([
    { cell: cell(100, 20_000), start: 0, duration: 1000, offset: 0, virtual: 0, sPtm: 0 },
    { cell: cell(50_000, 3_000), start: 1000, duration: 1000, offset: 0, virtual: 20_000, sPtm: 0 },
  ]);
  let active = 0, peak = 0;
  const r = new ReadAhead({
    size: 1e12,
    read: async (p, n) => {
      peak = Math.max(peak, ++active);
      await new Promise((ok) => setTimeout(ok, (p / 2048) % 7));
      active--;
      const b = new Uint8Array(n); new DataView(b.buffer).setUint32(0, p / 2048); return b;
    },
  }, t, 5);
  let v = 5;
  for (let c = await r.take(); c; c = await r.take()) {
    assert.equal(c.virtual, v);
    assert.equal(new DataView(c.data.buffer).getUint32(0), v < 20_000 ? 100 + v : 50_000 + v - 20_000);
    assert.ok(r.held <= WINDOW + CHUNK);
    v += c.data.length / 2048;
  }
  assert.equal(v, 23_000); assert.ok(peak <= PARALLEL);
});

const P = 3753.75;
function presenter(n: number, from = 0) {
  const freed: number[] = [], p = new Presenter<{ pts: number; duration: number }>(from, (f) => freed.push(f.pts));
  for (let i = 0; i < n; i++) p.push({ pts: from + Math.round(i * P), duration: P });
  return { p, freed };
}
test("présentation : 24 i/s sur 60 Hz sans perte, puis fin", () => {
  const { p } = presenter(240);
  p.complete = true; p.start(0);
  let ticks = 0;
  for (; p.state === "playing"; ticks++) p.tick((ticks * 1000) / 60, 1000 / 60);
  assert.equal(p.shown, 240); assert.equal(p.lost, 0); assert.equal(p.state, "ended");
  assert.ok(Math.abs(ticks - 601) <= 2, `${ticks}`);
});
test("présentation : une image sautée est comptée, une file vide met en mémoire sans avancer", () => {
  const { p, freed } = presenter(10);
  p.start(0);
  assert.equal(p.tick(0, 16)?.pts, 0);
  assert.equal(p.tick(130, 16)?.pts, Math.round(3 * P));
  assert.equal(p.lost, 2); assert.equal(freed.length, 3);
  p.tick(5_000, 16);
  p.tick(5_016, 16);
  assert.equal(p.state, "buffering"); assert.equal(p.rebuffers, 1);
  assert.equal(p.position, Math.round(9 * P) + P);
  p.push({ pts: Math.round(10 * P), duration: P }); p.start(9_000);
  assert.equal(p.position, Math.round(9 * P) + P);
});

test("ID client : texte collé avec des restes accepté, code secret refusé", () => {
  const id = "123-ab_c.apps.googleusercontent.com";
  for (const t of [id, ` ${id}\n`, `https://${id}/`, `"${id}"`, `\u200b${id}`, "123-ab_c.apps.\ngoogleusercontent.com", `ID client : ${id}`, `ID client ${id}`]) assert.equal(clientIdIn(t), id, JSON.stringify(t));
  for (const t of ["", "GOCSPX-abc", "123456789", "lmp-light-web"]) assert.equal(clientIdIn(t), null);
});
