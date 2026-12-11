[![Release](https://img.shields.io/github/v/release/liblaser/LaserMediaPlayer)](https://github.com/liblaser/LaserMediaPlayer/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/liblaser/LaserMediaPlayer/total)](https://github.com/liblaser/LaserMediaPlayer/releases)
<img src="https://img.shields.io/badge/Android-6.0%2B-3DDC84?logo=android&logoColor=white" />

# Laser Media Player

Plays audio CDs, Video CDs, DVD-Video, DVD-Audio and Blu-ray discs, and the
files of burned data discs, from a USB optical drive, on unrooted Android (6.0
or later) phones, boxes and Android TV, through libVLC 4 and liblaser.

> **Legal notice:** Laser Media Player is meant to play physical discs **you own**. 
> Handling copy-protected discs (CSS / AACS) may be restricted by law where you live, 
> please check them before using this application.
> If you want to watch commercial Blu-ray discs, you must provide your own decryption
> keys files since they are not provided by this project.

## Screenshots
<table>
  <tr>
    <td><img src="https://i.postimg.cc/p2zYsRNp/Screenshot-20261106-213903.png" alt="cdda detection" width="400" /></td>
    <td><img src="https://i.postimg.cc/pWvQ74xx/Screenshot-20261106-213921.png" alt="cdda playback" width="400" /></td>
  </tr>
  <tr>
    <td><img src="https://i.postimg.cc/B45p02Mt/Screenshot-20261106-220835.png" alt="blu-ray detection" width="400" /></td>
    <td><img src="https://i.postimg.cc/HYm0KRHW/Screenshot-20261106-214500.png" alt="blu-ray playback" width="400" /></td>
  </tr>
</table>

## User's manual

### Playing a disc

**Plug the drive in.** Connect a USB CD, DVD or Blu-ray drive - on a phone,
through an OTG adapter - and grant the USB permission Android asks for. The
disc in it is identified, which takes a few seconds, more for a Blu-ray, then
the disc screen shows its title and controls to play it.

**Blu-rays.** A commercial Blu-ray is protected by AACS and needs:

- the libaacs provider app (`org.libaacs.provider`), installed separately
  (see *Building*) but also included in the "libaacs" release flavor;
- libaacs's key file, `KEYDB.cfg`, which the app asks for the first time a
  protected disc plays: choose the file, or a zip archive holding it. A newer
  one is loaded from *Options › Playback*.

Neither is provided by this project. Please check your local laws before
installing libaacs.

### Troubleshooting

**If nothing happens when you plug the drive in** - no permission dialog, no
disc - the usual cause is power. An optical drive draws more than most phones
and TV boxes supply over USB: use a powered USB hub, a Y-cable with its own
supply, or the drive's own power input if it has one.

**If a disc stutters,** suspect the power again first: an underpowered drive
silently retries its reads.

**If a disc does not play properly** - no picture, a frozen, garbled or
stuttering picture, playback stopping with an error - try turning off
hardware decoding for that kind of disc, in *Options › Playback*. Some
devices' decoders handle the video of a Video CD, a DVD or a Blu-ray badly;
the app then decodes it itself, at the cost of more battery and CPU.

**"Disc not identified"** means the drive did not answer in time. Retry, take
the disc out and put it back, or unplug the drive and plug it in again.

**"This Blu-ray could not be decrypted"** means the key file has no key for
that disc: load a newer `KEYDB.cfg` in *Options › Playback*.

**To report a problem,** please include the log, ideally after replicating
the issue with the debug APK. I recommend Logcat Extreme for log collection:
https://play.google.com/store/apps/details?id=scd.lcex

## Building

libVLC comes from two submodules, on their `laser-media-player` branches:
`external/libvlcjni` and `external/vlc` (VLC 4 with the laser module,
liblaser and the disc libraries). Clone with them:

```
git clone --recurse-submodules https://github.com/liblaser/LaserMediaPlayer.git
```

or, in a clone made without them, `git submodule update --init`.

**Requirements:** Linux, the Android SDK and NDK r28 or r29, a JDK, and the
tools VLC's contribs build with - among them autoconf, automake, autopoint,
libtool, gettext, pkg-config, cmake, meson, ninja, nasm, ant, bison, flex,
gperf, ragel and python3.

1. Build libVLC for the three ABIs the app ships (arm64-v8a, armeabi-v7a,
   x86_64):

   ```
   export ANDROID_NDK=/path/to/ndk
   external/build-libvlc.sh
   ```

   It puts the libVLC AAR in `app/libs/libvlc-release.aar` and libbluray's
   BD-J jars, for the Blu-ray menus, in `app/src/main/assets/bdj/`. The
   Android SDK is taken from `ANDROID_HOME`, else from `local.properties`.
   The first build downloads the contribs' sources and takes a long while;
   the next ones only build what changed. `-a arm64` builds one ABI, for
   testing; `--rebuild laser` builds a contrib again from its sources after
   changing it. `external/build-libvlc.sh --help` lists the options.
2. Open the project in Android Studio, or run `./gradlew assembleDebug`.

A release build, `./gradlew assembleRelease`, is signed with the key that
`keystore.properties`, at the project's root and not in git, names
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); without it, the APK
comes out unsigned. `-Pfdroid` makes F-Droid's build: the same app, without
its own check for new releases.

The libaacs provider APK (`org.libaacs.provider`) can be built from this
branch: https://code.videolan.org/Pierrebog/libaacs/-/tree/org-libaacs-provider

## Layout

```
app/src/main/java/io/github/pierrebog/lasermediaplayer/
  LaserApp.kt              process-wide objects
  MainActivity.kt          the home, player and options screens, switched
                           on state
  disc/Disc.kt             disc model, row MRLs, track lists from laser.c,
                           a data disc's entries
  disc/Companions.kt       the subtitle and audio files beside a video file
  disc/Album.kt            an album's names, from CD-Text or MusicBrainz
  disc/MusicBrainz.kt      MusicBrainz and Cover Art Archive lookups
  disc/Film.kt             the film on a video disc, from TMDB
  disc/ExtraRoots.kt       Let's Encrypt roots for Android before 7.1.1
  drive/UsbDrives.kt       candidate drives (sysfs), USB permission
  drive/DriveRepository.kt drives and their discs, classification passes,
                           following the discs
  drive/DriveConnections.kt  each drive's one connection
  drive/LaserDrive.kt      liblaser's media events, tray lock and eject
  vlc/VlcEngine.kt         the LibVLC instance and its options
  vlc/DiscClassifier.kt    browse of laser-dir://<fd>, and of a data disc's
                           folders
  vlc/AlbumLookup.kt       names an audio CD or a DVD-Audio
  vlc/NativeEnvironment.kt libdvdcss, libdvdread, libaacs and BD-J
                           environment
  vlc/BdjRuntime.kt        libbluray's BD-J jars, copied from the assets
  settings/                the options and the default track languages
  storage/AacsKeys.kt      libaacs's key file, copied from the user's choice
  resume/ResumeStore.kt    resume points and track choices, per disc - none
                           for a data disc
  ui/home/                 disc screen, data disc screen, states, track
                           sheets
  ui/player/               audio and video players, their libVLC calls
  ui/player/PlayOrder.kt   shuffle and repeat on the audio screen
  ui/player/PlaybackSession.kt  the Media3 session: media keys, Bluetooth
  ui/player/DisplayRate.kt the display's refresh rate during a video
  ui/options/              options, about and credits screens
```

## Flow

1. A drive is plugged: `DriveRepository` asks for the USB permission, opens
   the drive's connection - kept until it is unplugged - and
   `DiscClassifier` browses `laser-dir://<fd>`. laser.c returns one item per
   way of playing the disc, with its title and, for a video disc, its audio
   and subtitle tracks as extra metadata.
2. While the app is shown, each drive is polled every 1.5 s for what
   happened to its disc (`LaserDrive.poll`): a disc put in is classified, one
   taken out leaves "no disc".
3. The disc screen shows the title, the resume point and the tracks, and one
   button per way of playing it. A data disc's screen shows its folders,
   each browsed as `laser-dir://<fd>/<path>` when first opened.
4. Play: `PlayerController` puts the connection's descriptor in the row's
   MRL - a data disc's file's, `laser://<fd>/<path>`, with the files beside a
   video as slaves - and plays it, the tray locked, a media session open. The
   eject button stops playback and opens the tray. On exit, it saves the resume
   point, stops libVLC, and unlocks the tray once libVLC has stopped.

## License

GPL version 2 or later: see `COPYING`. The APK also carries libVLC and the
libraries linked into it, and AndroidX (Media3 included), Guava and Kotlin's
(Apache 2.0); Options › About lists them with their licences.

For the Blu-ray menus, the APK carries a dexer, AOSP's dx 1.16 (Apache 2.0),
as kept for libbluray at https://github.com/liblaser/bdj-dx.
