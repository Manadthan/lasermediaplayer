# LMP Light web (FEAT-070 à FEAT-110)

LMP Light dans Safari. Page statique, sans serveur : elle lit les ISO sur Google Drive par plages, décode en WebAssembly et
dessine en WebGL 2. Volumes Dragon Ball Z, Dragon Ball GT, films, Dragon Box US et tout autre DVD non chiffré, titre par titre ; VF ou JP TV en FLAC (VF des
films avec ses silences), ou un des sons du DVD (le son donne l'heure), sous-titres SRT ou du DVD, titre suivant, accueil en rangées, en grille ou en liste avec recherche, filtres et tris (mêmes résultats que Light), filtres `Puriste`, `Léger`, `Film / série`, `Anime 90s` et `Anime4K` (grain, meilleure trame, avant / après), images entrelacées comprises.
Reprise et « Vu » par épisode (mêmes clés que Light), chapitres, « Passer l'intro », double toucher, minuteur, vitesse sans changer les voix, verrou.
CD copiés par Plus (`CD/<dossier>/album.json`), enchaînés sans blanc et écran éteint, au nom de leur dossier s'il a été renommé ; rangement à la main, sous les mêmes clés que Light.
Épisodes gardés sur l'appareil pour les regarder sans réseau. Menus des DVD : images, musique, boutons et choix ; un titre hors de la liste (bonus) se lit dans le menu.
**Pas encore** : partage du rangement avec Light et Plus.

| Élément | Origine |
|---|---|
| `decoder/` | `light/src/main/cpp/lmp_mpeg2.c`, `lmp_ac3.c` (son du DVD) et le FFmpeg épinglé de `light/ffmpeg/build.sh`, compilés par Emscripten 7.0.5 |
| `menu/` | libdvdread et libdvdnav (GPL v2 ou plus) aux versions et correctifs de `light/dvdnav/build.sh`, compilés avec Asyncify pour attendre Drive ; chargés au premier menu ouvert |
| `src/core/menu.ts`, `src/core/menuclock.ts`, `src/menuview.ts` | lecture des menus et écran ; mêmes menus que le pont de Light (`DvdMenuReferenceTest`, `test/menu.test.ts`) |
| `src/core/` | portage TypeScript du strict nécessaire de `light-core` ; égalité vérifiée par `test/media.test.ts` et, pour les catalogues, `test/catalog.test.ts` (catalogues inventés de `test/catalogs/`) et `test/subtitles.test.ts` (sous-titres inventés de `test/subtitles/`), `test/discs.test.ts` (index des vrais disques, noms inventés de `test/names/`), `test/library.test.ts` (bibliothèques inventées de `test/library/`), `test/home.test.ts` (accueils inventés de `test/home/cas.txt` : cases, filtres, tris et recherche de `HomeShelf`), `test/films.test.ts`, `test/spu.test.ts`, `test/titles.test.ts` (table des noms de titres, partagée avec `light-core`) |
| `src/audio.ts`, `src/sound.ts` | fil audio (`AudioWorklet`) et heure entendue, que suit l'image |
| `offsets.mjs` | décalages de la VF et de la JP TV tirés du catalogue de Plus, noms de fichiers remplacés par leur empreinte ; les `*.catalog.json` de Drive passent avant |
| `src/render.ts` | shaders de `light/src/main/assets/shaders/`, repris au build, et `fsr_easu.frag` de LMP Plus (AMD FSR, MIT) pour `Film / série` (FEAT-108) ; image égale à celle du banc de shaders du labo (`test/render.test.ts`) |
| `src/anime4k.ts`, `shaders/` | filtre `Anime4K` (FEAT-098) en trois niveaux : complet (taille VL, `shaders/`, convertie de bloc97/Anime4K, MIT), moyen et allégé (taille M de LMP Plus, reprise au build) ; préparé un programme à la fois, départ au moyen, allégé ou complet au choix dans « Filtre » (`Niveau`, complet gardé même trop lent), niveau qui a tenu gardé par appareil |
| `src/cdplayer.ts`, `src/core/flacmp4.ts` | CD : FLAC mis en MP4 fragmenté, un seul flux pour tout le disque |
| `src/core/sync.ts`, `src/syncview.ts` | avancement partagé avec Light et Plus (`lmpplus-progress.json`, seul fichier écrit sur Drive), mêmes règles que `LightProgressRules` ; éteint par défaut |
| `src/pull.ts` | tirer l'accueil vers le bas pour relire Drive (FEAT-090) |
| `src/worker.ts`, `src/main.ts` | fil de lecture (Drive, démuxage, décodage) ; page, horloge et mesures |

```bash
./build.sh                     # -> dist/ (emsdk 7.0.5 dans ~/.cache/emsdk ou $EMSDK)
npm test                       # logique ; avec LIGHT_ISO, LIGHT_FLAC (VF), LIGHT_JP (JP TV), LIGHT_WEB_REFERENCE, LIGHT_EXTRACTS (extraits des autres disques), SHADER_BENCH et Playwright : ISO réel et page
```
Depuis le labo : `./lab.sh build light-web`. La référence vient de `WebReferenceTest` (`light-core`).

Publication : `.github/workflows/light-web-pages.yml` met `dist/` sur la branche `gh-pages` à chaque changement sur
`dbz/main`. Jamais d'ID client Google, de jeton ni de nom de fichier personnel dans le dépôt : l'ID est saisi dans la page.
