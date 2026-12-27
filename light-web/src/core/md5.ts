/** FEAT-071 — MD5, que WebCrypto n'offre pas : identifiant de disque des catalogues (`DVDDiscID` de libdvdread). */
const S = [7, 12, 17, 22, 5, 9, 14, 20, 4, 11, 16, 23, 6, 10, 15, 21];
const K = Uint32Array.from({ length: 64 }, (_, i) => Math.floor(Math.abs(Math.sin(i + 1)) * 2 ** 32));

export function md5(parts: Uint8Array[]): string {
  const n = parts.reduce((a, p) => a + p.length, 0), b = new Uint8Array((((n + 8) >> 6) + 1) << 6), v = new DataView(b.buffer);
  parts.reduce((o, p) => { b.set(p, o); return o + p.length; }, 0);
  b[n] = 0x80;
  v.setUint32(b.length - 8, n * 8, true); v.setUint32(b.length - 4, Math.floor(n / 2 ** 29), true);
  const h = [0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476];
  for (let o = 0; o < b.length; o += 64) {
    let [x, y, z, w] = h as [number, number, number, number];
    for (let i = 0; i < 64; i++) {
      const r = i >> 4;
      const f = r === 0 ? (y & z) | (~y & w) : r === 1 ? (w & y) | (~w & z) : r === 2 ? y ^ z ^ w : z ^ (y | ~w);
      const g = r === 0 ? i : r === 1 ? (5 * i + 1) & 15 : r === 2 ? (3 * i + 5) & 15 : (7 * i) & 15;
      const t = (x + f + K[i]! + v.getUint32(o + g * 4, true)) | 0, s = S[r * 4 + (i & 3)]!;
      x = w; w = z; z = y; y = (y + ((t << s) | (t >>> (32 - s)))) | 0;
    }
    [x, y, z, w].forEach((q, i) => { h[i] = (h[i]! + q) | 0; });
  }
  const out = new DataView(new ArrayBuffer(16));
  h.forEach((q, i) => out.setInt32(i * 4, q, true));
  return Array.from(new Uint8Array(out.buffer), (q) => q.toString(16).padStart(2, "0")).join("");
}
