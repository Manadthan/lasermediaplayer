package io.github.pierrebog.lasermediaplayer.vlc

import android.content.Context
import android.content.pm.PackageManager
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import io.github.pierrebog.lasermediaplayer.BuildConfig
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import io.github.pierrebog.lasermediaplayer.storage.AacsKeys
import java.io.File

/**
 * Sets the environment variables libdvdcss, libdvdread and libbluray read.
 *
 * Called once, from LaserApp.onCreate(), before the LibVLC instance exists:
 * setenv(3) is not safe against a concurrent getenv(3), and libVLC's threads
 * may call getenv() at any time. A libaacs provider installed while the app
 * runs is therefore only seen at the next start.
 */
object NativeEnvironment {

    /** The libaacs provider was found at start, or the app carries libaacs
     * (BuildConfig.LIBAACS_BUNDLED): AACS discs can play. */
    var libaacsInstalled = false
        private set

    /** The package whose APK carries libaacs. The manifest names it in a
     * <queries> element, or it is reported missing on API 30 and later. */
    private const val LIBAACS_PACKAGE = "org.libaacs.provider"

    /** The libaacs provider is installed now - perhaps since the start, and
     * then only used at the next one. Always true when the app carries
     * libaacs itself: no provider is needed then. */
    fun libaacsProviderInstalled(context: Context): Boolean =
        BuildConfig.LIBAACS_BUNDLED || libaacsApk(context) != null

