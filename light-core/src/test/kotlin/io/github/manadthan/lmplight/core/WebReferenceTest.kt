package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.CatalogMerger
import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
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

    /**
     * FEAT-074 A1 — chaque ISO de `LIGHT_EXTRACTS` (index seuls) vu par `LightDisc` : genre, épisodes, titres. A4 — passages de vidéo
     * (`LIGHT_PASSAGES`, « ISO:titre ») : images et sons des 10 000 secteurs du début et du milieu.
     */
    @Test fun exportDiscs() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        val dir = System.getenv("LIGHT_EXTRACTS")?.let(::File)?.takeIf { it.isDirectory }
        assumeTrue("export non demandé", out != null && dir != null)
        fun <T> with(name: String, use: (LightDisc, FileByteSource) -> T): T = FileByteSource(File(dir, "$name.iso")).use { use(LightDisc.open(it, "$name.iso"), it) }
        File("$out.discs").bufferedWriter().use { w ->
            for (f in dir!!.listFiles()!!.filter { it.extension == "iso" }.sortedBy { it.name }) with(f.nameWithoutExtension) { d, _ ->
                w.write("disc\t${f.nameWithoutExtension}\t${d.discId}\t${d.isoLabel}\t${d.volume}\t${d.gtDisc}\t${d.filmDisc?.number}\t${d.usDisc != null}\n")
                d.episodes.forEach { e -> w.write("episode\t${e.number}\t${e.title}\t${e.gt?.let(GtBox::titleOf).orEmpty()}\t${if (e.us != null) d.cells(e).joinToString(" ") { "${it.firstSector}:${it.lastVobuStart}:${it.lastSector}" } else ""}\n") }
                val shown = d.genericTitles().map { it.title }.toSet()
                for (t in d.allTitles()) {
                    val sounds = t.audioTracks.joinToString(" ") { "${it.lang}:${if (it.codec == DvdAudioCodec.AC3) it.streamId else 0}" }
                    val cells = runCatching { d.cells(t.ref) }.getOrDefault(emptyList()).joinToString(" ") { "${it.firstSector}:${it.lastVobuStart}:${it.lastSector}" }
                    w.write("title\t${t.title}\t${t.chapters}\t${t.durationMs}\t${t.aspect}\t${t.isPal}\t$sounds\t${d.dvdSpuTracks(t.ref).joinToString(" ") { it.lang }}\t${t.title in shown}\t${t.film.orEmpty()}\t$cells\t" +
                        "${d.dvdSpuTracks(t.ref).joinToString(" ") { "${it.lang}:${it.streamId}" }}\t${d.spuClutOf(t.ref).joinToString(" ") { (it.toLong() and 0xFFFFFFFFL).toString() }}\n")
                }
            }
        }
        File("$out.passages").bufferedWriter().use { w ->
            for (p in System.getenv("LIGHT_PASSAGES").orEmpty().split(" ").filter { it.isNotEmpty() }) with(p.substringBefore(':')) { d, src ->
                val n = p.substringAfter(':').toInt()
                val ref = d.episodes.firstOrNull { it.us != null && it.episode == n } ?: EpisodeRef(1, n, generic = true)      // 1001 : épisode 1 de la Dragon Box US
                val t = EpisodeTimeline.build(d.cells(ref)) { s -> src.read(s * SECTOR, SECTOR) }
                val total = t.cells.sumOf { it.cell.sectors }
                for (from in listOf(0L, total / 2)) {
                    w.write("passage\t$p\t$from\t${t.duration}\n")
                    // FEAT-077 : sous-titres du DVD, assemblés et décodés par Light
                    val collector = VobSubCollector(d.spuClutOf(ref), VobSubBuffer(100_000))
                    val demux = VobDemuxer(t, object : VideoSink {
                        override fun onFrame(frame: VideoFrame) { w.write("frame\t${frame.pts}\t${frame.duration}\t${frame.type}\t${frame.cell}\t${frame.data.size}\n") }
                    }, { id, _, pts, _, _, length -> w.write("audio\t$id\t$pts\t$length\n") }, collector)
                    demux.resync()
                    var v = from; var left = 10_000L
                    for ((start, count) in t.runsFrom(from)) {
                        var o = 0L
                        while (o < count && left > 0) {
                            val n = minOf(512L, count - o, left).toInt()
                            val b = src.read((start + o) * SECTOR, n * SECTOR)
                            for (i in 0 until n) demux.feed(v++, b, i * SECTOR)
                            o += n; left -= n
                        }
                    }
                    @Suppress("UNCHECKED_CAST")
                    val spus = VobSubBuffer::class.java.getDeclaredField("items").apply { isAccessible = true }.get(collector.buffer) as Collection<TimedSpu>
                    for (x in spus) {
                        val crc = java.util.zip.CRC32()
                        x.image.pixels.forEach { c -> for (shift in intArrayOf(16, 8, 0, 24)) crc.update((c ushr shift) and 0xFF) }
                        w.write("spu\t${x.streamId}\t${x.startMs}\t${x.endMs}\t${x.image.x}\t${x.image.y}\t${x.image.width}\t${x.image.height}\t${crc.value}\n")
                    }
                }
            }
        }
    }

    /** FEAT-074 A3 — `light-web/test/names/` : FLAC et sous-titres de chaque épisode de GT et de quelques titres, sans les VF non recalées. */
    @Test fun exportNames() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        assumeTrue("export non demandé", out != null)
        val dir = File("../light-web/test/names")
        fun lines(name: String) = File(dir, name).readLines().filter { it.isNotEmpty() }
        val flacs = lines("flacs.txt").filter { !it.contains("non_recale") }.map { FlacFile(it, it, 1) }
        val subtitles = lines("srts.txt").map { CloudFile(it, it, 1, null) }
        File("$out.names").bufferedWriter().use { w ->
            fun subs(iso: String, ref: EpisodeRef) = EpisodeSubtitles.forRef(ref, iso, subtitles).entries.sortedBy { it.key }.joinToString(" ") { (l, f) -> "$l=${f.path.replace(' ', '?')}" }
            for (disc in 1..11) for (ref in GtBox.refs(disc)) {
                val tracks = EpisodeTracks.forEpisode(ref.number, null, flacs, emptyList(), gt = true)
                w.write("gt\tDBGT_%02d.iso\t${ref.number}\t${ref.title}\t%s\t%s\n".format(disc, FLACS.joinToString("|") { id -> tracks.firstOrNull { it.id == id }?.file?.name.orEmpty() }, subs("DBGT_%02d.iso".format(disc), ref)))
            }
            for (iso in listOf("DBGT_SP.iso", "DSSD10374.iso", "DSSD10375.ISO", "SERIE_JP_DISC_1.iso", ".iso")) for (t in 1..12) w.write("title\t$iso\t$t\t$t\t|\t${subs(iso, EpisodeRef(t, t, generic = true))}\n")
            for (e in listOf(5, 7, 103)) w.write("dbz\tDBZ_VOL_1.iso\t$e\t3\t|\t${subs("DBZ_VOL_1.iso", EpisodeRef(e, 3))}\n")
        }
    }

    /**
     * FEAT-075 A1, A2 — vrais catalogues des films (`LIGHT_FILMS`, dans le labo) : FLAC de chaque titre, silences, instants du son autour de
     * chaque palier, et images non montrées d'un film de 60 min à 23,976 i/s.
     */
    @Test fun exportFilms() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        val dir = System.getenv("LIGHT_FILMS")?.let(::File)?.takeIf { it.isDirectory }
        assumeTrue("export non demandé", out != null && dir != null)
        val catalog = LightCatalog.merge(dir!!.listFiles()!!.filter { CatalogMerger.isCatalogFileName(it.name) }.sortedBy { it.name }.map { it.name to it.readText() }, null).catalog
        val files = catalog.discs.flatMap { d -> d.episodes.flatMap { e -> e.externalAudioTracks.map { it.audioFile } } }.map { FlacFile(it, it, 1) }
        File("$out.films").bufferedWriter().use { w ->
            for (d in catalog.discs) for (title in 1..4) {
                val found = FilmTracks.forTitle(catalog, d.discId, null, title, files).firstOrNull()
                w.write("film\t${d.discId}\t${d.volumeId}\t$title\t${found?.file?.name ?: ""}\n")
                val map = FlacTimeMap(found?.track ?: continue, silences = true)
                map.silences.forEach { w.write("silence\t${it.flacUs}\t${it.clockUs}\t${it.lengthUs}\n") }
                for ((from, _) in map.segments) for (ms in listOf(-1500L, -1L, 0L, 1L, 700L, 20_000L).map { from + it }.filter { it >= 0 }) {
                    val clock = map.toFlacUs(ms * 1000)
                    w.write("at\t$ms\t$clock\t${map.toVideoUs(clock)}\t${map.fileUs(clock)}\n")
                }
                val hidden = ArrayList<Long>()
                val scheduler = FrameScheduler(map, FrameSkips()).apply { onDecision = { video, _, show -> if (!show) hidden += video } }
                for (k in 0 until 86_314L) scheduler.onFrame(k * 1_001_000 / 24, 41_708)
                scheduler.flush()
                w.write("hidden\t${hidden.joinToString(" ")}\n")
            }
        }
    }

    /** FEAT-076 A1 — `light-web/test/library/` : chaque bibliothèque d'essai (chemin, MD5) rangée par Light : séries, noms, coffrets, images. */
    @Test fun exportLibrary() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        assumeTrue("export non demandé", out != null)
        val store = object : KeyValueStore {
            override fun get(key: String): String? = null
            override fun put(key: String, value: String) = error("lecture seule")
            override fun remove(key: String) = error("lecture seule")
            override fun keys() = emptySet<String>()
        }
        File("$out.library").bufferedWriter().use { w ->
            for (f in File("../light-web/test/library").listFiles()!!.sortedBy { it.name }) {
                val listing = FolderListing(f.readLines().filter { it.isNotEmpty() }.map { l -> l.split("\t").let { DriveEntry(it[0], it[0], 1000, it.getOrNull(1)) } })
                val images = CoverIds(listing.images)
                w.write("library\t${f.name}\n")
                for (s in BoxShelf.mark(SeriesShelf.arrange(LightLibrary.build(listing.isos) { null }, store), store) { images.of(it) }) {
                    w.write("series\t${s.key}\t${s.name}\t" + s.entries.joinToString(" ") { e -> if (e is ShelfEntry.Box) "${e.box.discs.size}" else "1" } + "\n")
                    for (d in s.discs) w.write(listOf("disc", d.isoKey, d.label, d.detail, d.box?.key, d.box?.name, d.box?.number, images.of(d.item),
                        *BoxImage.entries.map { BackCover.find(listing.images, d.item.iso.name, "", null, it)?.path }.toTypedArray()).joinToString("\t") { it?.toString() ?: "" } + "\n")
                }
            }
        }
    }

    private class Memory : KeyValueStore {
        val all = HashMap<String, String>()
        override fun get(key: String) = all[key]
        override fun put(key: String, value: String) { all[key] = value }
        override fun remove(key: String) { all.remove(key) }
        override fun keys(): Set<String> = all.keys
    }
    private val CHAPTERS = listOf(listOf(0L, 109_109, 761_427, 1_352_684, 1_448_780) to 1_479_978L, listOf(0L, 20_000, 700_000, 1_300_000, 1_500_000) to 1_530_000L, listOf(0L) to 2_780_000L,
        listOf(0L, 90_000, 1_200_000) to 1_320_000L, listOf(0L, 90_000, 700_000, 1_300_000, 1_460_500, 1_470_000) to 1_500_000L)

    /** FEAT-078 A1 — chapitres des disques, points gardés, « Vu », avancement et filtres de Light. */
    @Test fun exportProgress() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        val dir = System.getenv("LIGHT_EXTRACTS")?.let(::File)?.takeIf { it.isDirectory }
        assumeTrue("export non demandé", out != null && dir != null)
        File("$out.progress").bufferedWriter().use { w ->
            for (f in dir!!.listFiles()!!.filter { it.extension == "iso" }.sortedBy { it.name }) FileByteSource(f).use { src ->
                val d = LightDisc.open(src, f.name)
                for (e in d.episodes) w.write("episode\t${f.nameWithoutExtension}\t${e.number}\t${e.episode}\t${d.cellChapters(e).joinToString(" ")}\n")
                for (t in d.allTitles()) runCatching { d.cellChapters(t.ref) }.onSuccess { w.write("title\t${f.nameWithoutExtension}\t${t.title}\t${t.title}\t${it.joinToString(" ")}\n") }
            }
            for ((starts, end) in CHAPTERS) {
                val c = EpisodeChapters(starts, end)
                for (at in listOf(0L, 9_999, 10_000, 100_000, c.previewStartMs - 1, c.previewStartMs, end)) {
                    val seen = WatchedStore(Memory(), "d").update(103, at, c)
                    w.write("point\t${starts.joinToString(" ")}\t$end\t$at\t${ResumeStore.keeps(at, c)}\t$seen\n")
                }
            }
            val known = mapOf("DBZ_VOL_18.iso" to KnownDisc(18, "DBZ_VOL_18", "a"), "DBZ_VOL_19.iso" to null, "DBGT_03.iso" to KnownDisc(null, "DBGT_03", "b"), "Film.iso" to KnownDisc(null, "FILM", "c"))
            for ((seen, points) in listOf(emptyList<Int>() to emptyList<Int>(), listOf(0) to emptyList(), listOf(0, 1, 2, 3, 4, 5) to emptyList(), emptyList<Int>() to listOf(2), listOf(0, 1) to listOf(5))) {
                val store = Memory()
                val items = LightLibrary.build(known.keys.map { CloudIso(CloudObject(it, 1000, null), it, null, null) }) { known[it.name] }
                for (i in items) i.known?.discId?.let { id ->
                    val keys = i.progressKeys.toList()
                    seen.forEach { WatchedStore(store, id).mark(keys[it]) }
                    points.forEach { ResumeStore(store, id).save(keys[it], 60_000, EpisodeChapters(listOf(0), 1_000_000), "fr_vf") }
                }
                for (i in items) {
                    val p = VolumeProgress.compute(i, store)
                    w.write("volume\t${i.iso.name}\t${i.known?.discId}\t${if (i.recognized) i.progressKeys.joinToString(" ") else ""}\t${seen.joinToString(" ")}\t${points.joinToString(" ")}\t" +
                        "${p.watchedCount}\t${p.totalCount}\t${p.hasResume}\t${LibrarySearch.matchesFilter(i, LibraryFilter.IN_PROGRESS, false, p)}\t${LibrarySearch.matchesFilter(i, LibraryFilter.UNWATCHED, false, p)}\n")
                }
            }
        }
    }

    /** FEAT-079 A1 — sauts de chapitre, « Passer l'intro », gestes et minuteur de Light. */
    @Test fun exportComfort() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        assumeTrue("export non demandé", out != null)
        File("$out.comfort").bufferedWriter().use { w ->
            for ((starts, end) in CHAPTERS) {
                val c = EpisodeChapters(starts, end)
                w.write("chapters\t${starts.joinToString(" ")}\t$end\n")
                for (at in (0L..end step 7_300) + starts.flatMap { listOf(it - 2_000, it - 1, it, it + 1_499, it + 1_500, it + 2_999, it + 3_000) }.filter { it in 0..end }) {
                    val s = SkipSegmentRule.promptAt(at, c)
                    w.write("at\t$at\t${c.indexAt(at)}\t${Jumps.previousChapter(at, c)}\t${Jumps.nextChapter(at, c)}\t${s?.label}\t${s?.targetMs}\n")
                }
            }
            // touchers : « x en % de la largeur @ instant (ms) » ; réponse après chacun
            for (taps in listOf("10@0 10@200", "10@0 10@301", "90@0 90@250 90@900 90@1500 90@2300", "90@0 10@100 10@200", "50@0 50@100", "90@0 90@200 10@400 10@600", "10@0 10@250 50@400 10@600 10@1400 10@1500")) {
                val g = PlayerGestureEngine()
                val said = taps.split(" ").map { it.split("@").map(String::toLong) }.map { (x, t) ->
                    g.onDown(x * 8f, 200f, 800f, 400f, .5f, .5f)
                    when (val a = g.onUp(x * 8f, 200f, 800f, t)) { is GestureAction.DoubleTapSeek -> "${a.cumulativeSec}"; else -> "hud" }
                }
                w.write("taps\t$taps\t${said.joinToString(" ")}\n")
            }
            for (o in SleepTimerOption.entries) for (at in listOf(0L, 1, 60_000, 14 * 60_000, 15 * 60_000 - 1, 15 * 60_000, 60 * 60_000)) {
                val s = SleepTimerState().apply { set(o, 1_000) }
                w.write("sleep\t${o.minutes}\t${o.label}\t$at\t${s.isExpired(1_000 + at)}\t${s.badgeLabel(1_000 + at)}\n")
            }
        }
    }
}
