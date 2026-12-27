#!/usr/bin/env bash
# FEAT-088 — libdvdread + libdvdnav de Light (mêmes versions, empreintes et correctif, lus dans light/dvdnav/build.sh) en WebAssembly.
# Sortie : build/menu.js + build/menu.wasm, licences et sources. Bibliothèques gardées hors de Git : ${LMP_DVDNAV_CACHE:-~/.cache/lmplight-dvdnav}/wasm-<empreinte>.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
light="$here/../../light/dvdnav/build.sh"
out="$here/../build"
EMSDK_VERSION="$(sed -n 's/^EMSDK_VERSION=//p' "$here/../decoder/build.sh")"

if ! command -v emcc >/dev/null; then
  sdk="${EMSDK:-$HOME/.cache/emsdk}"
  [ -f "$sdk/emsdk_env.sh" ] || { echo "Emscripten absent (emsdk $EMSDK_VERSION attendu dans $sdk)" >&2; exit 1; }
  # shellcheck disable=SC1091
  EMSDK_QUIET=1 . "$sdk/emsdk_env.sh"
fi

eval "$(grep -E '^DVD(READ|NAV)_(VERSION|URL|SHA256)=' "$light")"
cache="${LMP_DVDNAV_CACHE:-$HOME/.cache/lmplight-dvdnav}"
prefix="$cache/wasm-$(cat "$here/build.sh" "$light" | sha256sum | cut -c1-12)"
flags="-Os -ffunction-sections -fdata-sections -D__GLIBC__"           # libdvdread : pour <byteswap.h>, qu'Emscripten a aussi

if [ ! -f "$prefix/lib/libdvdnav.a" ]; then
  mkdir -p "$cache"
  work="$prefix.build"; rm -rf "$work" "$prefix"; mkdir -p "$work"
  unpack() {                                                     # <url> <sha256>
    local archive="$cache/${1##*/}"
    [ -f "$archive" ] || { curl -fsSL --retry 4 -o "$archive.part" "$1"; mv "$archive.part" "$archive"; }
    [ "$(sha256sum "$archive" | cut -c1-64)" = "$2" ] || { echo "SHA-256 inattendu pour $archive" >&2; rm -f "$archive"; exit 1; }
    tar -xjf "$archive" -C "$work"
  }
  unpack "$DVDREAD_URL" "$DVDREAD_SHA256"; unpack "$DVDNAV_URL" "$DVDNAV_SHA256"
  read_src="$work/libdvdread-$DVDREAD_VERSION"; nav_src="$work/libdvdnav-$DVDNAV_VERSION"
  # correctif de Light : lecture par rappels au lieu d'un fichier
  sed -n "/<<'PY'\$/,/^PY\$/p" "$light" | sed '1d;$d' > "$work/correctif.py"
  python3 -I "$work/correctif.py" "$read_src/src/dvd_input.c"
  # commandes qui tournent en rond : libdvdnav n'en sortirait jamais, et le fil de lecture avec elle (S8)
  grep -q '^  while(link_values.command != PlayThis) {$' "$nav_src/src/vm/vm.c"
  sed -i 's/^static int process_command(vm_t \*vm, link_t link_values) {$/int lmp_looped;\n&\n  int hops = 0;/; s/^  while(link_values.command != PlayThis) {$/&\n    if(++hops > 500) { lmp_looped = 1; return 0; }/' "$nav_src/src/vm/vm.c"
  lib() {                                                        # <sources> <options…>
    local src="$1"; shift
    (cd "$src" && CFLAGS="$flags" emconfigure ./configure --host=i686-linux-gnu --prefix="$prefix" --enable-static --disable-shared --disable-apidoc "$@" \
      && emmake make -j"$(nproc)" && emmake make install) > "$src.log" 2>&1 || { tail -40 "$src.log" >&2; exit 1; }
  }
  lib "$read_src" --without-libdvdcss
  lib "$nav_src" DVDREAD_CFLAGS="-I$prefix/include" DVDREAD_LIBS="-L$prefix/lib -ldvdread"
  cp "$nav_src/COPYING" "$prefix/COPYING"
  rm -rf "$work"
fi

mkdir -p "$out"
emcc -O2 -I"$prefix/include" "$here/lmp_menu.c" "$prefix/lib/libdvdnav.a" "$prefix/lib/libdvdread.a" -o "$out/menu.js" \
  -sASYNCIFY -sASYNCIFY_STACK_SIZE=65536 -sSTACK_SIZE=1048576 -sMODULARIZE -sEXPORT_ES6 -sENVIRONMENT=worker -sFILESYSTEM=0 -sINITIAL_MEMORY=8388608 -sALLOW_MEMORY_GROWTH \
  -sMAXIMUM_MEMORY=33554432 -sEXPORTED_RUNTIME_METHODS=HEAPU8,HEAP32,UTF8ToString,ccall -sINCOMING_MODULE_JS_API=wasmBinary --no-entry
cp "$prefix/COPYING" "$out/DVD-COPYING.GPLv2.txt"
printf 'libdvdread %s et libdvdnav %s, GPL 2 ou ultérieure\nSources : %s (SHA-256 %s)\n          %s (SHA-256 %s)\nScript de compilation : light-web/menu/build.sh (dépôt LaserMediaPlayer, FEAT-088)\n' \
  "$DVDREAD_VERSION" "$DVDNAV_VERSION" "$DVDREAD_URL" "$DVDREAD_SHA256" "$DVDNAV_URL" "$DVDNAV_SHA256" > "$out/DVD-SOURCES.txt"
ls -l "$out/menu.wasm"
