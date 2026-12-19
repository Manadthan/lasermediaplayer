package io.github.manadthan.lmplight.mpeg2

import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.LightDisc
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmplight.core.VideoFrame
import io.github.manadthan.lmplight.core.VideoSink
import io.github.manadthan.lmplight.core.VobDemuxer
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * FEAT-030a2 A1 — le décodeur intégré compilé pour l'hôte donne les mêmes images que `ffmpeg -f framemd5` du labo :
 * 1re minute de l'ép. 103 (Vol. 18, `-Plight.iso`, sauté sans lui), images issues du démuxeur de light-core, écrites
 * en flux élémentaire `.m2v` pour la référence. Même nombre d'images, mêmes MD5 (plans Y, U, V), même ordre d'affichage.
 */
class Mpeg2ReferenceTest {
    private class Frame(val data: ByteArray, val pts: Long, val key: Boolean)

    /** Images (ordre de décodage) des GOP qui commencent avant [seconds] s. */
    private fun firstGops(iso: File, seconds: Int): List<Frame> = FileByteSource(iso).use { file ->
        val disc = LightDisc.open(file)
        val ref = disc.episodes.first()
        assertEquals(103, ref.episode)
        val tl = EpisodeTimeline.build(disc.cells(ref)) { s -> file.read(s * SECTOR, SECTOR) }
        val frames = ArrayList<Frame>()
        var done = false
        val limit = seconds * 90_000L
        val demux = VobDemuxer(tl, object : VideoSink {
            override fun onFrame(frame: VideoFrame) {
                if (done || (frame.key && frame.pts >= limit)) { done = true; return }
                frames += Frame(frame.data, frame.pts, frame.key)
            }
        })
        var v = 0L
        loop@ for ((start, count) in tl.runsFrom(0)) {
            var i = 0L
            while (i < count) {
                val n = minOf(256L, count - i).toInt()
                val b = file.read((start + i) * SECTOR, n * SECTOR)
                for (k in 0 until n) demux.feed(v + k, b, k * SECTOR)
                v += n; i += n
                if (done) break@loop
            }
        }
        frames
    }

    /** `ffmpeg -f framemd5` du labo : MD5 des images dans l'ordre de sortie (affichage). */
    private fun reference(ffmpeg: String, m2v: File): List<String> {
        val p = ProcessBuilder(ffmpeg, "-hide_banner", "-nostdin", "-loglevel", "error", "-i", m2v.path,
            "-map", "0:v", "-fps_mode", "passthrough", "-f", "framemd5", "-")
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val lines = p.inputStream.bufferedReader().readLines()
        assertTrue("ffmpeg trop long", p.waitFor(10, TimeUnit.MINUTES))
        assertEquals("code de sortie de ffmpeg", 0, p.exitValue())
        return lines.filter { it.isNotBlank() && !it.startsWith("#") }.map { it.substringAfterLast(',').trim() }
    }

    @Test fun firstMinuteOfEpisode103MatchesFfmpeg() {
        val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        assumeTrue("ISO de référence absent (-Plight.iso)", iso != null)
        val ffmpeg = System.getProperty("light.ffmpeg") ?: "ffmpeg"
        assumeTrue("ffmpeg du labo absent ($ffmpeg)", runCatching { ProcessBuilder(ffmpeg, "-version").start().waitFor() == 0 }.getOrDefault(false))
        Mpeg2Host.ensureLoaded()

        val frames = firstGops(iso!!, 60)
        assertTrue("1re image = image I", frames.first().key)
        val m2v = File.createTempFile("ep103-60s", ".m2v")
        try {
            m2v.outputStream().buffered().use { o -> frames.forEach { o.write(it.data) } }
            val ref = reference(ffmpeg, m2v)

            val t0 = System.nanoTime()
            val host = Mpeg2Host(threads = 2)
            host.use { h ->
                for (f in frames) h.decode(f.data, pts = f.pts * 100 / 9)
                h.drain()
            }
            val ms = (System.nanoTime() - t0) / 1e6
            val got = host.out
            val firstDiff = got.indices.firstOrNull { it >= ref.size || got[it].md5 != ref[it] } ?: -1
            Mpeg2Host.report("A1 décodeur intégré = ffmpeg framemd5",
                "${if (got.size == ref.size && firstDiff < 0) "identique" else "DIFFÉRENT"} : ${got.size} images / " +
                    "${ref.size} (ffmpeg ${ffmpegVersion(ffmpeg)}), ${frames.size} paquets, 1re différence ${firstDiff}, " +
                    "erreurs ${host.errors}, décodage hôte ${"%.0f".format(ms)} ms, FFmpeg intégré ${Mpeg2Native.status.version}")
            assertEquals("nombre d'images", ref.size, got.size)
            assertEquals("1re image différente", -1, firstDiff)
            assertEquals("chaque paquet donne une image", frames.size, got.size)
            assertEquals("erreurs de décodage", 0L, host.errors)
            // ordre d'affichage : horodatages croissants, ceux des paquets réordonnés
            assertEquals(frames.map { it.pts * 100 / 9 }.sorted(), got.map { it.pts })
        } finally {
            m2v.delete()
        }
    }

    private fun ffmpegVersion(ffmpeg: String): String = runCatching {
        ProcessBuilder(ffmpeg, "-version").start().inputStream.bufferedReader().readLine().split(' ').getOrElse(2) { "?" }
    }.getOrDefault("?")
}
