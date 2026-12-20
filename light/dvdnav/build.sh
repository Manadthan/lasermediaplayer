#!/usr/bin/env bash
# LMP Light (FEAT-031a) — libdvdread 6.1.3 + libdvdnav 6.1.1 (GPLv2) pour les menus DVD natifs.
#
#   build.sh <android-arm64|host> <préfixe>
#
# Télécharge les archives officielles épinglées (SHA-256 vérifiés), compile en bibliothèques statiques PIC sans
# libdvdcss (ISO non chiffrés), et installe dans <préfixe> : include/, lib/libdvdread.a, lib/libdvdnav.a, licenses/.
# Cache hors Git : $LMP_DVDNAV_CACHE, sinon ~/.cache/lmplight-dvdnav.
set -euo pipefail

DVDREAD_VERSION=6.1.3
DVDREAD_URL="https://download.videolan.org/pub/videolan/libdvdread/$DVDREAD_VERSION/libdvdread-$DVDREAD_VERSION.tar.bz2"
DVDREAD_SHA256=ce35454997a208cbe50e91232f0e73fb1ac3471965813a13b8730a8f18a15369

DVDNAV_VERSION=6.1.1
DVDNAV_URL="https://download.videolan.org/pub/videolan/libdvdnav/$DVDNAV_VERSION/libdvdnav-$DVDNAV_VERSION.tar.bz2"
DVDNAV_SHA256=c191a7475947d323ff7680cf92c0fb1be8237701885f37656c64d04e98d18d48

NDK_VERSION=29.0.14206865
API=28

target="${1:?android-arm64|host}"
prefix="${2:?préfixe (dossier d installation)}"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
stamp="$prefix/.lmplight-dvdnav"
self="$(sha256sum "$here/build.sh" | cut -c1-64)"

if [ -f "$stamp" ] && [ "$(cat "$stamp")" = "$self" ]; then
  echo "libdvdread $DVDREAD_VERSION + libdvdnav $DVDNAV_VERSION ($target) déjà construits : $prefix"
  exit 0
fi

cache="$(dirname "$prefix")"
mkdir -p "$cache"

fetch_archive() {
  local url="$1" sha="$2" dest="$3"
  local ok=0
  if [ -f "$dest" ] && [ "$(sha256sum "$dest" | cut -c1-64)" = "$sha" ]; then ok=1; fi
  if [ "$ok" -eq 0 ]; then
    echo "Téléchargement de $url"
    curl -fsSL --retry 4 --retry-delay 5 -o "$dest.part" "$url"
    mv "$dest.part" "$dest"
  fi
  if [ "$(sha256sum "$dest" | cut -c1-64)" != "$sha" ]; then
    echo "SHA-256 inattendu pour $dest (attendu $sha)" >&2
    rm -f "$dest"
    exit 1
  fi
}

read_arc="$cache/libdvdread-$DVDREAD_VERSION.tar.bz2"
nav_arc="$cache/libdvdnav-$DVDNAV_VERSION.tar.bz2"
fetch_archive "$DVDREAD_URL" "$DVDREAD_SHA256" "$read_arc"
fetch_archive "$DVDNAV_URL" "$DVDNAV_SHA256" "$nav_arc"

cflags="-O2 -fPIC -ffunction-sections -fdata-sections"
host_flag=()
env_vars=()

case "$target" in
  android-arm64)
    ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:-/opt/android-sdk}/ndk/$NDK_VERSION}"
    tc="$ndk/toolchains/llvm/prebuilt/linux-x86_64"
    [ -x "$tc/bin/aarch64-linux-android$API-clang" ] || { echo "NDK $NDK_VERSION introuvable ($ndk)" >&2; exit 1; }
    host_flag=(--host=aarch64-linux-android)
    env_vars=(
      CC="$tc/bin/aarch64-linux-android$API-clang"
      AR="$tc/bin/llvm-ar"
      NM="$tc/bin/llvm-nm"
      RANLIB="$tc/bin/llvm-ranlib"
      STRIP="$tc/bin/llvm-strip"
      CFLAGS="$cflags"
      LDFLAGS="-Wl,--gc-sections"
    )
    ;;
  host)
    env_vars=(
      CFLAGS="$cflags"
    )
    ;;
  *) echo "cible inconnue : $target (android-arm64|host)" >&2; exit 2 ;;
