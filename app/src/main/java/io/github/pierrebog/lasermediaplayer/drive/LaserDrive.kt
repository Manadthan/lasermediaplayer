package io.github.pierrebog.lasermediaplayer.drive

/**
 * The drive itself, through liblaser: what happened to its disc, its tray.
 *
 * The functions are in libvlc.so (libvlcjni's laser-jni.c), beside the
 * liblaser the laser access module uses: they share its registry of drives,
 * so the descriptor here is the same token classification and playback use.
 *
 * Every call blocks on USB commands - up to seconds on a drive that stops
 * answering, and [acquire] waits for the drive to be ready: never on the
 * main thread.
 */
object LaserDrive {

    init {
        /* Loaded by LibVLC already; again here, so that the order of first
         * use does not matter. */
        System.loadLibrary("vlc")
    }

    enum class Event { NONE, EJECT_REQUEST, NEW, REMOVED }

    /** Whether a disc is in. [UNKNOWN] from most drives: their events are
     * what to act on (see laser_medium_t). */
    enum class Medium { UNKNOWN, ABSENT, PRESENT }

    data class MediaStatus(val event: Event, val trayOpen: Boolean, val medium: Medium)

    /** How [claim] went. */
    enum class Claim {
        /** Claimed: to be paired with [release]. */
        OK,
        /** No optical drive - a card reader, a USB key: the device's own
         * answer, the same at every claim (LASER_ERR_NOT_OPTICAL). */
        NOT_OPTICAL,
        /** Not set up: a drive not answering, among others. */
        FAILED,
    }

    /**
     * A claim on [fd], which keeps the drive set up between [poll]s - else
     * each would set it up again. Paired with [release] when [Claim.OK].
     */
    fun claim(fd: Int): Claim = when (nativeAcquire(fd)) {
        0 -> Claim.OK
        LASER_ERR_NOT_OPTICAL -> Claim.NOT_OPTICAL
        else -> Claim.FAILED
    }

    /** [claim], whatever the reason it failed. */
    fun acquire(fd: Int): Boolean = claim(fd) == Claim.OK

    fun release(fd: Int) = nativeRelease(fd)

    /** What happened to the disc since the last poll, or null if the drive
     * did not answer. */
    fun poll(fd: Int): MediaStatus? {
        val packed = nativePoll(fd)
        if (packed < 0) return null
        return MediaStatus(
            event = Event.entries.getOrElse(packed and 0x0f) { Event.NONE },
            trayOpen = (packed and 0x10) != 0,
            medium = Medium.entries.getOrElse((packed shr 5) and 0x03) { Medium.UNKNOWN },
        )
    }

    /**
     * How many blocks of the disc in the drive have been found not to read,
     * since it was put in (laser_unreadable_total()): a count liblaser keeps,
     * answered at once, while the drive is busy reading too - when [poll]
     * gets no answer. 0 if [fd] is not claimed.
     */
    fun unreadable(fd: Int): Int = nativeUnreadable(fd)

    /**
     * Whether the drive answers ready now (laser_unit_ready()): one command,
     * no wait - for a drive whose classification found it silent, still
     * waking. False when it is not ready, busy, or answers nothing. [fd]
     * must be claimed.
     */
    fun unitReady(fd: Int): Boolean = nativeUnitReady(fd) == 1

    /**
     * Starts the disc if the drive has read nothing for 20 seconds
     * (laser_wake()): what the next read would do first, done before it.
     * Blocks while the disc spins up - seconds on a drive that went to
     * sleep. Not on the main thread. True if it had to start the disc.
     */
    fun wake(fd: Int): Boolean = nativeWake(fd) == 1

    /** Locks the tray, its button then only asking ([Event.EJECT_REQUEST]),
     * or unlocks it. */
    fun lock(fd: Int, locked: Boolean): Boolean = nativeLock(fd, locked) == 0

    /** Opens the tray; it must be unlocked. */
    fun eject(fd: Int): Boolean = nativeEject(fd) == 0

    /* laser.h's laser_status_t. */
    private const val LASER_ERR_NOT_OPTICAL = -11

    @JvmStatic private external fun nativeAcquire(fd: Int): Int
    @JvmStatic private external fun nativeRelease(fd: Int)
    @JvmStatic private external fun nativePoll(fd: Int): Int
    @JvmStatic private external fun nativeUnreadable(fd: Int): Int
    @JvmStatic private external fun nativeUnitReady(fd: Int): Int
    @JvmStatic private external fun nativeWake(fd: Int): Int
    @JvmStatic private external fun nativeLock(fd: Int, locked: Boolean): Int
    @JvmStatic private external fun nativeEject(fd: Int): Int
}
