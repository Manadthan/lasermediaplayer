#!/usr/bin/env bash
# LMP Light (FEAT-030a2, FEAT-105) — FFmpeg réduit aux décodeurs MPEG-2 vidéo et AC-3, pour les décodeurs intégrés de Light.
#
#   build.sh <android-arm64|host> <préfixe>
#
# Télécharge l'archive officielle épinglée (version + SHA-256 ci-dessous, vérifiée à chaque usage), la configure sans
# composant GPL ni nonfree (LGPL 2.1), sans programmes, sans réseau, sans avformat / swscale, et installe dans
# <préfixe> : include/, lib/libavcodec.a + lib/libavutil.a (statiques, PIC : liés dans liblmplight.so, seule
# bibliothèque native de Light), licenses/ (texte LGPL 2.1, URL et empreinte des sources, ligne configure).
# Rien n'est versionné : <préfixe> et l'archive vivent dans un cache hors Git (Gradle : $LMP_FFMPEG_CACHE, sinon
# ~/.cache/lmplight-ffmpeg ; <préfixe> contient l'empreinte de ce script). Déjà construit avec ce script → rien à faire.
#
# android-arm64 : NDK de $ANDROID_NDK_HOME (ou $ANDROID_HOME/ndk/$NDK_VERSION), clang aarch64-linux-android28, NEON.
# host          : compilateur C de l'hôte (Linux x86_64) — bibliothèque hôte des tests JVM (FEAT-030a2 A1 / A2).
set -euo pipefail

FFMPEG_VERSION=9.1   # « Gauss », 2026-11-20 : dernière branche stable au moment du build (FEAT-030a2 Q5)
FFMPEG_URL="https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz"
FFMPEG_SHA256=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433
NDK_VERSION=29.0.14206865
API=28

target="${1:?android-arm64|host}"
prefix="${2:?préfixe (dossier d installation)}"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
stamp="$prefix/.lmplight-ffmpeg"
self="$(sha256sum "$here/build.sh" | cut -c1-64)"

if [ -f "$stamp" ] && [ "$(cat "$stamp")" = "$self" ]; then
  echo "FFmpeg $FFMPEG_VERSION ($target) déjà construit : $prefix"
  exit 0
fi

# Composants : le strict nécessaire au décodage MPEG-2 et AC-3 (libavcodec + libavutil). --disable-autodetect : aucune
# bibliothèque du système détectée (zlib, vaapi…) → même résultat partout.
common=(
  --disable-everything --enable-decoder=mpeg2video --enable-decoder=ac3
  --disable-programs --disable-doc --disable-network
  --disable-avformat --disable-avdevice --disable-avfilter --disable-swscale --disable-swresample
  --disable-autodetect --disable-iconv --disable-debug
  --enable-pic --enable-static --disable-shared --enable-pthreads
  # une section par fonction / donnée : l'édition de liens de liblmplight.so (--gc-sections) ne garde que ce que les
  # décodeurs atteignent (mpeg12dec.c définit aussi les décodeurs MPEG-1 et IPU, non enregistrés : éliminés)
  --extra-cflags="-ffunction-sections -fdata-sections"
)

case "$target" in
  android-arm64)
    ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:-/opt/android-sdk}/ndk/$NDK_VERSION}"
    tc="$ndk/toolchains/llvm/prebuilt/linux-x86_64"
    [ -x "$tc/bin/aarch64-linux-android$API-clang" ] || { echo "NDK $NDK_VERSION introuvable ($ndk)" >&2; exit 1; }
    specific=(
      --enable-cross-compile --target-os=android --arch=aarch64 --cpu=armv8-a
      --cc="$tc/bin/aarch64-linux-android$API-clang" --cxx="$tc/bin/aarch64-linux-android$API-clang++"
      --ar="$tc/bin/llvm-ar" --nm="$tc/bin/llvm-nm" --ranlib="$tc/bin/llvm-ranlib" --strip="$tc/bin/llvm-strip"
      --sysroot="$tc/sysroot" --enable-neon --enable-asm --enable-inline-asm
    )
    ;;
  host)
    # assembleur x86 (nasm) facultatif : le code assembleur n'est pas nécessaire aux tests
    specific=()
    command -v nasm >/dev/null || specific+=(--disable-x86asm)
    ;;
  *) echo "cible inconnue : $target (android-arm64|host)" >&2; exit 2 ;;
esac

cache="$(dirname "$prefix")"
archive="$cache/ffmpeg-$FFMPEG_VERSION.tar.xz"
mkdir -p "$cache"
check() { [ "$(sha256sum "$1" | cut -c1-64)" = "$FFMPEG_SHA256" ]; }
if [ ! -f "$archive" ] || ! check "$archive"; then
  echo "Téléchargement de $FFMPEG_URL"
  curl -fsSL --retry 4 --retry-delay 5 -o "$archive.part" "$FFMPEG_URL"
  mv "$archive.part" "$archive"
fi
check "$archive" || { echo "SHA-256 inattendu pour $archive (attendu $FFMPEG_SHA256)" >&2; rm -f "$archive"; exit 1; }

work="$prefix.build"
rm -rf "$work" "$prefix"
mkdir -p "$work"
tar -xJf "$archive" -C "$work"
src="$work/ffmpeg-$FFMPEG_VERSION"
args=(--prefix="$prefix" "${common[@]}" "${specific[@]}")
echo "configure ${args[*]}"   # FEAT-030a2 A4 : ligne configure épinglée dans le journal de build
(cd "$src" && ./configure "${args[@]}" > "$work/configure.log" 2>&1) || { tail -30 "$work/configure.log" "$src/ffbuild/config.log" >&2; exit 1; }
# ligne configure embarquée dans la bibliothèque (avcodec_configuration) : sans chemin de la machine de build
sed -i -e "s#$prefix#<prefix>#g" -e "s#${tc:-/nonexistent}/#<ndk>/#g" "$src/config.h"
grep -E '^(Enabled decoders|License|threading support|ARCH|big-endian)' -A1 "$work/configure.log" | grep -v '^--$' || true
make -C "$src" -j"${JOBS:-$(nproc)}" > "$work/make.log" 2>&1 || { tail -40 "$work/make.log" >&2; exit 1; }
make -C "$src" install > /dev/null

mkdir -p "$prefix/licenses"
cp "$src/COPYING.LGPLv2.1" "$prefix/licenses/FFmpeg-COPYING.LGPLv2.1.txt"
cat > "$prefix/licenses/FFmpeg-SOURCES.txt" <<EOF
FFmpeg $FFMPEG_VERSION — LGPL 2.1 or later (no GPL, no nonfree component)
Sources: $FFMPEG_URL
SHA-256: $FFMPEG_SHA256
Target: $target
Configure: $(printf '%s ' "${args[@]}" | sed -e "s#$prefix#<prefix>#g" -e "s#${tc:-/nonexistent}/#<ndk>/#g")
Build script: light/ffmpeg/build.sh (LaserMediaPlayer fork, FEAT-030a2)
EOF
rm -rf "$work"
echo "$self" > "$stamp"
echo "FFmpeg $FFMPEG_VERSION ($target) installé : $prefix"
