/** Lecture d'entiers dans un tableau d'octets (= Pgc.kt / Iso9660 de LMP Light). */
export const SECTOR = 2048;
export const u8 = (b: Uint8Array, o: number) => b[o] ?? 0;
export const be16 = (b: Uint8Array, o: number) => (u8(b, o) << 8) | u8(b, o + 1);
export const be32 = (b: Uint8Array, o: number) => be16(b, o) * 65536 + be16(b, o + 2);
export const le32 = (b: Uint8Array, o: number) => (u8(b, o + 3) * 256 + u8(b, o + 2)) * 65536 + (u8(b, o + 1) << 8) + u8(b, o);
export function ascii(b: Uint8Array, o: number, n: number): string {
  let s = "";
  for (let i = 0; i < n; i++) s += String.fromCharCode(u8(b, o + i));
  return s;
}

/** Source d'octets à accès direct (Drive dans la page, fichier local dans les tests). */
export interface ByteSource {
  readonly size: number;
  read(position: number, length: number): Promise<Uint8Array>;
}

/** Contenu illisible par la page : message à montrer tel quel. */
export class DiscError extends Error {}
