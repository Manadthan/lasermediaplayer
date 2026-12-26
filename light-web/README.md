# LMP Light web (FEAT-070 à FEAT-079)

LMP Light dans Safari. Page statique, sans serveur : elle lit les ISO sur Google Drive par plages, décode en WebAssembly et
dessine en WebGL 2. Volumes Dragon Ball Z, Dragon Ball GT, films, Dragon Box US et tout autre DVD non chiffré, titre par titre ; VF ou JP TV en FLAC (VF des
films avec ses silences), ou un des sons du DVD (le son donne l'heure), sous-titres SRT ou du DVD, titre suivant, accueil en images par série et coffret, filtre `Puriste` ou `Anime 90s`, images entrelacées comprises.
Reprise et « Vu » par épisode (mêmes clés que Light), chapitres, « Passer l'intro », double toucher, minuteur, vitesse sans changer les voix, verrou.
**Pas encore** : rangement à la main, CD audio, réduction du grain, choix de la meilleure trame (`HISTORY`, FEAT-045), partage de l'avancement avec Light et Plus.

| Élément | Origine |
|---|---|
| `decoder/` | `light/src/main/cpp/lmp_mpeg2.c`, `lmp_ac3.c` (son du DVD) et le FFmpeg épinglé de `light/ffmpeg/build.sh`, compilés par Emscripten 7.0.5 |
| `src/core/` | portage TypeScript du strict nécessaire de `light-core` ; égalité vérifiée par `test/media.test.ts` et, pour les catalogues, `test/catalog.test.ts` (catalogues inventés de `test/catalogs/`) et `test/subtitles.test.ts` (sous-titres inventés de `test/subtitles/`), `test/discs.test.ts` (index des vrais disques, noms inventés de `test/names/`), `test/library.test.ts` (bibliothèques inventées de `test/library/`), `test/films.test.ts`, `test/spu.test.ts` |
| `src/audio.ts`, `src/sound.ts` | fil audio (`AudioWorklet`) et heure entendue, que suit l'image |
| `offsets.mjs` | décalages de la VF et de la JP TV tirés du catalogue de Plus, noms de fichiers remplacés par leur empreinte ; les `*.catalog.json` de Drive passent avant |
| `src/render.ts` | shaders de `light/src/main/assets/shaders/`, repris au build ; image égale à celle du banc de shaders du labo (`test/render.test.ts`) |
| `src/worker.ts`, `src/main.ts` | fil de lecture (Drive, démuxage, décodage) ; page, horloge et mesures |

```bash
./build.sh                     # -> dist/ (emsdk 7.0.5 dans ~/.cache/emsdk ou $EMSDK)
npm test                       # logique ; avec LIGHT_ISO, LIGHT_FLAC (VF), LIGHT_JP (JP TV), LIGHT_WEB_REFERENCE, LIGHT_EXTRACTS (extraits des autres disques), SHADER_BENCH et Playwright : ISO réel et page
```
Depuis le labo : `./lab.sh build light-web`. La référence vient de `WebReferenceTest` (`light-core`).

Publication : `.github/workflows/light-web-pages.yml` met `dist/` sur la branche `gh-pages` à chaque changement sur
`dbz/main`. Jamais d'ID client Google, de jeton ni de nom de fichier personnel dans le dépôt : l'ID est saisi dans la page.
