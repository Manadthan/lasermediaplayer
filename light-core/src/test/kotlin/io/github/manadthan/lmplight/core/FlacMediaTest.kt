package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.audio.SyncPolicy
import io.github.manadthan.lmpplus.catalog.EpisodeMapping
import io.github.manadthan.lmpplus.catalog.PonyCanyonLayout
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * FEAT-030b A1 / A6 sur l'ISO de référence Vol. 18 (`-Plight.iso`, sauté sans lui) et le catalogue embarqué de Plus
 * (`plus/src/main/assets/default_catalog.json`) : instant FLAC de chaque image (titre et Play All, puis après un saut
 * au chapitre 3) = `SyncPolicy.computeTargetFlacMs` de Plus (lecture seule) ; chapitres et cibles des sauts.
 */
class FlacMediaTest {
    companion object {
        private val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        private var file: FileByteSource? = null
        private val results = LinkedHashMap<String, String>()

        @BeforeClass @JvmStatic fun open() { iso?.let { file = FileByteSource(it) } }
        @AfterClass @JvmStatic fun close() {
            file?.close()
            if (results.isNotEmpty()) {
                val text = results.entries.joinToString("\n") { "${it.key}\t${it.value}" }
                println(text)
                System.getProperty("light.flacreport")?.let(::File)?.let { it.parentFile?.mkdirs(); it.writeText(text + "\n") }
            }
        }

        val catalogFile = listOf("../plus/src/main/assets/default_catalog.json", "plus/src/main/assets/default_catalog.json")
            .map(::File).first { it.isFile }
    }

    private class Times : VideoSink {
        val pts = ArrayList<Long>()
        override fun onFrame(frame: VideoFrame) { pts += frame.pts }
    }

    private fun disc(): LightDisc {
        assumeTrue("ISO de référence absent (-Plight.iso)", iso != null)
        return LightDisc.open(file!!)
    }

    private fun mapping(d: LightDisc, episode: Int): EpisodeMapping {
        val merged = LightCatalog.merge(emptyList(), catalogFile.readText())
        assertTrue(merged.errors.toString(), merged.errors.isEmpty())
        val m = LightCatalog.mapping(merged.catalog, d.discId, d.label, d.volume, episode)
        assertNotNull("ép. $episode absent du catalogue", m)
        return m!!
    }

    /** Début (ms) de l'épisode Play All dans le titre 1 : durée des chapitres qui le précèdent. */
    private fun playAllStartMs(d: LightDisc, ref: EpisodeRef): Long {
        val first = ref.chapters!!.first
        if (first == 1) return 0
        val before = EpisodeRef(ref.episode, ref.title, 1 until first)
        return EpisodeTimeline.build(d.cells(before)) { s -> file!!.read(s * SECTOR, SECTOR) }.duration / 90
    }

    @Test fun a1FlacInstantOfEveryFrame() {
        val d = disc()
        val m = mapping(d, 103)
        assertEquals(listOf("fr_vf", "jp_broadcast_tv"), m.externalAudioTracks.map { it.id })
        val policy = SyncPolicy()
        for (ref in listOf(d.episodes.first(), d.playAllEpisodes.first())) {
            val tl = EpisodeTimeline.build(d.cells(ref)) { s -> file!!.read(s * SECTOR, SECTOR) }
            val sink = Times()
            demuxEpisode(file!!, tl, sink)
            val titleStart = if (ref.chapters == null) m.titleStartMs else playAllStartMs(d, ref)
            val episode = m.copy(titleStartMs = titleStart)
            val name = "A1 ép. ${ref.episode} " + if (ref.chapters == null) "titre ${ref.title}" else "Play All ch. ${ref.chapters}"
            for (track in m.externalAudioTracks) {
                val map = FlacTimeMap(track)
                var worst = 0L
                for (p in sink.pts) {
                    val videoUs = p * 100 / 9
                    val expected = policy.computeTargetFlacMs(titleStart + videoUs / 1000, episode, track)
                    val light = map.flacMs(videoUs / 1000)
                    val presented = Math.round(map.toFlacUs(videoUs) / 1000.0)
                    worst = maxOf(worst, Math.abs(light - expected), Math.abs(presented - expected))
                }
                assertTrue("$name ${track.id} : écart max $worst ms", worst <= 1)
                results["$name ${track.id}"] = "images=${sink.pts.size} écart_max=$worst ms paliers=${map.steps.size}"
            }
            // saut au chapitre 3 : démuxage repris au 1er secteur du chapitre (resync → pack NAV), mêmes instants
            val chapters = d.cellChapters(ref)
            val ci = chapters.indexOf(3)
            val after = Times()
            val dm = VobDemuxer(tl, after)
            dm.resync()
            val v0 = tl.cells[ci].virtualStart
            var v = v0
            for ((start, count) in tl.runsFrom(v0)) {
                var done = 0L
                while (done < count && after.pts.size < 2000) {
                    val n = minOf(256L, count - done).toInt()
                    val b = file!!.read((start + done) * SECTOR, n * SECTOR)
                    for (i in 0 until n) dm.feed(v + i, b, i * SECTOR)
                    v += n; done += n
                }
                if (after.pts.size >= 2000) break
            }
            val chapter3Ms = tl.cells[ci].outStart / 90
            assertTrue("$name : 1re image après le saut ${after.pts.min() / 90} ms, chapitre 3 à $chapter3Ms ms",
                Math.abs(after.pts.min() / 90 - chapter3Ms) < 1000)
            for (track in m.externalAudioTracks) {
                val map = FlacTimeMap(track)
                val worst = after.pts.maxOf { p ->
                    val t = p * 100 / 9
                    Math.abs(Math.round(map.toFlacUs(t) / 1000.0) - policy.computeTargetFlacMs(titleStart + t / 1000, episode, track))
                }
                assertTrue("$name ${track.id} après saut : écart $worst ms", worst <= 1)
                results["$name ${track.id} après saut ch. 3"] = "images=${after.pts.size} écart_max=$worst ms"
            }
        }
    }

