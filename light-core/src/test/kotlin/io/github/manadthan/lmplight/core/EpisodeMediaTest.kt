package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.ByteSource
import io.github.manadthan.lmpplus.stream.FileByteSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/** Enregistre les plages lues (critère A1 : rien hors des cellules de l'épisode, IFO exceptés). */
class RecordingSource(private val inner: ByteSource) : ByteSource by inner {
    val reads = ArrayList<LongRange>()
    override fun read(position: Long, length: Int): ByteArray {
        val b = inner.read(position, length)
        if (b.isNotEmpty()) reads += position until position + b.size
        return b
    }
}

/**
 * FEAT-030a A1 / A2 sur l'ISO de référence Vol. 18 (`-Plight.iso`, sauté sans lui) ; durées de référence
 * `tools/dvd_cells.py --json` (`-Plight.cells`, sinon recalculées depuis les packs NAV).
 */
class EpisodeMediaTest {
    companion object {
        private val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        private var file: FileByteSource? = null
        private val results = LinkedHashMap<String, String>()

        @BeforeClass @JvmStatic fun open() { iso?.let { file = FileByteSource(it) } }
        @AfterClass @JvmStatic fun close() {
            file?.close()
            // résumé lisible dans le rapport de test (sortie standard) et pour le labo
            val out = System.getProperty("light.report")?.let(::File)
            if (results.isNotEmpty()) {
                val text = results.entries.joinToString("\n") { "${it.key}\t${it.value}" }
                println(text)
                out?.let { it.parentFile?.mkdirs(); it.writeText(text + "\n") }
            }
        }

        /** Durées réelles (90 kHz) par (PGC, cellule) de dvd_cells.py. */
        private val reference: Map<Pair<Int, Int>, Long>? by lazy {
            val f = System.getProperty("light.cells")?.let(::File)?.takeIf { it.isFile } ?: return@lazy null
            val pgc = Json.parseToJsonElement(f.readText()).jsonObject["pgc"]!!.jsonObject
            pgc.flatMap { (n, cells) ->
                cells.jsonArray.mapIndexed { i, d -> (n.toInt() to i + 1) to Math.round(d.jsonPrimitive.doubleOrNull!! * 90_000) }
            }.toMap()
        }
    }

    private class Collect : VideoSink {
        val frames = ArrayList<VideoFrame>()
        var seq: SequenceInfo? = null
        override fun onSequence(info: SequenceInfo) { if (seq == null) seq = info }
        override fun onFrame(frame: VideoFrame) {
            // on ne garde pas les octets (≈ 1 Go par épisode) : seulement les champs utiles aux contrôles
            frames += VideoFrame(ByteArray(0), frame.pts, frame.ptsInferred, frame.type, frame.temporalReference,
                frame.pictureStructure, frame.progressiveFrame, frame.topFieldFirst, frame.repeatFirstField, frame.cell, frame.duration)
        }
    }

    private fun disc(): Pair<LightDisc, RecordingSource> {
        assumeTrue("ISO de référence absent (-Plight.iso)", iso != null)
        val src = RecordingSource(file!!)
        return LightDisc.open(src) to src
    }

    @Test fun volume18Recognized() {
        val (d, _) = disc()
        assertEquals(18, d.volume)
        assertEquals((103..108).toList(), d.episodes.map { it.episode })
        assertEquals((3..8).toList(), d.episodes.map { it.title })
        assertEquals(listOf(1..5, 6..10, 11..15, 16..20, 21..25, 26..30), d.playAllEpisodes.map { it.chapters })
    }

    @Test fun episodesTitleAndPlayAll() {
        val (d, src) = disc()
        val opening = d.openingRanges().map { it.sector * SECTOR until (it.sector + it.count) * SECTOR }
        for (r in src.reads) assertTrue("ouverture : lecture $r hors de la tête du disque et des IFO", opening.any { r.first >= it.first && r.last <= it.last })
        for (ref in d.episodes + d.playAllEpisodes) check(d, src, ref)
    }

