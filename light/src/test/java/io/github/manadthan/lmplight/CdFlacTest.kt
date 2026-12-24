package io.github.manadthan.lmplight

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flac.FlacExtractor
import io.github.manadthan.lmpplus.cd.FlacWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/** FEAT-061 S3 — les FLAC de FEAT-060 lus par l'extracteur de Media3 : durée exacte, aucun trou, recherche dans la piste. */
@UnstableApi
class CdFlacTest {
    companion object {
        @BeforeClass @JvmStatic fun fingerprint() = FlacChainTest.fingerprint()
    }

    private class Out : ExtractorOutput, TrackOutput {
        val times = ArrayList<Long>()
        var format: Format? = null
        var map: SeekMap? = null
        override fun track(id: Int, type: Int): TrackOutput = this
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) { map = seekMap }
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = input.read(ByteArray(length), 0, length)
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { data.skipBytes(length) }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { times += timeUs }
    }

    @Test fun `FLAC d'un CD - duree exacte, blocs jointifs, recherche`() {
        val sectors = 25 * 75 + 17                                    // 25,2 s, longueur quelconque
        val samples = sectors * 588L
        val f = File.createTempFile("cd-flac", ".flac")
        try {
            val pcm = ByteArray((samples * 4).toInt())
            java.util.Random(1).let { r -> for (i in 0 until samples.toInt()) {
                val v = (8000 * Math.sin(i / 30.0)).toInt() + r.nextInt(64)
                pcm[i * 4] = v.toByte(); pcm[i * 4 + 1] = (v shr 8).toByte(); pcm[i * 4 + 2] = v.toByte(); pcm[i * 4 + 3] = (v shr 8).toByte()
            } }
            FlacWriter(f, samples, mapOf("TITLE" to "Essai")).use { it.write(pcm); it.finish() }
            RandomAccessFile(f, "r").use { raf ->
                val ex = FlacExtractor()
                val out = Out().also(ex::init)
                fun input(pos: Long): DefaultExtractorInput {
                    raf.seek(pos)
                    return DefaultExtractorInput({ b, o, n -> raf.read(b, o, n).let { if (it < 0) C.RESULT_END_OF_INPUT else it } }, pos, raf.length())
                }
                var i = input(0)
                val ph = PositionHolder()
                fun readAll() { while (true) when (ex.read(i, ph)) { Extractor.RESULT_END_OF_INPUT -> return; Extractor.RESULT_SEEK -> i = input(ph.position) } }
                readAll()
                val durationUs = samples * 1_000_000 / 44_100
                assertTrue("durée", abs(out.map!!.durationUs - durationUs) <= 1)
                assertEquals(44_100, out.format!!.sampleRate)
                assertEquals(2, out.format!!.channelCount)
                assertEquals("tous les blocs", ((samples + 4095) / 4096).toInt(), out.times.size)
                out.times.forEachIndexed { k, t -> assertTrue("bloc $k à $t µs", abs(t - k * 4096L * 1_000_000 / 44_100) <= 1) }

                assertTrue(out.map!!.isSeekable)
                val sp = out.map!!.getSeekPoints(20_500_000).first
                assertTrue("point de la table", sp.position > 0 && sp.timeUs in 19_800_000..20_500_000)
                out.times.clear()
                ex.seek(sp.position, 20_500_000)
                i = input(sp.position)
                readAll()
                assertTrue("reprise près de l'endroit demandé", out.times.first() in 19_800_000..20_500_000)
            }
        } finally { f.delete() }
    }
}
