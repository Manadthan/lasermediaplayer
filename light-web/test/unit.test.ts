import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { Ac3Parser } from "../src/core/ac3.ts";
import { md5 } from "../src/core/md5.ts";
import { authorizeUrl, parseReturn, SCOPE, clientIdIn } from "../src/core/auth.ts";
import { volumeOf, firstEpisode, episodesIn } from "../src/core/disc.ts";
import { flacOf, Drive, DriveError } from "../src/core/drive.ts";
import { ANIME_90S, FILM, GAMUT_NTSC, GAMUT_PAL, screenMatrix, SIDE_COLUMNS } from "../src/core/image.ts";
import { Presenter } from "../src/core/presenter.ts";
import { BEHIND, CHUNK, PARALLEL, Store, WINDOW } from "../src/core/store.ts";
import { SoundClock } from "../src/core/soundclock.ts";
import { SoundQueue } from "../src/core/soundqueue.ts";
import { Skipper, TimeMap } from "../src/core/timemap.ts";
import { Timeline } from "../src/core/timeline.ts";

test("volumes Pony Canyon : étiquettes et numéros d'épisode de Light", () => {
  assert.deepEqual(["DBZ_VOL_18", "DRAGON_BALL_Z_18", "Dragonball Z 7.iso", "DBGT_01", "SAINT_SEIYA_3", "DBZ_VOL_99", "DBZ_KAI_C1D8.iso", "DBZKAI_03"].map(volumeOf), [18, 18, 7, null, null, null, null, null]);
  assert.deepEqual([1, 18, 23, 24, 26, 42, 49].map(firstEpisode), [1, 103, 133, 138, 148, 244, 286]);
  assert.deepEqual([0, 18, 24, 50].map(episodesIn), [0, 6, 5, 0]);
});

test("FEAT-071 : MD5 = node:crypto, sur des tailles autour des blocs", () => {
  for (const n of [0, 1, 55, 56, 63, 64, 65, 4096, 100_000]) {
    const b = Uint8Array.from({ length: n }, (_, i) => (i * 31) ^ (i >> 7));
    assert.equal(md5([b.subarray(0, n >> 1), b.subarray(n >> 1)]), createHash("md5").update(b).digest("hex"), `${n} octets`);
  }
});

