/** FEAT-070 S6 — journal gardé dans la page : survit à une recharge, jamais de jeton, d'ID client ni de nom de fichier. */
const KEY = "lmp.journal", LIMIT = 300_000;
let lines = localStorage.getItem(KEY) ?? "";
let dirty = false;

export function log(line: string) {
  lines += `${new Date().toISOString()} ${line}\n`;
  if (lines.length > LIMIT) lines = lines.slice(lines.indexOf("\n", lines.length - LIMIT * 0.8) + 1);
  if (!dirty) { dirty = true; setTimeout(save, 2_000); }
}
export function save() {
  dirty = false;
  try { localStorage.setItem(KEY, lines); } catch { /* stockage plein : le journal reste en mémoire */ }
}
export function clear() { lines = ""; save(); }

export async function share() {
  save();
  const file = new File([lines], `lmp-light-web-${new Date().toISOString().slice(0, 16).replace(/[:T]/g, "-")}.txt`, { type: "text/plain" });
  if (navigator.canShare?.({ files: [file] })) {
    try { await navigator.share({ files: [file] }); return; } catch (e) { if ((e as Error).name === "AbortError") return; }
  }
  const a = document.createElement("a");
  a.href = URL.createObjectURL(file); a.download = file.name; a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 60_000);
}
