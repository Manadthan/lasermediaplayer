package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.CatalogMerger
import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * FEAT-070 A2 — référence pour les tests de `light-web/` : cellules et images de l'ép. 103 vues par light-core, avec leur
 * instant dans le FLAC de la VF (µs) et « 1 » si l'image est présentée ; FEAT-073 A2 : puis les mêmes pour la JP TV.
 * FEAT-071 A1 : aussi l'identifiant du disque et l'instant des paquets du son du DVD ; A4 (et FEAT-073 A1) : VF et JP TV des catalogues d'essai.
 * FEAT-072 A1, A2 : sous-titres d'essai. Écrit seulement si `LIGHT_WEB_REFERENCE` (fichier de sortie) est défini et que l'ISO est fourni (`-Plight.iso`).
 */
class WebReferenceTest {
    private val FLACS = listOf("fr_vf", "jp_broadcast_tv")

    @Test fun export() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        assumeTrue("export non demandé", out != null && iso != null)
        FileByteSource(iso!!).use { src ->
            val d = LightDisc.open(src)
            val t = EpisodeTimeline.build(d.cells(d.episodes.first { it.episode == 103 })) { s -> src.read(s * SECTOR, SECTOR) }
            val merged = LightCatalog.merge(emptyList(), FlacMediaTest.catalogFile.readText()).catalog
            val tracks = LightCatalog.mapping(merged, d.discId, d.label, d.volume, 103)!!.externalAudioTracks
            val shown = listOf(HashMap<Long, Boolean>(), HashMap())
            val schedulers = FLACS.mapIndexed { i, id ->
                FrameScheduler(FlacTimeMap(tracks.first { it.id == id }), FrameSkips()).apply { onDecision = { videoUs, _, show -> shown[i][videoUs] = show } }
            }
            val frames = ArrayList<Pair<String, Long>>()
            val instants = ArrayList<List<Long>>()
            File(out!!).bufferedWriter().use { w ->
                w.write("disc\t${d.discId}\n")
                val dvd = d.dvdAudioTracks(d.episodes.first { it.episode == 103 }).first { it.lang == "ja" }
                val audio = VobDemuxer(t, object : VideoSink { override fun onFrame(frame: VideoFrame) {} },
                    { id, _, pts, _, _, length -> if (id == dvd.streamId) w.write("audio\t$pts\t$length\n") })
                var v = 0L
                for ((start, count) in t.runsFrom(0)) for (from in 0 until count step 512) {
                    val n = minOf(512L, count - from).toInt()
                    val b = src.read((start + from) * SECTOR, n * SECTOR)
                    for (i in 0 until n) audio.feed(v++, b, i * SECTOR)
                }
                t.cells.forEach { c -> w.write("cell\t${c.cell.firstSector}\t${c.cell.lastVobuStart}\t${c.cell.lastSector}\t${c.outStart}\t${c.duration}\n") }
                demuxEpisode(src, t, object : VideoSink {
                    override fun onFrame(frame: VideoFrame) {
                        val us = frame.pts * 100 / 9
                        val flac = schedulers.map { it.onFrame(us, Math.round(frame.duration * 100 / 9.0)) }
                        frames += "frame\t${frame.pts}\t${frame.duration}\t${frame.type}\t${frame.cell}\t${frame.data.size}" to us
                        instants += flac
                    }
                })
                schedulers.forEach { it.flush() }
                frames.forEachIndexed { k, (line, us) -> w.write(line + shown.indices.joinToString("", postfix = "\n") { "\t${instants[k][it]}\t${if (shown[it].getValue(us)) 1 else 0}" }) }
            }
        }
    }

    /** FEAT-071 A4 — `light-web/test/catalogs/` : pour chaque question (disque, étiquette, volume, épisode), la VF et la JP TV de Light, et leurs paliers ; puis le catalogue de Plus seul. */
    @Test fun exportCatalogs() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        assumeTrue("export non demandé", out != null)
        val dir = File("../light-web/test/catalogs")
        val drive = dir.listFiles()!!.filter { CatalogMerger.isCatalogFileName(it.name) }.sortedBy { it.name }.map { it.name to it.readText() }
        val catalog = LightCatalog.merge(drive, FlacMediaTest.catalogFile.readText()).catalog
        val files = File(dir, "files.txt").readLines().filter { it.isNotEmpty() }.map { FlacFile(it, it, 1) }
        fun answers(q: String, catalog: DvdCatalog, files: List<FlacFile>): List<String> {
            val (id, label, volume, episode) = q.split("\t")
            val tracks = EpisodeTracks.forEpisode(episode.toInt(), LightCatalog.mapping(catalog, id, label, volume.toInt(), episode.toInt()), files, emptyList())
            return FLACS.map { flac ->
                "$q\t$flac\t" + (tracks.firstOrNull { it.id == flac }
                    ?.let { "${it.file.name}\t${if (it.fromCatalog) 1 else 0}\t" + it.timeMap().segments.joinToString(" ") { (a, b) -> "$a:$b" } } ?: "aucune")
            }
        }
        val plus = LightCatalog.merge(emptyList(), FlacMediaTest.catalogFile.readText()).catalog
        val plusFiles = plus.discs.flatMap { d -> d.episodes.flatMap { e -> e.externalAudioTracks.map { FlacFile(it.audioFile, it.audioFile, 1) } } }
        File("$out.catalogs").writeText((File(dir, "questions.tsv").readLines().filter { it.isNotEmpty() }.flatMap { answers(it, catalog, files) } +
            plus.discs.flatMap { d -> d.episodes.map { it.episode }.distinct().flatMap { answers("\t\t${d.volumeNumber}\t$it", plus, plusFiles) } })
            .joinToString("\n", postfix = "\n"))
    }

    /** FEAT-072 A1, A2 — `light-web/test/subtitles/` : répliques de chaque fichier, puis fichier retenu par épisode et par langue. */
    @Test fun exportSubtitles() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        assumeTrue("export non demandé", out != null)
        val dir = File("../light-web/test/subtitles")
        File("$out.subtitles").bufferedWriter().use { w ->
            for (f in dir.listFiles()!!.filter { it.extension in EpisodeSubtitles.READABLE }.sortedBy { it.name }) {
                val p = SrtParser.parse(f.readBytes())
                w.write("${f.name}\t${p.charset}\t${p.ignored}\n")
                p.cues.forEach { w.write("${it.startMs}\t${it.endMs}\t${it.text.replace("\n", "|")}\n") }
                val track = SubtitleTrack("", p.cues)
                w.write((0L..25_000L step 250).joinToString(" ", "à\t", "\n") { "${track.textAt(it)?.length ?: 0}" })
            }
            val files = File(dir, "names.txt").readLines().filter { it.isNotEmpty() }.map { CloudFile(it, it, 1, null) }
            for (e in 1..291) EpisodeSubtitles.forEpisode(e, files).forEach { (lang, f) -> w.write("$e\t$lang\t${f.path}\n") }
        }
    }
}
