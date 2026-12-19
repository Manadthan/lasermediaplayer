package io.github.manadthan.lmplight

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.LightDisc
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * FEAT-030a — l'extracteur Media3 de Light sur l'ISO de référence (`-Plight.iso`, sauté sans lui) : format MPEG-2
 * annoncé à MediaCodec, échantillons (images) horodatés, image clé en tête, saut au milieu de l'épisode.
 */
@UnstableApi
class EpisodeExtractorTest {
    private class Track : TrackOutput {
        var format: Format? = null
        val times = ArrayList<Long>()
        val flags = ArrayList<Int>()
        var bytes = 0L
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
            throw UnsupportedOperationException()
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { data.skipBytes(length); bytes += length }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            times += timeUs; this.flags += flags
        }
    }

    private class Output : ExtractorOutput {
        val track = Track()
        var seekMap: SeekMap? = null
        override fun track(id: Int, type: Int): TrackOutput { assertEquals(C.TRACK_TYPE_VIDEO, type); return track }
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }
    }

    /** Le flux virtuel de l'épisode (suite des cellules) lu dans le fichier, à partir de l'octet [start]. */
    private class Virtual(val file: FileByteSource, val tl: EpisodeTimeline, start: Long) : DataReader {
        var pos = start
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= tl.totalSectors * SECTOR) return C.RESULT_END_OF_INPUT
            val v = pos / SECTOR
            val (iso, count) = tl.runsFrom(v).first()
            val avail = count * SECTOR - pos % SECTOR
            val n = minOf(length.toLong(), avail).toInt()
            val b = file.read(iso * SECTOR + pos % SECTOR, n)
            System.arraycopy(b, 0, buffer, offset, b.size)
            pos += b.size
            return b.size
        }
    }

    @Test fun episode103() {
        val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        assumeTrue("ISO de référence absent (-Plight.iso)", iso != null)
        FileByteSource(iso!!).use { file ->
            val disc = LightDisc.open(file)
            val tl = EpisodeTimeline.build(disc.cells(disc.episodes.first())) { s -> file.read(s * SECTOR, SECTOR) }
            val out = Output()
            val ex = EpisodeExtractor(tl)
            ex.init(out)
            val map = assertNotNull(out.seekMap).let { out.seekMap!! }
            assertEquals(1_479_979_000.0, map.durationUs.toDouble(), 20_000.0)

            // 60 premières secondes
            fun run(start: Long, untilUs: Long) {
                val input = DefaultExtractorInput(Virtual(file, tl, start), start, C.LENGTH_UNSET.toLong())
                val ph = PositionHolder()
                while (out.track.times.lastOrNull()?.let { it < untilUs } != false) {
                    if (ex.read(input, ph) == Extractor.RESULT_END_OF_INPUT) break
                }
            }
            run(0, 60_000_000)
            val f = out.track.format!!
            assertEquals(MimeTypes.VIDEO_MPEG2, f.sampleMimeType)
            assertEquals(720, f.width); assertEquals(480, f.height)
            assertEquals(0.8889f, f.pixelWidthHeightRatio, 0.001f)
            assertEquals(1, f.initializationData.size)
            assertEquals(0xB3, f.initializationData[0][3].toInt() and 0xFF)
            assertTrue("1re image = image clé", out.track.flags.first() and C.BUFFER_FLAG_KEY_FRAME != 0)
            val shown = out.track.times.sorted()
            assertEquals(0L, shown.first())
            shown.zipWithNext().forEach { (a, b) -> assertTrue("temps $a puis $b", b > a) }
            val n = out.track.times.size
            println("60 s : ${n} images, ${out.track.bytes shr 20} Mio, cadence ${"%.3f".format(n / (shown.last() / 1e6))} i/s")

            // saut à 10 min : reprise au pack NAV suivant, 1re image clé, temps proche de la cible
            val sp = map.getSeekPoints(600_000_000).first
            ex.seek(sp.position, 600_000_000)
            out.track.times.clear(); out.track.flags.clear()
            run(sp.position, 605_000_000)
            assertTrue("après le saut : image clé", out.track.flags.first() and C.BUFFER_FLAG_KEY_FRAME != 0)
            val first = out.track.times.min()
            println("saut à 600 s : point ${sp.timeUs / 1e6} s, 1re image ${first / 1e6} s")
            assertTrue("1re image après le saut : ${first / 1e6} s", first in 595_000_000..602_000_000)
        }
    }
}