    private fun check(d: LightDisc, src: RecordingSource, ref: EpisodeRef) {
        val name = "ép. ${ref.episode} " + if (ref.chapters == null) "titre ${ref.title}" else "Play All ch. ${ref.chapters}"
        // IFO déjà lus à l'ouverture : seules comptent ici les lectures de l'épisode
        d.vts(1)
        src.reads.clear()
        val cells = d.cells(ref)
        val tl = EpisodeTimeline.build(cells) { s -> src.read(s * SECTOR, SECTOR) }
        val sink = Collect()
        val dm = demuxEpisode(src, tl, sink)
        // cellules contiguës fusionnées : une lecture peut couvrir la fin d'une cellule et le début de la suivante
        val allowed = tl.runsFrom(0).map { (s, n) -> s * SECTOR until (s + n) * SECTOR }
        for (r in src.reads) assertTrue("$name : lecture $r hors des cellules", allowed.any { r.first >= it.first && r.last <= it.last })

        assertEquals("$name : packs illisibles", 0, dm.badPacks)
        assertEquals("$name : paquets brouillés", 0, dm.scrambledPackets)
        val seq = sink.seq!!
        val frame = seq.framePeriod
        val shown = sink.frames.sortedBy { it.pts }
        if (System.getProperty("light.debug") != null) {
            println("$name inférés=${dm.inferredPts} images=${sink.frames.size}")
            for ((ci, c) in tl.cells.withIndex()) {
                val fs = shown.filter { it.cell == ci }
                println("  cellule $ci : [${c.outStart}, ${c.outStart + c.duration}] images=${fs.size} " +
                    "première=${fs.firstOrNull()?.pts} fin=${fs.lastOrNull()?.let { it.pts + it.duration }}")
            }
            val i = shown.zipWithNext().indexOfFirst { (a, b) -> b.pts <= a.pts }
            if (i >= 0) {
                val di = sink.frames.indexOfFirst { it.pts == shown[i].pts }
                for (f in sink.frames.subList(maxOf(0, di - 8), minOf(sink.frames.size, di + 8)))
                    println("  pts=${f.pts} inf=${f.ptsInferred} type=${f.type} tr=${f.temporalReference} cell=${f.cell} rff=${f.repeatFirstField}")
            }
        }
        // horodatages strictement croissants dans l'ordre d'affichage
        shown.zipWithNext().forEach { (a, b) -> assertTrue("$name : PTS ${a.pts} puis ${b.pts}", b.pts > a.pts) }
        // pas de trou > 1 image (ni de chevauchement) aux changements de cellule ; on mesure le pire écart
        var worst = 0.0
        var boundaries = 0
        for ((a, b) in shown.zipWithNext()) {
            if (a.cell == b.cell) continue
            boundaries++
            val gap = b.pts - (a.pts + a.duration)
            worst = maxOf(worst, Math.abs(gap))
            assertTrue("$name : écart de ${gap / 90} ms entre cellules ${a.cell} et ${b.cell}", Math.abs(gap) <= frame)
        }
        assertEquals("$name : changements de cellule", cells.size - 1, boundaries)
        assertEquals("$name : GOP sans PTS", 0L, dm.unanchored)
        // durée = dvd_cells.py ± 1 image
        // la dernière image d'une cellule « image fixe » (1 image pour 0,5 s : fin des titres-épisodes) reste affichée
        // jusqu'à la fin de son VOBU, comme sur une platine : on la compte jusqu'à la fin de sa cellule
        val last = shown.last()
        val lastCell = tl.cells[last.cell]
        val still = shown.count { it.cell == last.cell } == 1 && lastCell.outStart + lastCell.duration > last.pts + last.duration
        val measured = (if (still) lastCell.outStart + lastCell.duration else Math.round(last.pts + last.duration)) - shown.first().pts
        val refs = d.cellRefs(ref)
        val expected = reference?.let { m -> refs.sumOf { m.getValue(it) } } ?: tl.duration
        assertTrue("$name : durée ${measured / 90} ms, attendue ${expected / 90} ms",
            Math.abs(measured - expected) <= frame)
        assertEquals("$name : premier PTS", 0.0, shown.first().pts.toDouble(), frame)
        results[name] = String.format(java.util.Locale.ROOT,
            "cellules=%d images=%d PTS_déduits=%d image_fixe_finale=%s durée=%.3f s référence=%.3f s (%s) écart=%.1f ms pire_jonction=%.1f ms lu=%d Mio",
            cells.size, sink.frames.size, dm.inferredPts, if (still) "oui" else "non", measured / 90_000.0, expected / 90_000.0,
            if (reference != null) "dvd_cells.py" else "NAV", (measured - expected) / 90.0, worst / 90,
            src.reads.sumOf { it.last - it.first + 1 } shr 20)
        // A2 : titre 3 = 100 % d'images progressives à 23,976 i/s avec RFF (télécinéma logiciel, FEAT-026)
        if (ref.chapters == null && ref.title == 3) {
            val prog = sink.frames.count { it.progressiveFrame }
            assertEquals("titre 3 : images progressives", sink.frames.size, prog)
            val rff = sink.frames.count { it.repeatFirstField }
            assertEquals("titre 3 : RFF une image sur deux", sink.frames.size / 2.0, rff.toDouble(), sink.frames.size * 0.01)
            val fps = sink.frames.size / (measured / 90_000.0)
            assertEquals("titre 3 : cadence", 23.976, fps, 0.01)
            results["A2 titre 3"] = String.format(java.util.Locale.ROOT, "progressives=%d/%d RFF=%d cadence=%.3f i/s séquence=%dx%d frc=%d prog_seq=%s",
                prog, sink.frames.size, rff, fps, seq.width, seq.height, seq.frameRateCode, seq.progressiveSequence)
        }
    }
}
