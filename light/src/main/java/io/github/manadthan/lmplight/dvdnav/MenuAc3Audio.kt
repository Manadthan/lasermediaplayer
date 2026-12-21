package io.github.manadthan.lmplight.dvdnav

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * FEAT-031b — décodeur audio AC-3 léger pour les menus DVD et les bonus, via MediaCodec (`OMX.dolby.ac3.decoder` sur
 * Tab S3) → [AudioTrack] sur son propre fil dédié (non bloquant pour le fil vidéo/cadencement `LmpLight-dvdmenu`).
 * Libéré immédiatement à la fermeture de la session menu (0 impact sur `EpisodePlayer`).
 */
class MenuAc3Audio : AutoCloseable {
    private val queue = ArrayBlockingQueue<ByteArray>(96) // ~3 s de trames AC-3 de 32 ms
    private val closed = AtomicBoolean(false)
    private var worker: Thread? = null
    private var codec: MediaCodec? = null
    private var track: AudioTrack? = null
    private var failed = false
    private val info = MediaCodec.BufferInfo()

    /** Enfile une trame AC-3 sans jamais bloquer le fil de décodage vidéo du menu. */
    fun feed(ac3Frame: ByteArray) {
        if (closed.get() || failed || ac3Frame.isEmpty()) return
        ensureWorker()
        if (!queue.offer(ac3Frame)) {
            queue.poll()
            queue.offer(ac3Frame)
        }
    }

    @Synchronized
    private fun ensureWorker() {
        if (worker != null || closed.get()) return
        worker = Thread({ runAudioLoop() }, "LmpLight-dvdmenu-ac3").apply {
            isDaemon = true
            start()
        }
    }

    private fun runAudioLoop() {
        try {
            while (!closed.get() && !failed) {
                val frame = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                decodeFrame(frame)
            }
        } catch (_: InterruptedException) {
            // arrêt normal
        } finally {
            releaseResources()
        }
    }

    private fun decodeFrame(ac3Frame: ByteArray) {
        val c = ensureCodec() ?: return
        runCatching {
            val inIdx = c.dequeueInputBuffer(5_000)
            if (inIdx >= 0) {
                val ib: ByteBuffer? = c.getInputBuffer(inIdx)
                ib?.clear()
                ib?.put(ac3Frame, 0, minOf(ac3Frame.size, ib.capacity()))
                c.queueInputBuffer(inIdx, 0, ac3Frame.size, 0L, 0)
            }
            while (!closed.get()) {
                val outIdx = c.dequeueOutputBuffer(info, 0)
                when {
                    outIdx >= 0 -> {
                        val ob = c.getOutputBuffer(outIdx)
                        if (ob != null && info.size > 0) {
                            val pcm = ByteArray(info.size)
                            ob.position(info.offset)
                            ob.get(pcm)
                            ensureTrack(c.outputFormat)?.write(pcm, 0, pcm.size)
                        }
                        c.releaseOutputBuffer(outIdx, false)
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        ensureTrack(c.outputFormat)
                    }
                    else -> break
                }
            }
        }.onFailure {
            failed = true
            releaseResources()
        }
    }

    private fun ensureCodec(): MediaCodec? {
        codec?.let { return it }
        return runCatching {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AC3, 48_000, 2)
            MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AC3).apply {
                configure(fmt, null, null, 0)
                start()
            }.also { codec = it }
        }.onFailure { failed = true }.getOrNull()
    }

    private fun ensureTrack(fmt: MediaFormat): AudioTrack? {
        track?.let { return it }
        val sr = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 48_000
        val ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        val mask = if (ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(sr, mask, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(8192)
        return runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setChannelMask(mask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 4)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .apply { play() }
                .also { track = it }
        }.onFailure { failed = true }.getOrNull()
    }

    @Synchronized
    private fun releaseResources() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        queue.clear()
        val w = synchronized(this) { worker.also { worker = null } }
        w?.interrupt()
        if (w != null && w !== Thread.currentThread()) {
            runCatching { w.join(1000) }
        }
        releaseResources()
    }
}