esac

work="$prefix.build"
rm -rf "$work" "$prefix"
mkdir -p "$work" "$prefix"

tar -xjf "$read_arc" -C "$work"
tar -xjf "$nav_arc" -C "$work"

read_src="$work/libdvdread-$DVDREAD_VERSION"
nav_src="$work/libdvdnav-$DVDNAV_VERSION"

# libdvdread 6.1.3 sans libdvdcss : activer dvd_reader_stream_cb dans file_open/file_seek/file_read/file_close
python3 - "$read_src/src/dvd_input.c" <<'PY'
import sys
p = sys.argv[1]
s = open(p, "r", encoding="utf-8").read()

old_struct = """  /* dummy file input */
  int fd;
};"""
new_struct = """  /* dummy file input */
  int fd;
  dvd_reader_stream_cb *stream_cb;
};"""
assert old_struct in s, "struct dvd_input_s not found"
s = s.replace(old_struct, new_struct, 1)

old_open = """static dvd_input_t file_open(void *priv, dvd_logger_cb *logcb,
                             const char *target,
                             dvd_reader_stream_cb *stream_cb UNUSED)
{
  dvd_input_t dev;

  if(target == NULL)
    return NULL;
  /* Allocate the library structure */
  dev = dvd_input_New(priv, logcb);
  if(dev == NULL) {
    DVDReadLog(priv, logcb, DVD_LOGGER_LEVEL_ERROR,
               "Could not allocate memory.");
    return NULL;
  }"""
new_open = """static dvd_input_t file_open(void *priv, dvd_logger_cb *logcb,
                             const char *target,
                             dvd_reader_stream_cb *stream_cb)
{
  dvd_input_t dev;

  if(target == NULL && stream_cb == NULL)
    return NULL;
  /* Allocate the library structure */
  dev = dvd_input_New(priv, logcb);
  if(dev == NULL) {
    DVDReadLog(priv, logcb, DVD_LOGGER_LEVEL_ERROR,
               "Could not allocate memory.");
    return NULL;
  }
  if(stream_cb != NULL) {
    dev->fd = -1;
    dev->stream_cb = stream_cb;
    return dev;
  }"""
assert old_open in s, "file_open not found"
s = s.replace(old_open, new_open, 1)

old_seek = """static int file_seek(dvd_input_t dev, int blocks)
{
  off_t pos;

  pos = lseek(dev->fd, (off_t)blocks * (off_t)DVD_VIDEO_LB_LEN, SEEK_SET);"""
new_seek = """static int file_seek(dvd_input_t dev, int blocks)
{
  off_t pos;

  if(dev->stream_cb != NULL) {
    if(dev->stream_cb->pf_seek(dev->priv, (uint64_t)blocks * (uint64_t)DVD_VIDEO_LB_LEN) < 0)
      return -1;
    return blocks;
  }

  pos = lseek(dev->fd, (off_t)blocks * (off_t)DVD_VIDEO_LB_LEN, SEEK_SET);"""
assert old_seek in s, "file_seek not found"
s = s.replace(old_seek, new_seek, 1)

old_read = """static int file_read(dvd_input_t dev, void *buffer, int blocks,
\t\t     int flags UNUSED)
{
  size_t len, bytes;

  len = (size_t)blocks * DVD_VIDEO_LB_LEN;
  bytes = 0;

  while(len > 0) {
    ssize_t ret = read(dev->fd, ((char*)buffer) + bytes, len);"""
