/** FEAT-081 A1 — CD = `CdLibrary`, `CdQueue`, `CdResumeStore`, `CdShelf` ; découpage et MP4 du FLAC. */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { test } from "node:test";
import { CD_IMAGES, CdQueue, cdOf, keep, pointOf, shelf, type CdImage } from "../src/core/cd.ts";
import { openFlac } from "../src/core/flac.ts";
import { FlacSplitter, initSegment, mediaSegment, type FlacFrame } from "../src/core/flacmp4.ts";

const reference = `${process.env.LIGHT_WEB_REFERENCE}.cds`, rows = JSON.parse(readFileSync(new URL("cds/cds.json", import.meta.url), "utf8"));
test("FEAT-081 A1 : CD, pistes, images, file, reprise et coffrets = light-core", { skip: existsSync(reference) ? false : "référence absente" }, () => {
  const cds = rows.map((r: any) => cdOf({ id: r.name, name: r.name, files: r.files }, r.json)), out: string[] = [];
  const line = (...x: unknown[]) => out.push(x.map((v) => (v === null || v === undefined ? "null" : String(v))).join("\t"));
  for (const d of cds) {
    line("cd", d.id, d.title, d.artist, d.year, d.readable, d.number, d.discTitle);
    for (const t of d.tracks) line("piste", t.number, t.title, t.artist, t.ms, t.file?.id);
    line("images", ...(Object.keys(CD_IMAGES) as CdImage[]).map((k) => d.images[k].map((f: any) => f.id).join(" ")));
    const q = new CdQueue(d), all = d.tracks.map((_: unknown, i: number) => i) as number[];
    out.push(`file\t${all.map((t) => { const at = q.from(t); return at === null ? "-" : [at, q.after(at), q.before(at, 3_000), q.before(at, 3_001)].map(String).join(":"); }).join(" ")}`);
    out.push(`reprise\t${all.flatMap((t) => [0, 4_999, 5_000, 59_999, 60_000].map((ms) => { const p = pointOf(keep({}, d, t, ms), d); return p ? `${p.track}:${p.ms}` : "-"; })).join(" ")}`);
  }
  for (const e of shelf(cds)) if (e.discs) line("coffret", e.discs.map((x) => `${x.number}:${x.cd.id}`).join(" "), e.title); else line("case", e.cd.id, e.title);
  assert.deepEqual(out, readFileSync(reference, "utf8").trimEnd().split("\n"));
});

let flac = true; try { execFileSync("flac", ["--version"]); } catch { flac = false; }
test("FEAT-081 A2 : trames retrouvées de n'importe où ; en MP4, le même son", { skip: flac ? false : "flac absent" }, async () => {
  const dir = mkdtempSync(`${tmpdir()}/cd-`), rate = 44_100, n = rate * 7 + 123, pcm = Buffer.alloc(n * 4);
  for (let i = 0, s = 1; i < n * 2; i++) { s = (s * 1103515245 + 12345) & 0x7fffffff; pcm.writeInt16LE(Math.round(9000 * Math.sin((i >> 1) / (20 + (i & 1) * 7)) + (s >> 16) % 3000), i * 2); }
  try {
    writeFileSync(`${dir}/a.raw`, pcm); execFileSync("flac", ["-s", "--endian=little", "--sign=signed", "--channels=2", "--bps=16", "--sample-rate=44100", "-o", `${dir}/a.flac`, `${dir}/a.raw`]);
    const file = readFileSync(`${dir}/a.flac`), info = await openFlac({ size: file.length, read: async (p, k) => file.subarray(p, p + k) });
    const cut = (from: number, step: number) => { const s = new FlacSplitter(info), all: FlacFrame[] = []; for (let o = info.start + from; o < file.length; o += step) all.push(...s.push(file.subarray(o, o + step), o + step >= file.length)); return all; };
    const whole = cut(0, 1 << 20);
    assert.equal(Buffer.compare(Buffer.concat(whole.map((f) => f.data)), file.subarray(info.start)), 0, "rien de perdu"); assert.equal(whole.reduce((a, f) => a + f.length, 0), n);
    for (const from of [1, 5_000, 200_000]) for (const step of [1_000, 65_536]) { const part = cut(from, step); assert.ok(part.length > 5); assert.deepEqual(part.map((f) => f.sample), whole.slice(-part.length).map((f) => f.sample)); assert.ok(part.every((f, i) => Buffer.compare(f.data, whole[whole.length - part.length + i]!.data) === 0)); }
    writeFileSync(`${dir}/a.mp4`, Buffer.concat([initSegment(info), mediaSegment(1, 0, whole.slice(0, 9)), mediaSegment(2, whole[9]!.sample, whole.slice(9))]));
    const back = execFileSync("ffmpeg", ["-v", "error", "-i", `${dir}/a.mp4`, "-f", "s16le", "-"], { maxBuffer: 1 << 26 });
    assert.equal(Buffer.compare(back, pcm), 0, "son du MP4");
  } finally { rmSync(dir, { recursive: true }); }
});
