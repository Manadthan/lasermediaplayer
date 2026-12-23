package io.github.manadthan.lmplight

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import io.github.manadthan.lmplight.core.FlacSilence
import io.github.manadthan.lmplight.core.FlacTimeMap
import io.github.manadthan.lmplight.core.SilenceEdges
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * FEAT-056 S3 / S3 bis — extracteur FLAC de Media3 dont la piste contient en plus les silences de [map] : trames FLAC de
 * silence ([FlacSilence]) insérées entre deux trames de la VF, à la limite de trame la plus proche (± 43 ms à 48 kHz) ;
 * leur durée est exacte, donc la VF reprend calée, sans échantillon perdu ni répété. Horodatages, durée et sauts sur
 * l'horloge de lecture ([FlacTimeMap]). [Extractor.seek] reçoit l'instant demandé : un saut dans un silence le rejoue en
 * entier, le lecteur jette ce qui précède l'instant.
 */
@UnstableApi
class SilenceExtractor(private val inner: Extractor, private val map: FlacTimeMap) : Extractor by inner {
    private var track: SilenceTrack? = null

    override fun init(output: ExtractorOutput) = inner.init(object : ExtractorOutput by output {
        override fun track(id: Int, type: Int): TrackOutput = SilenceTrack(output.track(id, type), map).also { track = it }

        override fun seekMap(seekMap: SeekMap) = output.seekMap(object : SeekMap {
            private val total = map.silences.sumOf { it.lengthUs }
            override fun isSeekable() = seekMap.isSeekable
            override fun getDurationUs() = seekMap.durationUs.let { if (it == C.TIME_UNSET) it else it + total }
            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val file = map.fileUs(timeUs)
                val shift = timeUs - file
                fun clock(p: SeekPoint) = SeekPoint((p.timeUs + shift).coerceAtLeast(0), p.position)
                val points = seekMap.getSeekPoints(file)
                return SeekMap.SeekPoints(clock(points.first), clock(points.second))
            }
        })
    })

    override fun seek(position: Long, timeUs: Long) {
        track?.seek(timeUs)
        inner.seek(position, map.fileUs(timeUs))
    }
}

/** Piste de [SilenceExtractor] : garde chaque trame FLAC jusqu'à son horodatage, puis l'émet, précédée d'un silence s'il y a lieu. */
@UnstableApi
private class SilenceTrack(private val out: TrackOutput, private val map: FlacTimeMap) : TrackOutput {
    private var maker: FlacSilence? = null
    private var rate = 48_000
    private var data = ByteArray(32 * 1024)
    private var size = 0
    private var next = 0                                  // prochain silence à émettre
    private val sample = ParsableByteArray()

    /** Silences déjà passés à [timeUs] : non rejoués (marge d'une trame : la limite exacte dépend du découpage). */
    fun seek(timeUs: Long) {
        size = 0
        next = map.silences.indexOfFirst { it.endUs + blockUs() > timeUs }.let { if (it < 0) map.silences.size else it }
    }

    private fun blockUs() = (maker?.blockSize ?: 4096) * 1_000_000L / rate

    override fun format(format: Format) {
        maker = format.initializationData.firstOrNull()?.let(FlacSilence::of)
        if (format.sampleRate > 0) rate = format.sampleRate
        if (maker == null && map.silences.isNotEmpty()) LightLog.w("Silences de la VF impossibles : en-tête FLAC inattendu")
        out.format(format)
    }

    private fun room(n: Int) { if (data.size < size + n) data = data.copyOf(maxOf(data.size * 2, size + n)) }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        room(length)
        val n = input.read(data, size, length)
        if (n == C.RESULT_END_OF_INPUT) { if (allowEndOfInput) return n; throw EOFException() }
        size += n
        return n
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        room(length)
        data.readBytes(this.data, size, length)
        size += length
    }

    private fun emit(bytes: ByteArray, length: Int, timeUs: Long, flags: Int) {
        sample.reset(bytes, length)
        out.sampleData(sample, length)
        out.sampleMetadata(timeUs, flags, length, 0, null)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        val end = this.size - offset
        check(size == end) { "trame FLAC de $size octets, $end reçus" }
        val half = blockUs() / 2
        var shift = 0L
        map.silences.forEachIndexed { i, s ->
            if (timeUs + half <= s.flacUs) { next = minOf(next, i); return@forEachIndexed }      // avant ce silence : il viendra
            if (i >= next) { silence(timeUs + shift, s.lengthUs); next = i + 1 }
            shift += s.lengthUs
        }
        emit(data, end, timeUs + shift, flags)
        data.copyInto(data, 0, end, this.size)
        this.size = offset
    }

    private fun silence(fromUs: Long, lengthUs: Long) {
        val m = maker ?: return
        val total = Math.round(lengthUs * rate / 1e6)
        var done = 0L
        while (done < total) {
            val n = minOf(m.blockSize.toLong(), total - done).toInt()
            val f = m.frame(n)
            emit(f, f.size, fromUs + done * 1_000_000 / rate, C.BUFFER_FLAG_KEY_FRAME)
            done += n
        }
    }
}

/** FEAT-056 S3 bis — bords des silences adoucis ([SilenceEdges]) ; actif seulement pour un film qui a des silences. */
@UnstableApi
class SilenceEdgesProcessor : BaseAudioProcessor() {
    /** Posé avant la préparation du lecteur ; la piste en cours a des silences. */
    @Volatile var film = false
    @Volatile var active = false
    private var edges: SilenceEdges? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (film && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val n = inputBuffer.remaining()
        if (n == 0) return
        val out = replaceOutputBuffer(n)
        val e = edges
        if (active && e != null) {
            val pcm = ShortArray(n / 2)
            inputBuffer.order(ByteOrder.nativeOrder()).asShortBuffer().get(pcm)
            inputBuffer.position(inputBuffer.limit())
            e.process(pcm)
            for (v in pcm) out.putShort(v)
        } else out.put(inputBuffer)
        out.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        edges = if (inputAudioFormat.sampleRate > 0) SilenceEdges(inputAudioFormat.sampleRate, inputAudioFormat.channelCount) else null
    }

    override fun onReset() { edges = null }
}
