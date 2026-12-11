#!/bin/sh
#
# Builds libaacs for Laser Media Player's build with libaacs in the APK
# (Gradle's -Plibaacs), and puts it where the app's build takes it:
#
#   app/libaacs/<abi>/libaacs.so
#
# Without that option, the app takes libaacs from the provider APK, and this
# script is not needed.
#
# libaacs is linked against the libgcrypt and libgpg-error of VLC's contribs,
# statically, their symbols hidden: one self-contained library per ABI. Run
# it after build-libvlc.sh has built the contribs of the same ABIs:
#
#   external/build-libaacs.sh [-a ABI]...
#
#   -a ABI   arm64, arm or x86_64; several -a for several, all three when
#            none is given
#
# libaacs's sources: the libaacs submodule beside this script, else the tree
# LIBAACS names - a checkout with the Android port (dirs_android.c). Needs
# ANDROID_NDK (r28 or r29), and flex and bison for libaacs's KEYDB.cfg parser.

set -e

HERE="$(cd "$(dirname "$0")"; pwd -P)"
ROOT="$(cd "$HERE/.."; pwd -P)"
VLC="$HERE/vlc"
LIBAACS="${LIBAACS:-$HERE/libaacs}"
OUT="$ROOT/app/libaacs"
# The build directories, out of libaacs's tree.
BUILD="$ROOT/build/libaacs"
# As VLC's contribs and libvlc.so.
ANDROID_API=21
# The page size an ELF's LOAD segments must be aligned to, for 16 KB page
# devices: libaacs's configure.ac links with it on Android.
PAGE=16384

ABIS=""
while [ $# -gt 0 ]; do
    case $1 in
        -a)
            ABIS="$ABIS $2"
            shift
            ;;
        -h|--help)
            sed -n '2,22p' "$0" | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        *)
            echo "Unknown argument: $1 (see --help)" >&2
            exit 1
            ;;
    esac
    shift
done
[ -n "$ABIS" ] || ABIS="arm64 arm x86_64"

if [ -z "$ANDROID_NDK" ]; then
    echo "Please set ANDROID_NDK to the NDK's path (r28 or r29)." >&2
    exit 1
fi
if [ ! -f "$LIBAACS/configure.ac" ]; then
    echo "No libaacs sources in $LIBAACS: git submodule update --init," >&2
    echo "or set LIBAACS to a libaacs checkout." >&2
    exit 1
fi
if [ ! -f "$LIBAACS/src/file/dirs_android.c" ]; then
    echo "$LIBAACS has no Android port (src/file/dirs_android.c)." >&2
    exit 1
fi

case $(uname | tr '[:upper:]' '[:lower:]') in
    linux*)  host_tag="linux" ;;
    darwin*) host_tag="darwin" ;;
    *)       echo "host OS not handled" >&2; exit 1 ;;
esac
TOOLCHAIN="$ANDROID_NDK/toolchains/llvm/prebuilt/$host_tag-x86_64/bin"
# VLC's own build tools first, if build-libvlc.sh built them: autotools and
# the like, as for the contribs.
export PATH="$VLC/extras/tools/build/bin:$TOOLCHAIN:$PATH"

# A git checkout has no configure yet.
if [ ! -f "$LIBAACS/configure" ]; then
    (cd "$LIBAACS" && ./bootstrap)
fi

start=$(date +%s)

for abi in $ABIS; do
    case $abi in
        arm64)
            android_abi=arm64-v8a
            tuple=aarch64-linux-android
            clang=aarch64-linux-android
            ;;
        arm)
            android_abi=armeabi-v7a
            tuple=arm-linux-androideabi
            clang=armv7a-linux-androideabi
            ;;
        x86_64)
            android_abi=x86_64
            tuple=x86_64-linux-android
            clang=x86_64-linux-android
            ;;
        *)
            echo "Unknown ABI: $abi (arm64, arm or x86_64)" >&2
            exit 1
            ;;
    esac

    # Where build-libvlc.sh installs the contribs of this ABI.
    contrib="$VLC/contrib/$tuple"
    if [ ! -f "$contrib/lib/libgcrypt.a" ] || [ ! -f "$contrib/lib/libgpg-error.a" ]; then
        echo "No libgcrypt or libgpg-error in $contrib: run build-libvlc.sh -a $abi first." >&2
        exit 1
    fi

    # Configured anew every time: a few seconds, and nothing left over from
    # another libaacs or another NDK.
    dir="$BUILD/$android_abi"
    rm -rf "$dir"
    mkdir -p "$dir"
    (
        cd "$dir"
        export CC="$clang$ANDROID_API-clang"
        export AR=llvm-ar RANLIB=llvm-ranlib NM=llvm-nm STRIP=llvm-strip
        # The contribs' .pc files only, static: libgcrypt brings
        # libgpg-error.
        export PKG_CONFIG_LIBDIR="$contrib/lib/pkgconfig"
        export PKG_CONFIG_PATH= PKG_CONFIG_SYSROOT_DIR=
        export PKG_CONFIG="pkg-config --static"
        "$LIBAACS/configure" --host="$tuple" --prefix=/ \
            --disable-static --enable-shared \
            --with-libgcrypt-prefix="$contrib" \
            CFLAGS="-O2 -fPIC" \
            LDFLAGS="-L$contrib/lib -Wl,--exclude-libs,ALL"
        # The library alone, not libaacs's tools.
        make -j"$(nproc 2>/dev/null || echo 4)" libaacs.la
    )

    # libtool leaves one unversioned libaacs.so on an Android host.
    so="$dir/.libs/libaacs.so"
    if [ ! -f "$so" ]; then
        echo "No libaacs.so in $dir/.libs" >&2
        exit 1
    fi
    mkdir -p "$OUT/$android_abi"
    llvm-strip --strip-unneeded "$so" -o "$OUT/$android_abi/libaacs.so"

    # A LOAD segment aligned to less than 16 KB would not load on a 16 KB
    # page device, and nothing else would tell.
    for align in $(llvm-readelf -lW "$OUT/$android_abi/libaacs.so" |
                   awk '$1 == "LOAD" { print $NF }'); do
        if [ "$((align))" -lt "$PAGE" ]; then
            echo "$android_abi: LOAD segment aligned to $align, not $PAGE" >&2
            exit 1
        fi
    done
    # Self-contained: libc, libdl and liblog only, no libgcrypt.so.
    if llvm-readelf -d "$OUT/$android_abi/libaacs.so" | grep NEEDED | grep -q 'gcrypt\|gpg-error'; then
        echo "$android_abi: libaacs.so needs a shared libgcrypt or libgpg-error" >&2
        exit 1
    fi
    echo "$android_abi: $OUT/$android_abi/libaacs.so"
done

end=$(date +%s)
echo "libaacs built for:$ABIS, in $((end - start)) s"
