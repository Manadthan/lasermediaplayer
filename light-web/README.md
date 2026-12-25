# LMP Light web (FEAT-070) — page d'essai

Go / no-go : LMP Light peut-elle tourner dans Safari ? Page statique, sans serveur : elle lit l'ISO sur Google Drive par
plages, décode le MPEG-2 en WebAssembly et dessine en WebGL 2. **Étape 3 : vidéo, VF en FLAC (le son
donne l'heure), filtre `Puriste` ou `Anime 90s`** (sans la réduction du grain de Light).

| Élément | Origine |
|---|---|
| `decoder/` | `light/src/main/cpp/lmp_mpeg2.c` et le FFmpeg épinglé de `light/ffmpeg/build.sh`, compilés par Emscripten 7.0.5 |
| `src/core/` | portage TypeScript du strict nécessaire de `light-core` ; égalité vérifiée par `test/media.test.ts` |
| `src/audio.ts`, `src/sound.ts` | fil audio (`AudioWorklet`) et heure entendue, que suit l'image |
| `offsets.mjs` | décalages de la VF tirés du catalogue de Plus, sans les noms de fichiers |
| `src/render.ts` | shaders de `light/src/main/assets/shaders/`, repris au build ; image égale à celle du banc de shaders du labo (`test/render.test.ts`) |
| `src/worker.ts`, `src/main.ts` | fil de lecture (Drive, démuxage, décodage) ; page, horloge et mesures |

```bash
./build.sh                     # -> dist/ (emsdk 7.0.5 dans ~/.cache/emsdk ou $EMSDK)
npm test                       # logique ; avec LIGHT_ISO, LIGHT_FLAC, LIGHT_WEB_REFERENCE, SHADER_BENCH et Playwright : ISO réel et page
```
Depuis le labo : `./lab.sh build light-web`. La référence vient de `WebReferenceTest` (`light-core`).

Publication : `.github/workflows/light-web-pages.yml` met `dist/` sur la branche `gh-pages` à chaque changement sur
`dbz/main`. Jamais d'ID client Google, de jeton ni de nom de fichier personnel dans le dépôt : l'ID est saisi dans la page.