new_read = """static int file_read(dvd_input_t dev, void *buffer, int blocks,
\t\t     int flags UNUSED)
{
  size_t len, bytes;

  len = (size_t)blocks * DVD_VIDEO_LB_LEN;
  bytes = 0;

  if(dev->stream_cb != NULL) {
    while(len > 0) {
      int ret = dev->stream_cb->pf_read(dev->priv, ((char*)buffer) + bytes, (int)len);
      if(ret < 0) return ret;
      if(ret == 0) return (int)(bytes / DVD_VIDEO_LB_LEN);
      len -= (size_t)ret;
      bytes += (size_t)ret;
    }
    return blocks;
  }

  while(len > 0) {
    ssize_t ret = read(dev->fd, ((char*)buffer) + bytes, len);"""
assert old_read in s, "file_read not found"
s = s.replace(old_read, new_read, 1)

old_close = """static int file_close(dvd_input_t dev)
{
  int ret;

  ret = close(dev->fd);

  free(dev);

  return ret;
}"""
new_close = """static int file_close(dvd_input_t dev)
{
  int ret = 0;

  if(dev->stream_cb == NULL && dev->fd >= 0)
    ret = close(dev->fd);

  free(dev);

  return ret;
}"""
assert old_close in s, "file_close not found"
s = s.replace(old_close, new_close, 1)

open(p, "w", encoding="utf-8").write(s)
PY

echo "Build libdvdread $DVDREAD_VERSION ($target)..."
(
  cd "$read_src"
  env "${env_vars[@]}" ./configure \
    --prefix="$prefix" "${host_flag[@]}" \
    --enable-static --disable-shared --with-pic \
    --without-libdvdcss --disable-apidoc \
    > "$work/read-configure.log" 2>&1
) || { tail -40 "$work/read-configure.log" >&2; exit 1; }
make -C "$read_src" -j"${JOBS:-$(nproc)}" > "$work/read-make.log" 2>&1 || { tail -40 "$work/read-make.log" >&2; exit 1; }
make -C "$read_src" install > /dev/null

echo "Build libdvdnav $DVDNAV_VERSION ($target)..."
(
  cd "$nav_src"
  env "${env_vars[@]}" \
    PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig" \
    PKG_CONFIG_PATH="$prefix/lib/pkgconfig" \
    DVDREAD_CFLAGS="-I$prefix/include" \
    DVDREAD_LIBS="-L$prefix/lib -ldvdread" \
    ./configure \
    --prefix="$prefix" "${host_flag[@]}" \
    --enable-static --disable-shared --with-pic \
    --disable-apidoc \
    > "$work/nav-configure.log" 2>&1
) || { tail -40 "$work/nav-configure.log" >&2; exit 1; }
make -C "$nav_src" -j"${JOBS:-$(nproc)}" > "$work/nav-make.log" 2>&1 || { tail -40 "$work/nav-make.log" >&2; exit 1; }
make -C "$nav_src" install > /dev/null

mkdir -p "$prefix/licenses"
cp "$read_src/COPYING" "$prefix/licenses/libdvdread-COPYING.GPLv2.txt"
cp "$nav_src/COPYING" "$prefix/licenses/libdvdnav-COPYING.GPLv2.txt"
cat > "$prefix/licenses/DVDNAV-SOURCES.txt" <<EOF
libdvdread $DVDREAD_VERSION + libdvdnav $DVDNAV_VERSION — GPLv2 or later
libdvdread: $DVDREAD_URL (SHA-256: $DVDREAD_SHA256)
libdvdnav:  $DVDNAV_URL (SHA-256: $DVDNAV_SHA256)
Target: $target
Build script: light/dvdnav/build.sh (LaserMediaPlayer fork, FEAT-031a)
EOF

rm -rf "$work"
echo "$self" > "$stamp"
echo "libdvdread $DVDREAD_VERSION + libdvdnav $DVDNAV_VERSION ($target) installés : $prefix"
