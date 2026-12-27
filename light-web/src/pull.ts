/** FEAT-090 — tirer l'accueil vers le bas pour relire Drive. Installée, la page n'a pas le geste de Safari ; dans Safari, celui-ci rechargerait tout. */
export interface PullHost {
  /** L'accueil est-il là, prêt à être actualisé ? */
  ready(): boolean; refresh(): void;
}
/** Le doigt descend deux fois plus que l'étiquette (px) ; à [ARMED], relâcher actualise ; elle reste montrée au moins [SHOWN] ms. */
const ARMED = 60, MOST = 90, SHOWN = 600;

export class Pull {
  private box: HTMLElement; private host: PullHost;
  /** Départ du doigt ; [on] : le geste est bien une descente depuis le haut. */
  private from: { x: number; y: number; on: boolean } | null = null;
  private down = 0; private since: number | null = null;

  constructor(area: HTMLElement, box: HTMLElement, host: PullHost) {
    this.box = box; this.host = host;
    area.addEventListener("touchstart", (e) => {
      if (this.from) this.drop();
      const t = e.touches[0]!;
      if (e.touches.length === 1 && this.since === null && scrollY <= 0 && !(e.target as HTMLElement).closest("input") && host.ready()) this.from = { x: t.clientX, y: t.clientY, on: false };
    }, { passive: true });
    // posé d'avance et non passif : ajouté pendant le geste, Safari ne laisserait plus retenir le défilement
    area.addEventListener("touchmove", (e) => {
      if (!this.from) return;
      const t = e.touches[0]!, x = t.clientX - this.from.x, y = t.clientY - this.from.y;
      if (!this.from.on) {
        if (!x && !y) return;
        if (y <= Math.abs(x) || scrollY > 0 || !e.cancelable) { this.from = null; return; }      // défilement, ou rangée poussée de côté
        this.from.on = true;
      }
      e.preventDefault(); this.show(Math.min(MOST, Math.max(0, y / 2)), true);
    }, { passive: false });
    area.addEventListener("touchend", () => {
      if (!this.from) return;
      const go = this.from.on && this.down >= ARMED && host.ready();
      this.drop();
      if (go) host.refresh();
    });
    area.addEventListener("touchcancel", () => { if (this.from) this.drop(); });
  }

  /** Lecture de Drive en cours, jusqu'à [done]. */
  busy() { this.since = performance.now(); this.show(ARMED, false, "Actualisation…"); }
  done() {
    if (this.since === null) return;
    const mine = this.since; setTimeout(() => { if (this.since === mine) { this.since = null; this.show(0, false); } }, Math.max(0, SHOWN - (performance.now() - mine)));
  }

  private drop() { this.from = null; this.show(0, false); }
  private show(down: number, held: boolean, text = down >= ARMED ? "Relâche pour actualiser" : "Tire pour actualiser") {
    this.down = down;
    if (down > 0 && this.box.textContent !== text) this.box.textContent = text;
    this.box.classList.toggle("held", held); this.box.classList.toggle("shown", down > 0);
    this.box.style.transform = `translate(-50%, ${down}px)`;
  }
}