test("FEAT-071 : trames AC-3 coupées n'importe où, instants des paquets, reste d'avant un saut ignoré", () => {
  const size = 4 * 192, frame = (k: number) => { const b = new Uint8Array(size).fill(k); b.set([0x0b, 0x77, 0, 0, 20]); return b; };
  const flux = new Uint8Array(6 * size); for (let k = 0; k < 6; k++) flux.set(frame(k + 1), k * size);
  const got: number[][] = [], p = new Ac3Parser((f) => got.push([f.data[9]!, f.data.length, f.pts]));
  p.feed(flux, 100, 700, -1, -1);                                                        // milieu de trame, sans repère
  p.feed(flux, 700, 2000, 9_000, 2 * size - 700);                                        // date la 3e trame
  p.feed(flux, 2000, 6 * size, -1, -1);
  assert.deepEqual(got, [[3, size, 9_000], [4, size, 11_880], [5, size, 14_760], [6, size, 17_640]]);
  p.reset(); got.length = 0;
  p.feed(flux, 0, size, 500, 0); assert.deepEqual(got, [[1, size, 500]]);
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

const cell = (first: number, n: number) => ({ first, last: first + n - 1, lastVobu: first, vobus: [first], chapter: 1, times: [] as [number, number][] });
function store() {
  const t = new Timeline([
    { cell: cell(100, 60_000), start: 0, duration: 1000, offset: 0, virtual: 0, sPtm: 0 },
    { cell: cell(90_000, 3_000), start: 1000, duration: 1000, offset: 0, virtual: 60_000, sPtm: 0 },
  ]);
  const seen = { active: 0, peak: 0, reads: 0, aborted: 0, failing: false }, never = new AbortController().signal;
  const s = new Store((signal) => ({
    size: 1e12,
    read: async (p, n) => {
      seen.reads++; seen.peak = Math.max(seen.peak, ++seen.active);
      await new Promise((ok) => setTimeout(ok, 1 + (p / 2048) % 5));
      seen.active--;
      if (signal.aborted) { seen.aborted++; throw signal.reason; }
      if (seen.failing) throw new Error("panne");
      const b = new Uint8Array(n); for (let o = 0; o < n; o += 2048) new DataView(b.buffer).setUint32(o, p / 2048 + o / 2048); return b;
    },
  }), t);
  return { s, seen, never };
}
test("réserve : la suite a échoué, la page n'attend plus une avance qui ne viendra pas", async () => {
  const { s, seen, never } = store();
  s.aim(0); assert.equal(s.complete, false); await s.take(0, never); seen.failing = true;
  for (const t = Date.now(); !s.complete; await new Promise((ok) => setTimeout(ok, 5))) assert.ok(Date.now() - t < 2_000, "panne jamais vue");
  let i = 1; await assert.rejects(async () => { for (;; i++) await s.take(i, never); }, /panne/);
  seen.failing = false; s.aim(i); assert.equal(s.complete, false, "nouvel essai"); await s.take(i, never);
});
test("réserve : ordre gardé, cellules disjointes, mémoire et parallélisme bornés", async () => {
  const { s, seen, never } = store();
  let v = 0, i = 0;
  s.aim(0);
  for (let c = await s.take(i, never); c; c = await s.take(++i, never)) {
    assert.equal(c.virtual, v);
    assert.equal(new DataView(c.data.buffer).getUint32(0), v < 60_000 ? 100 + v : 90_000 + v - 60_000);
    assert.ok(s.held <= WINDOW + BEHIND + 2 * CHUNK, `${s.held}`);
    v += c.data.length / 2048;
  }
  assert.equal(v, 63_000); assert.ok(seen.peak <= PARALLEL); assert.equal(seen.reads, s.chunks); assert.ok(s.complete);
});
test("réserve : un saut dans ce qui est déjà là ne relit rien ; loin, l'ancien est lâché ; une panne se rejoue", async () => {
  const { s, seen, never } = store(), settle = async () => { while (seen.active) await new Promise((ok) => setTimeout(ok, 5)); };
  s.aim(0); await settle();
  const before = seen.reads;
  assert.ok(s.has(40)); assert.equal(before, WINDOW / CHUNK);
  const nav = await s.sector(100 + 40 * 256 + 7, never);                                     // repère du saut, dans la réserve
  assert.equal(new DataView(nav.buffer, nav.byteOffset).getUint32(0), 100 + 40 * 256 + 7); assert.equal(seen.reads, before);
  s.aim(40); assert.ok(s.ready >= 8 * CHUNK);
  await settle(); s.aim(30); assert.ok(s.has(30), "retour en arrière");
  s.aim(200); const taken = await s.take(200, never);                                        // loin : rien d'utile
  assert.equal(taken!.virtual, 200 * 256); assert.ok(!s.has(30));
  await settle(); s.clear(); seen.failing = true; s.aim(5);
  await assert.rejects(s.take(5, never), /panne/);
  seen.failing = false; s.aim(5); assert.equal((await s.take(5, never))!.virtual, 5 * 256);
  const quit = new AbortController(), wait = s.take(230, quit.signal); quit.abort();
  await assert.rejects(wait); s.clear(); await settle();
});

test("calage : paliers, inverse, images à ne pas montrer", () => {
  const m = new TimeMap([[0, -30], [1000, -130], [2000, 70]]);
  assert.equal(m.toSound(0), 0); assert.equal(m.toSound(500 * 90), 470 * 90); assert.equal(m.toSound(1000 * 90), 870 * 90); assert.equal(m.toSound(2000 * 90), 2070 * 90);
  for (const ms of [40, 500, 1000, 1500, 2000, 9000]) assert.equal(m.toVideo(m.toSound(ms * 90)), ms * 90, `${ms}`);
  assert.equal(m.toVideo(2000 * 90), 2000 * 90, "dans le trou : début du palier");
  const s = new Skipper(), shown: number[] = [];
  for (let i = 0; i < 60; i++) if (s.show(m.toSound(Math.round(i * P)), P)) shown.push(i);
  assert.deepEqual([...Array(60).keys()].filter((i) => !shown.includes(i)), [1, 24, 25, 26]);   // −30 ms au début, −100 ms à 1 s
  assert.equal(new TimeMap(null).toSound(1234), 1234);
});

test("file du son : place exacte, trou en silence, manque signalé, fin en silence", () => {
  const q = new SoundQueue(), block = (sample: number, n: number) => ({ sample, channels: [Float32Array.from({ length: n }, (_, i) => sample + i)] });
  const pull = (n: number) => { const o = [new Float32Array(n), new Float32Array(n)]; return { ok: q.fill(o), left: [...o[0]!], right: [...o[1]!] }; };
  q.reset(100); q.push(block(100, 6)); q.push(block(106, 4)); q.push(block(112, 4));
  assert.deepEqual(pull(4).left, [0, 0, 0, 0]); assert.equal(q.position, 100);                // pas encore lancée
  q.playing = true;
  assert.deepEqual(pull(8).right, [100, 101, 102, 103, 104, 105, 106, 107]);
  assert.deepEqual(pull(8).left, [108, 109, 0, 0, 112, 113, 114, 115]);
  const dry = pull(8); assert.equal(dry.ok, false); assert.equal(q.position, 116); assert.equal(q.playing, false);
  q.complete = q.playing = true; assert.equal(pull(8).ok, true); assert.equal(q.position, 124);
});

test("horloge du son : lissée, retard du haut-parleur compté une fois, pause et réglage", () => {
  // [told] : retard que le relevé contient déjà ; vrai retard 30 ms ; relevé à 1 ms près
  for (const [told, latency] of [[30, 0.03], [30, 0], [0, 0.03]] as const) {
    const c = new SoundClock(48_000, 0), noise = (n: number) => ((n * 7919) % 11) / 10 - 0.5;
    c.set({ frame: 48_000, sample: 4_800, playing: true });
    let worst = 0;
    for (let k = 0; k < 600; k++) {
      const now = 1_000 + k * 16.67, at = Math.floor((now / 1000) * 375) / 375;                // currentTime avance par blocs de 128
      const p = c.position(now, { currentTime: at, contextTime: (now - told - 3) / 1000 + noise(k) / 1000, performanceTime: now - 3, latency });
      if (k > 200) worst = Math.max(worst, Math.abs(p / 48 - (now - 1_000 - 30 + 100)));
    }
    assert.ok(worst < 4, `relevé ${told}, latence ${latency} : ${worst.toFixed(1)} ms`);
  }
  const c = new SoundClock(48_000, 480), o = { currentTime: 2, contextTime: 0, performanceTime: 0, latency: 0.02 };
  assert.equal(c.position(5, o), 480);
  c.set({ frame: 48_000, sample: 480, playing: true }); assert.ok(Math.abs(c.raw(5, o) - 480 - 0.98 * 48_000) < 1);
  c.trim = 100; assert.ok(Math.abs(c.raw(5, o) - 480 - 0.88 * 48_000) < 1);
  c.set({ frame: 99_000, sample: 9_000, playing: false }); assert.equal(c.position(6, o), 9_000);
});

test("horloge du son : relevé du navigateur resté à zéro ou figé (iPad, Safari 17), l'heure avance quand même", () => {
  for (const contextTime of [0, 0.5]) {
    const c = new SoundClock(48_000, 0); c.set({ frame: 48_000 * 12, sample: 0, playing: true });
    let worst = 0, before = -1;
    for (let k = 0; k < 1_200; k++) {
      const now = 12_000 + k * 16.67, p = c.position(now, { currentTime: Math.floor((now / 1000) * 375) / 375, contextTime, performanceTime: now - 2, latency: 0.0027 }) / 48;
      assert.ok(p >= before, "jamais en arrière"); before = p;
      if (k > 60) worst = Math.max(worst, Math.abs(p - (now - 12_000)));
    }
    assert.ok(worst < 10, `${contextTime} : ${worst.toFixed(1)} ms`);
  }
});

test("VF ou JP TV d'après le nom du fichier", () => {
  for (const [name, n] of [["DBZ_103_FR_dragon_box.flac", "103 fr_vf"], ["DBZ 007 - VF.flac", "7 fr_vf"], ["DBZ 103 - Fuji - R2J DVD video synced.flac", "103 jp_broadcast_tv"], ["DBZ 104 - Ishikawa - R2J - Dragon Box FR.flac", "104 jp_broadcast_tv"],
    ["DBZ 5 - Tokai.flac", "5 jp_broadcast_tv"], ["DB103 - DBOX video synced.flac", null], ["DB 103 - Fuji - R2J.flac", null], ["DBZ_103.flac", null], ["DBGT_01_FR.flac", "GT 1 fr_vf"], ["DBGT_065_FR.flac", null],
    ["[X] DBZ - Movie 10 - French.flac", null], ["DBZ_292_FR.flac", null], ["DBZ_1034_FR.flac", null]] as const) { const x = flacOf(name); assert.equal(x && `${x.gt ? "GT " : ""}${x.episode} ${x.id}`, n, name); }
});

const P = 3753.75;
function presenter(n: number, from = 0) {
  const freed: number[] = [], p = new Presenter<{ pts: number; duration: number }>(from, (f) => freed.push(f.pts));
  for (let i = 0; i < n; i++) p.push({ pts: from + Math.round(i * P), duration: P });
  return { p, freed };
}
test("présentation : 24 i/s sur 60 Hz sans perte, puis fin", () => {
  const { p } = presenter(240);
  p.complete = true; p.start();
  let ticks = 0;
  for (; p.state === "playing"; ticks++) p.tick(ticks * 1500, 750);
  assert.equal(p.shown, 240); assert.equal(p.lost, 0); assert.equal(p.state, "ended");
  assert.ok(Math.abs(ticks - 601) <= 2, `${ticks}`);
});
test("présentation : une image sautée est comptée, une file vide met en mémoire sans avancer", () => {
  const { p, freed } = presenter(10);
  p.start();
  assert.equal(p.tick(0, 720)?.pts, 0);
  assert.equal(p.tick(130 * 90, 720)?.pts, Math.round(3 * P));
  assert.equal(p.lost, 2); assert.equal(freed.length, 3);
  p.tick(5_000 * 90, 720);
  p.tick(5_016 * 90, 720);
  assert.equal(p.state, "buffering"); assert.equal(p.rebuffers, 1);
  assert.equal(p.position, Math.round(9 * P) + P);
  p.push({ pts: Math.round(10 * P), duration: P }); p.start();
  assert.equal(p.position, Math.round(9 * P) + P);
});

test("ID client : texte collé avec des restes accepté, code secret refusé", () => {
  const id = "123-ab_c.apps.googleusercontent.com";
  for (const t of [id, ` ${id}\n`, `https://${id}/`, `"${id}"`, `\u200b${id}`, "123-ab_c.apps.\ngoogleusercontent.com", `ID client : ${id}`, `ID client ${id}`]) assert.equal(clientIdIn(t), id, JSON.stringify(t));
  for (const t of ["", "GOCSPX-abc", "123456789", "lmp-light-web"]) assert.equal(clientIdIn(t), null);
});

test("réglages d'image : ceux de LightImage.kt, recadrage compris", () => {
  const kt = readFileSync(new URL("../../light-core/src/main/kotlin/io/github/manadthan/lmplight/core/LightImage.kt", import.meta.url), "utf8");
  const part = (name: string) => { const i = kt.indexOf(`object ${name}`); assert.ok(i >= 0, name); return kt.slice(i, kt.indexOf("\n}", i)); };
  const matrix = (name: string) => new RegExp(`val ${name} = floatArrayOf\\(([^)]*)\\)`).exec(part("LightFilterParams"))![1]!.split(",").map((x) => x.trim()).filter(Boolean).map(parseFloat);
  for (const [name, value] of Object.entries(ANIME_90S)) assert.equal(value, Number(new RegExp(`const val ${name} = (-?[\\d.]+)f`).exec(part("Anime90sFilterParams"))![1]), name);
  for (const [name, value] of Object.entries(FILM)) assert.equal(value, Number(new RegExp(`const val ${name} = (-?[\\d.]+)f`).exec(part("FilmFilterParams"))![1]), `FEAT-108 A6 : ${name}`);
  assert.equal([...part("FilmFilterParams").matchAll(/const val/g)].length, Object.keys(FILM).length, "aucun réglage oublié");
  assert.deepEqual(GAMUT_NTSC, matrix("GAMUT_NTSC_SMPTE_C")); assert.deepEqual(GAMUT_PAL, matrix("GAMUT_PAL_EBU"));
  assert.equal(SIDE_COLUMNS, Number(/SIDE_COLUMNS = (\d+)/.exec(part("LightSmpteCrop"))![1]));
  // colonne et ligne de la source aux bords de l'écran : 6 en Puriste ; 2 % de plus de chaque côté en Anime 90s
  const edges = (m: number[], w: number) => [m[12]! * w, (m[0]! + m[12]!) * w, m[13]! * 480, (m[5]! + m[13]!) * 480].map((x) => Math.round(x * 100) / 100);
  assert.deepEqual(edges(screenMatrix("puriste", 720), 720), [6, 714, 0, 480]);
  for (const p of ["leger", "film", "anime90s"] as const) assert.deepEqual(edges(screenMatrix(p, 720), 720), [20.16, 699.84, 9.6, 470.4]);
  assert.deepEqual(edges(screenMatrix("puriste", 704), 704), [0, 704, 0, 480]);
});
