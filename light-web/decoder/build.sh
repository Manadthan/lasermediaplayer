#!/usr/bin/env bash
# FEAT-070 — décodeur MPEG-2 de LMP Light (et FLAC, AC-3) en WebAssembly : même FFmpeg (version et SHA-256 lus dans
# light/ffmpeg/build.sh) et même lmp_mpeg2.c, un seul fil, SIMD. Sortie : build/decoder.js + build/decoder.wasm.
# FFmpeg compilé est gardé hors de Git : ${LMP_FFMPEG_CACHE:-~/.cache/lmplight-ffmpeg}/wasm-<empreinte>.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
light="$here/../../light"
out="$here/../build"
EMSDK_VERSION=7.0.5

if ! command -v emcc >/dev/null; then
  sdk="${EMSDK:-$HOME/.cache/emsdk}"
  [ -f "$sdk/emsdk_env.sh" ] || { echo "Emscripten absent (emsdk $EMSDK_VERSION attendu dans $sdk)" >&2; exit 1; }
  # shellcheck disable=SC1091
  EMSDK_QUIET=1 . "$sdk/emsdk_env.sh"
fi
case "$(emcc -dumpversion)" in "$EMSDK_VERSION"*) ;; *) echo "Emscripten $(emcc -dumpversion) au lieu de $EMSDK_VERSION" >&2; exit 1;; esac

val() { sed -n "s/^$1=\"\{0,1\}\([^\" ]*\).*/\1/p" "$light/ffmpeg/build.sh" | head -1; }
version="$(val FFMPEG_VERSION)"; sha="$(val FFMPEG_SHA256)"
url="https://ffmpeg.org/releases/ffmpeg-$version.tar.xz"
cache="${LMP_FFMPEG_CACHE:-$HOME/.cache/lmplight-ffmpeg}"
prefix="$cache/wasm-$(cat "$here/build.sh" "$light/ffmpeg/build.sh" | sha256sum | cut -c1-12)"
flags="-O3 -msimd128"

if [ ! -f "$prefix/lib/libavcodec.a" ]; then
  mkdir -p "$cache"
  archive="$cache/ffmpeg-$version.tar.xz"
  [ -f "$archive" ] || { curl -fsSL --retry 4 -o "$archive.part" "$url"; mv "$archive.part" "$archive"; }
  [ "$(sha256sum "$archive" | cut -c1-64)" = "$sha" ] || { echo "SHA-256 inattendu pour $archive" >&2; rm -f "$archive"; exit 1; }
  work="$prefix.build"; rm -rf "$work"; mkdir -p "$work"
  tar -xJf "$archive" -C "$work" --strip-components 1
  (cd "$work" && emconfigure ./configure --prefix="$prefix" --enable-cross-compile --target-os=none --arch=x86_32 \
    --cc=emcc --ar=emar --ranlib=emranlib --nm=emnm --disable-asm --disable-inline-asm --disable-x86asm --disable-stripping \
    --disable-everything --enable-decoder=mpeg2video,flac,ac3 --enable-parser=flac --disable-programs --disable-doc --disable-network \
    --disable-avformat --disable-avdevice --disable-avfilter --disable-swscale --disable-swresample \
    --disable-autodetect --disable-iconv --disable-debug --disable-pthreads --enable-static --disable-shared \
    --extra-cflags="$flags" > configure.log 2>&1 && emmake make -j"$(nproc)" > make.log 2>&1 && make install > /dev/null) \
    || { tail -30 "$work/configure.log" "$work/make.log" >&2; exit 1; }
  cp "$work/COPYING.LGPLv2.1" "$prefix/"
  rm -rf "$work"
fi

mkdir -p "$out"
emcc $flags -I"$prefix/include" -I"$light/src/main/cpp" "$here/lmp_web.c" "$here/lmp_flac.c" "$here/lmp_ac3.c" "$light/src/main/cpp/lmp_mpeg2.c" \
  "$prefix/lib/libavcodec.a" "$prefix/lib/libavutil.a" -o "$out/decoder.js" \
  -sMODULARIZE -sEXPORT_ES6 -sENVIRONMENT=worker -sFILESYSTEM=0 -sINITIAL_MEMORY=33554432 -sALLOW_MEMORY_GROWTH \
  -sMAXIMUM_MEMORY=67108864 -sEXPORTED_RUNTIME_METHODS=HEAPU8,HEAPF32 -sINCOMING_MODULE_JS_API=wasmBinary --no-entry
cp "$prefix/COPYING.LGPLv2.1" "$out/FFmpeg-COPYING.LGPLv2.1.txt"
printf 'FFmpeg %s, LGPL 2.1 ou ultérieure\nSources : %s\nSHA-256 : %s\nScript de compilation : light-web/decoder/build.sh (dépôt LaserMediaPlayer, FEAT-070)\n' \
  "$version" "$url" "$sha" > "$out/FFmpeg-SOURCES.txt"
ls -l "$out/decoder.wasm"