    /** The provider's APK, or null if it is not installed. */
    private fun libaacsApk(context: Context): String? = try {
        context.packageManager.getApplicationInfo(LIBAACS_PACKAGE, 0).sourceDir
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** The app carries libbluray's BD-J jars, to be copied by
     * [BdjRuntime.install]. */
    var bdjBundled = false
        private set

    fun configure(context: Context) {
        configureLibdvdcss(context)
        configureLibaacs(context)
        configureBdj(context)
        configureFontconfig(context)
    }

    /**
     * This process's ABI, read from its native library directory:
     * Build.SUPPORTED_ABIS would be wrong for a 32-bit app on a 64-bit
     * device.
     */
    private fun processAbi(context: Context): String? =
        when (val dir = File(context.applicationInfo.nativeLibraryDir).name) {
            "arm64" -> "arm64-v8a"
            "arm" -> "armeabi-v7a"
            "x86_64" -> "x86_64"
            "x86" -> "x86"
            else -> {
                Log.w(LASER_TAG, "unknown native library directory \"$dir\"")
                null
            }
        }

    /**
     * DVDCSS_CACHE: libdvdcss's default under $HOME cannot be created here,
     * and without a cache every playback pays its key retrieval again.
     *
     * DVDREAD_NOKEYS: skips libdvdread's initAllCSSKeys(), which opens every
     * VOB at startup - seconds of seeking. Keys are then asked for on demand.
     *
     * DVDCSS_VERBOSE=2 in debug builds: errors and debug messages - how
     * libdvdcss authenticates and which sectors it reads, logged by VLC.
     */
    private fun configureLibdvdcss(context: Context) {
        val cache = File(context.cacheDir, "dvdcss")
        if (cache.isDirectory || cache.mkdirs())
            Os.setenv("DVDCSS_CACHE", cache.absolutePath, true)
        else
            Log.w(LASER_TAG, "could not create ${cache.absolutePath}, " +
                    "libdvdcss will retrieve CSS keys on every playback")

        Os.setenv("DVDREAD_NOKEYS", "1", true)

        if (BuildConfig.DEBUG)
            Os.setenv("DVDCSS_VERBOSE", "2", true)
    }

    /**
     * Points libbluray at libaacs - the app's own, when it carries one, else
     * the provider APK's - and at libaacs's cache and keys.
     */
    private fun configureLibaacs(context: Context) {
        val path = (if (BuildConfig.LIBAACS_BUNDLED) bundledLibaacs(context)
                    else providerLibaacs(context)) ?: return

        Os.setenv("LIBAACS_PATH", path, true)
        libaacsInstalled = true
        Os.setenv("XDG_CACHE_HOME", context.cacheDir.absolutePath, true)

        /* KEYDB.cfg: the copy AacsKeys keeps in the private files. */
        Os.setenv("AACS_HOME", AacsKeys.home(context).absolutePath, true)
    }

    /**
     * The libaacs carried by the provider APK, mapped straight out of it by
     * the linker ("apk!/lib/<abi>/libaacs", API 23+), for this process's
     * ABI. libbluray appends ".so.0" itself. Null if there is none.
     */
    private fun providerLibaacs(context: Context): String? {
        val apk = libaacsApk(context) ?: run {
            Log.d(LASER_TAG, "$LIBAACS_PACKAGE not installed, AACS discs will not play")
            return null
        }

        val abi = processAbi(context) ?: run {
            Log.w(LASER_TAG, "cannot pick a libaacs for this ABI")
            return null
        }
        return "$apk!/lib/$abi/libaacs"
    }

    /**
     * The app's own libaacs, extracted on install into its native library
     * directory as libaacs.so: the package manager extracts nothing else
     * than lib*.so, while libbluray appends ".so.0" to LIBAACS_PATH. A link
     * of that name, in the app's files, points at it - made again at every
     * start, as the directory changes with each update. The linker follows
     * it to the native library directory, where the app's libraries load
     * from. Null if the library or the link is missing.
     */
    private fun bundledLibaacs(context: Context): String? {
        val lib = File(context.applicationInfo.nativeLibraryDir, "libaacs.so")
        if (!lib.isFile) {
            Log.w(LASER_TAG, "no $lib, AACS discs will not play")
            return null
        }
        val dir = File(context.filesDir, "libaacs")
        val link = File(dir, "libaacs.so.0")
        return try {
            dir.mkdirs()
            link.delete()
            Os.symlink(lib.absolutePath, link.absolutePath)
            File(dir, "libaacs").absolutePath
        } catch (e: ErrnoException) {
            Log.w(LASER_TAG, "cannot link $link to $lib, AACS discs will not play", e)
            null
        }
    }

    /**
     * Points libbluray at its BD-J jars, if the app carries them (LIBBLURAY_CP,
     * a folder: the trailing separator matters), and at the Xlets' storage.
     * Set even before BdjRuntime has copied them: libbluray then finds no jar
     * and plays without menus.
     *
     * BD-J runs in the app's own ART, which libVLC gives libbluray, from
     * three dex jars - libbluray's two and its dexer, which it looks for in
     * the same folder. ART's java.io.tmpdir is the app's cache, where
     * libbluray unpacks the disc's JARs and keeps their classes converted to
     * dex.
     *
     * In debug builds, more of libbluray's messages - its own and the BD-J
     * stack's, which org.videolan.Logger passes to it, the Xlets' System.out
     * and System.err included: VLC's bluray module logs them, as debug
     * messages, while it has a disc open. BD_DEBUG_MASK: BD-J, critical, the
     * player's own (titles, playlists, registers) and navigation - DBG_BDJ |
     * DBG_CRIT | DBG_BLURAY | DBG_NAV. Read by libbluray at its first
     * message; the module's bluray-debug-mask option, left at 0, does not
     * override it.
     */
    private fun configureBdj(context: Context) {
        if (!BdjRuntime.bundled(context)) return
        bdjBundled = true

        val persistent = File(context.filesDir, "bluray/persistent")
        val cache = File(context.cacheDir, "bluray")
        persistent.mkdirs()
        cache.mkdirs()

        Os.setenv("LIBBLURAY_CP", BdjRuntime.jarDir(context).absolutePath + "/", true)
        Os.setenv("LIBBLURAY_PERSISTENT_ROOT", persistent.absolutePath + "/", true)
        Os.setenv("LIBBLURAY_CACHE_ROOT", cache.absolutePath + "/", true)

        if (BuildConfig.DEBUG) {
            Os.setenv("BD_DEBUG_MASK", "0x2940", true)
        }
    }

    /**
     * FONTCONFIG_FILE: the fontconfig in libvlc.so - used by libbluray to
     * match BD-J fonts, and by VLC's subtitle renderer - finds no
     * configuration on Android, and then matches every font to whatever file
     * it finds first. This one points it at the system fonts, with its cache
     * in the app's own: the first scan takes a moment, the next ones none.
     * Rewritten at every start, so that it follows the app's folders.
     */
    private fun configureFontconfig(context: Context) {
        val cache = File(context.cacheDir, "fontconfig")
        val conf = File(context.filesDir, "fonts.conf")
        try {
            cache.mkdirs()
            conf.writeText("""
                |<?xml version="1.0"?>
                |<!DOCTYPE fontconfig SYSTEM "fonts.dtd">
                |<fontconfig>
                |  <dir>/system/fonts</dir>
                |  <dir>/product/fonts</dir>
                |  <cachedir>${cache.absolutePath}</cachedir>
                |  <!-- Rules apply in order: names first onto the generic
                |       families, then those onto Android's fonts. -->
                |  <!-- The Windows fonts BD-J's own fonts are named after
                |       (libbluray asks for these). -->
                |  <alias><family>Arial</family><default><family>sans-serif</family></default></alias>
                |  <alias><family>Times New Roman</family><default><family>serif</family></default></alias>
                |  <alias><family>Courier New</family><default><family>monospace</family></default></alias>
                |  <!-- Any other name: Android's sans-serif, not whatever file
                |       comes first. -->
                |  <match target="pattern">
                |    <edit name="family" mode="append_last"><string>sans-serif</string></edit>
                |  </match>
                |  <alias><family>sans-serif</family>
                |    <prefer><family>Roboto</family><family>Droid Sans</family></prefer></alias>
                |  <alias><family>serif</family>
                |    <prefer><family>Noto Serif</family><family>Droid Serif</family></prefer></alias>
                |  <alias><family>monospace</family>
                |    <prefer><family>Droid Sans Mono</family><family>Cutive Mono</family></prefer></alias>
                |</fontconfig>
                |""".trimMargin())
        } catch (e: java.io.IOException) {
            Log.w(LASER_TAG, "could not write $conf", e)
            return
        }
        Os.setenv("FONTCONFIG_FILE", conf.absolutePath, true)
    }
}
