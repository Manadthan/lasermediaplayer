package io.github.manadthan.lmplight.dvdnav

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer

/**
 * FEAT-031b — décodeur audio AC-3 léger pour les menus DVD et les bonus, via MediaCodec (`OMX.dolby.ac3.decoder` sur
 * Tab S3) → [AudioTrack]. Libéré immédiatement à la fermeture de la session menu (0 impact sur `EpisodePlayer`).
 */
class MenuAc3Audio : AutoCloseable {
    private var codec: MediaCodec? = null
    private var track: AudioTrack? = null
    private var failed = false
    private val info = MediaCodec.BufferInfo()

    fun feed(ac3Frame: ByteArray) {
        if (failed || ac3Frame.isEmpty()) return
        val c = ensureCodec() ?: return
        runCatching {
            val inIdx = c.dequeueInputBuffer(5_000)
            if (inIdx >= 0) {
                val ib: ByteBuffer? = c.getInputBuffer(inIdx)
                ib?.clear()
                ib?.put(ac3Frame, 0, minOf(ac3Frame.size, ib.capacity()))
                c.queueInputBuffer(inIdx, 0, ac3Frame.size, 0L, 0)
            }
            while (true) {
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
            close()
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
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .apply { play() }
                .also { track = it }
        }.onFailure { failed = true }.getOrNull()
    }

    override fun close() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
    }
}
