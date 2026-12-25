package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * FEAT-070 A2 — référence pour les tests de `light-web/` : cellules et images de l'ép. 103 vues par light-core, avec leur
 * instant dans le FLAC de la VF (µs) et « 1 » si l'image est présentée. Écrite
 * seulement si `LIGHT_WEB_REFERENCE` (fichier de sortie) est défini et que l'ISO est fourni (`-Plight.iso`).
 */
class WebReferenceTest {
    @Test fun export() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        assumeTrue("export non demandé", out != null && iso != null)
        FileByteSource(iso!!).use { src ->
            val d = LightDisc.open(src)
            val t = EpisodeTimeline.build(d.cells(d.episodes.first { it.episode == 103 })) { s -> src.read(s * SECTOR, SECTOR) }
            val merged = LightCatalog.merge(emptyList(), FlacMediaTest.catalogFile.readText()).catalog
            val vf = LightCatalog.mapping(merged, d.discId, d.label, d.volume, 103)!!.externalAudioTracks.first { it.id == "fr_vf" }
            val scheduler = FrameScheduler(FlacTimeMap(vf), FrameSkips())
            val shown = HashMap<Long, Boolean>()
            scheduler.onDecision = { videoUs, _, show -> shown[videoUs] = show }
            val frames = ArrayList<Pair<String, Long>>()
            File(out!!).bufferedWriter().use { w ->
                t.cells.forEach { c -> w.write("cell\t${c.cell.firstSector}\t${c.cell.lastVobuStart}\t${c.cell.lastSector}\t${c.outStart}\t${c.duration}\n") }
                demuxEpisode(src, t, object : VideoSink {
                    override fun onFrame(frame: VideoFrame) {
                        val us = frame.pts * 100 / 9
                        val flac = scheduler.onFrame(us, Math.round(frame.duration * 100 / 9.0))
                        frames += "frame\t${frame.pts}\t${frame.duration}\t${frame.type}\t${frame.cell}\t${frame.data.size}\t$flac" to us
                    }
                })
                scheduler.flush()
                frames.forEach { (line, us) -> w.write("$line\t${if (shown.getValue(us)) 1 else 0}\n") }
            }
        }
    }
}