    @Test fun a6ChaptersAndJumps() {
        val d = disc()
        val byRef = LinkedHashMap<String, EpisodeChapters>()
        for (ref in listOf(d.episodes.first(), d.playAllEpisodes.first())) {
            val tl = EpisodeTimeline.build(d.cells(ref)) { s -> file!!.read(s * SECTOR, SECTOR) }
            val ch = EpisodeChapters.of(tl, d.cellChapters(ref))
            val name = if (ref.chapters == null) "titre" else "Play All"
            byRef[name] = ch
            assertEquals("$name : 5 chapitres", EpisodeChapters.COUNT, ch.startsMs.size)
            assertEquals(0L, ch.startsMs[0])
            ch.startsMs.zipWithNext().forEach { (a, b) -> assertTrue("$name : chapitres $a puis $b", b > a) }
            assertEquals("$name : OP", PonyCanyonLayout.OPENING_MS.toDouble(), ch.startsMs[1].toDouble(), 1_000.0)
            val dur = ch.durationMs
            // ±10 s bornés
            assertEquals(0L, Jumps.back10(4_000, ch))
            assertEquals(20_000L, Jumps.back10(30_000, ch))
            assertEquals(dur, Jumps.forward10(dur - 3_000, ch))
            assertEquals(40_000L, Jumps.forward10(30_000, ch))
            // curseur
            assertEquals(dur, Jumps.slider(dur + 60_000, ch))
            assertEquals(0L, Jumps.slider(-5, ch))
            assertEquals(754_000L, Jumps.slider(754_000, ch))
            // chapitre précédent : règle des 3 s
            val c3 = ch.startsMs[2]
            assertEquals(ch.startsMs[1], Jumps.previousChapter(c3 + 1_000, ch))
            assertEquals(c3, Jumps.previousChapter(c3 + 5_000, ch))
            assertEquals(0L, Jumps.previousChapter(1_000, ch))
            assertEquals(0L, Jumps.previousChapter(ch.startsMs[1] + 2_000, ch))
            // chapitre suivant
            assertEquals(ch.startsMs[1], Jumps.nextChapter(0, ch))
            assertEquals(ch.startsMs[3], Jumps.nextChapter(c3 + 10, ch))
            assertNull(Jumps.nextChapter(ch.startsMs[4] + 1_000, ch))
            // reprise
            assertEquals(754_000L, Jumps.resume(ResumePoint(103, 754_000, "fr_vf"), ch))
            assertEquals(0L, Jumps.resume(null, ch))
            results["A6 $name"] = "chapitres=" + ch.startsMs.joinToString(",") { String.format(Locale.ROOT, "%.3f", it / 1000.0) } +
                String.format(Locale.ROOT, " durée=%.3f s aperçu=%.3f s", dur / 1000.0, ch.previewStartMs / 1000.0)
        }
        // titre et Play All : mêmes chapitres à une image près
        val t = byRef.getValue("titre").startsMs
        val p = byRef.getValue("Play All").startsMs
        for (i in t.indices) assertEquals("chapitre ${i + 1} titre / Play All", t[i].toDouble(), p[i].toDouble(), 50.0)
    }
}
