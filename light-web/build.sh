#!/usr/bin/env bash
# FEAT-070 — construit la page d'essai dans dist/ : décodeur WebAssembly, scripts, fichiers fixes. Rien d'autre à publier.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
version="$(git rev-parse --short=7 HEAD 2>/dev/null || echo local)$(git diff --quiet HEAD -- . ../light 2>/dev/null || echo -modifié)"
[ -d node_modules ] || npm ci --silent
./decoder/build.sh
./menu/build.sh
node offsets.mjs ../plus/src/main/assets/default_catalog.json build/offsets.json
npm run --silent check
rm -rf dist; mkdir dist
npx esbuild src/main.ts src/worker.ts src/audio.ts --bundle --minify --format=iife --target=safari17 --outdir=dist --log-level=warning \
  --loader:.frag=text --loader:.vert=text --define:VERSION="\"$version\"" --define:import.meta.url=self.location.href
cp static/*.{css,png,webmanifest} build/decoder.wasm build/menu.wasm dist/
for f in index.html sw.js; do sed "s/@VERSION@/$version/g" "static/$f" > "dist/$f"; done
{ echo "LMP Light web : code source sur https://github.com/Manadthan/lasermediaplayer (light-web/), licence GPL (COPYING)."; echo
  cat build/FFmpeg-SOURCES.txt; echo; cat build/FFmpeg-COPYING.LGPLv2.1.txt; echo; cat build/DVD-SOURCES.txt; echo; echo "Anime4K (https://github.com/bloc97/Anime4K), shaders du filtre Anime4K :"; cat shaders/Anime4K-LICENSE.txt; echo; cat ../light/src/main/assets/licenses/AMD-FSR-LICENSE.txt; echo; cat build/DVD-COPYING.GPLv2.txt; } > dist/licenses.txt
touch dist/.nojekyll
if grep -rqE '[0-9]{6,}-[a-z0-9]+\.apps|ya29\.|GOCSPX-' dist; then echo "identifiant Google dans dist/" >&2; exit 1; fi
du -sh dist; echo "version $version"
