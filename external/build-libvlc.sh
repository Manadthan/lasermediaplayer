#!/bin/sh
#
# Builds libVLC for Laser Media Player from the two submodules beside this
# script - libvlcjni and vlc, on their laser-media-player branches - and puts
# what the app needs where its build takes it:
#
#   app/libs/libvlc-release.aar        libVLC, its JNI and Java parts
#   app/src/main/assets/bdj/*.jar      libbluray's BD-J classes
#
# Run from anywhere, after "git submodule update --init":
#
#   external/build-libvlc.sh [-a ABI]... [--rebuild CONTRIB]...
#
#   -a ABI             arm64, arm or x86_64; several -a for several, all three
#                      when none is given - a quick build of one for testing
#                      still replaces the AAR, with that ABI only
#   --rebuild CONTRIB  a contrib to build again from its sources although it
#                      was built already - laser, dvdread, bluray, as named in
#                      vlc/contrib/src - several --rebuild for several
#
# Needs ANDROID_NDK (r28 or r29) and, for Gradle and libbluray's jars, a JDK -
# JAVA_HOME, or java in the PATH - and the Android SDK the app builds with:
# ANDROID_HOME, else the app's local.properties' sdk.dir. GRADLE, if set, is
# the Gradle command to build the AAR with - F-Droid's own - instead of the
# app's wrapper.

set -e

HERE="$(cd "$(dirname "$0")"; pwd -P)"
ROOT="$(cd "$HERE/.."; pwd -P)"
LIBVLCJNI="$HERE/libvlcjni"
VLC="$HERE/vlc"

ABIS=""
REBUILD=""
while [ $# -gt 0 ]; do
    case $1 in
        -a)
            ABIS="$ABIS $2"
            shift
            ;;
        --rebuild)
            REBUILD="$REBUILD $2"
            shift
            ;;
        -h|--help)
            sed -n '2,25p' "$0" | sed 's/^# \{0,1\}//'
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
if [ ! -f "$VLC/src/libvlc.h" ] || [ ! -d "$LIBVLCJNI/buildsystem" ]; then
    echo "The submodules are missing: git submodule update --init" >&2
    exit 1
fi
export ANDROID_NDK
export PKG_CONFIG_IGNORE_CONFLICTS=1

# The SDK for libvlcjni's Gradle project, which has no local.properties of
# its own: the app's, unless the environment names one.
if [ -z "$ANDROID_HOME" ] && [ -z "$ANDROID_SDK_ROOT" ] &&
   [ -f "$ROOT/local.properties" ]; then
    ANDROID_HOME=$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | tail -1)
    [ -n "$ANDROID_HOME" ] && export ANDROID_HOME
fi
if [ -z "$ANDROID_HOME" ] && [ -z "$ANDROID_SDK_ROOT" ]; then
    echo "Please set ANDROID_HOME to the Android SDK's path." >&2
    exit 1
fi

start=$(date +%s)

# The contribs' directory of an ABI, as build-libvlc.sh names it.
contrib_dir()
{
    case $1 in
        arm64)  echo "$VLC/contrib/contrib-android-aarch64-linux-android" ;;
        arm)    echo "$VLC/contrib/contrib-android-arm-linux-androideabi" ;;
        x86_64) echo "$VLC/contrib/contrib-android-x86_64-linux-android" ;;
        *)      echo "Unknown ABI: $1 (arm64, arm or x86_64)" >&2; exit 1 ;;
    esac
}

for abi in $ABIS; do
    dir=$(contrib_dir "$abi")

    # A contrib built already is built again only when asked: its build
    # directory and its stamp removed.
    for contrib in $REBUILD; do
        rm -rf "$dir/$contrib" "$dir/.$contrib"
    done

    # Run from the vlc checkout: libvlcjni's scripts take the current
    # directory for VLC's sources when it holds them.
    (cd "$VLC" && "$LIBVLCJNI/buildsystem/compile-libvlc.sh" -a "$abi" --release)
done

# The AAR, by libvlcjni's own Gradle project, with the app's Gradle wrapper
# or the command GRADLE names.
# Its output directory emptied first: the AAR is then the one file in it,
# whatever name the variant gives it.
rm -rf "$LIBVLCJNI/libvlc/build/outputs/aar"
"${GRADLE:-$ROOT/gradlew}" -p "$LIBVLCJNI" :libvlc:assembleRelease
set -- "$LIBVLCJNI/libvlc/build/outputs/aar/"*.aar
if [ ! -f "$1" ]; then
    echo "No AAR in $LIBVLCJNI/libvlc/build/outputs/aar" >&2
    exit 1
fi
mkdir -p "$ROOT/app/libs"
cp "$1" "$ROOT/app/libs/libvlc-release.aar"

# libbluray's BD-J classes: the same for every ABI, taken from the first.
first=$(echo $ABIS | cut -d' ' -f1)
jars="$(contrib_dir "$first")/bluray/vlc_build/src/libbluray/bdj"
mkdir -p "$ROOT/app/src/main/assets/bdj"
rm -f "$ROOT/app/src/main/assets/bdj/"*.jar
cp "$jars/"*.jar "$ROOT/app/src/main/assets/bdj/"

end=$(date +%s)
echo "libVLC built for:$ABIS, in $((end - start)) s"
