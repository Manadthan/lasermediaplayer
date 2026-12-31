package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.CatalogMerger
import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.FileByteSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import io.github.manadthan.lmpplus.progress.*
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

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
                    w.write("title\t${t.title}\t${t.chapters}\t${t.durationMs}\t${t.aspect}\t${t.isPal}\t$sounds\t${d.dvdSpuTracks(t.ref).joinToString(" ") { it.lang }}\t${t.title in shown}\t${t.name.orEmpty()}\t$cells\t" +
                        "${d.dvdSpuTracks(t.ref).joinToString(" ") { "${it.lang}:${it.streamId}" }}\t${d.spuClutOf(t.ref).joinToString(" ") { (it.toLong() and 0xFFFFFFFFL).toString() }}\t" +
                        "${t.detail.orEmpty()}\t${(1..t.chapters).mapNotNull { c -> d.chapterName(t.ref, c)?.let { "$c=$it" } }.joinToString("|")}\n")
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
    /** FEAT-081 — CD inventés : lecture d'`album.json`, images, coffrets, file et reprise. */
    @Test fun exportCds() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        assumeTrue("export non demandé", out != null)
        val discs = inventedCds()
        val memory = HashMap<String, String>()
        val store = object : KeyValueStore {
            override fun get(key: String) = memory[key]
            override fun put(key: String, value: String) { memory[key] = value }
            override fun remove(key: String) { memory.remove(key) }
        }
        File("$out.cds").bufferedWriter().use { w ->
            for (d in discs) {
                w.write(listOf("cd", d.id, d.title, d.artist, d.year, d.readable, d.discNumber, d.discTitle).joinToString("\t", "", "\n"))
                d.tracks.forEach { w.write(listOf("piste", it.number, it.title, it.artist, it.durationMs, it.file?.key).joinToString("\t", "", "\n")) }
                w.write(CdImage.entries.joinToString("\t", "images\t", "\n") { k -> d.images[k].orEmpty().joinToString(" ") { it.key } })
                val q = CdQueue(d)
                w.write(d.tracks.indices.joinToString(" ", "file\t", "\n") { t ->
                    val at = q.startAt(t)
                    if (at == null) "-" else listOf(q.trackAt(at), q.next(at)?.let(q::trackAt), q.trackAt(q.previous(at, 3_000)), q.trackAt(q.previous(at, 3_001))).joinToString(":")
                })
                val resume = CdResumeStore(store)
                w.write(d.tracks.indices.flatMap { t -> listOf(0L, 4_999L, 5_000L, 59_999L, 60_000L).map { t to it } }.joinToString(" ", "reprise\t", "\n") { (t, ms) ->
                    resume.clear(d); resume.save(d, t, ms); resume.get(d)?.let { "${it.track}:${it.positionMs}" } ?: "-"
                })
            }
            for (e in CdShelf.arrange(discs, store)) w.write(when (e) {
                is CdEntry.One -> "case\t${e.cd.id}\t${e.cd.title}\n"
                is CdEntry.Box -> "coffret\t${e.discs.joinToString(" ") { "${it.number}:${it.cd.id}" }}\t${e.title}\n"
            })
        }
    }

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

    /**
     * FEAT-110 A1, A2 — `light-web/test/home/cas.txt` : ce que montrent la grille, la liste et la recherche, pour chaque filtre et chaque tri.
     * L'avancement passe par les vrais [WatchedStore], [ResumeStore] et [VolumeProgress].
     */
    @Test fun exportHome() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        assumeTrue("export non demandé", out != null)
        val lines = File("../light-web/test/home/cas.txt").readLines().filter { it.isNotEmpty() && !it.startsWith("#") }.map { it.split("\t") }
        val starts = lines.indices.filter { lines[it][0] == "L" }
        fun nums(s: String) = if (s == "-") emptyList() else s.split(" ").map { it.toInt() }
        File("$out.home").bufferedWriter().use { w ->
            starts.forEachIndexed { i, from ->
                val ops = lines.subList(from, starts.getOrElse(i + 1) { lines.size })
                val listing = FolderListing(File("../light-web/test/library", ops[0][1]).readLines().filter { it.isNotEmpty() }.map { l -> l.split("\t").let { DriveEntry(it[0], it[0], 1000, it.getOrNull(1)) } })
                val store = Memory()
                val all = ops.groupBy({ it[0] }, { it.drop(1) })
                fun of(op: String) = all[op].orEmpty()
                val opened = of("O").associate { (iso, id) -> iso to KnownDisc(LightLibrary.volumeOfName(iso.substringAfterLast('/')), "", id) }
                val items = LightLibrary.build(listing.isos) { opened[it.key] }
                for ((iso, id, seen, begun) in of("O")) {
                    val item = items.first { it.iso.key == iso }
                    fun key(n: Int) = if (item.us != null) item.progressKeys.first { it % 1000 == n } else n
                    nums(seen).forEach { WatchedStore(store, id).mark(key(it)) }
                    nums(begun).forEach { ResumeStore(store, id).save(key(it), 60_000, EpisodeChapters(listOf(0), 1_000_000), "x") }
                }
                val images = CoverIds(listing.images)
                val series = BoxShelf.mark(SeriesShelf.arrange(items, store), store) { images.of(it) }
                val added = of("C").associate { it[0] to (it[2].toLongOrNull() ?: 0) }
                of("C").filter { it[1] != "-" }.forEach { store.put("cd_resume|${it[0]}", it[1]) }
                val resumes = CdResumeStore(store)
                fun dates(op: String) = of(op).associate { it[0] to it[1].toLong() }
                val played = dates("P"); val arrived = dates("A"); val pinned = of("K").map { it[0] }; val ids = of("I").associate { it[0] to it[1] }
                val home = HomeShelf(series, CdShelf.arrange(inventedCds().map { it.copy(addedMs = added[it.id] ?: 0) }, store), HomeFacts(
                    state = { DiscState.of(VolumeProgress.compute(it.item, store), null) }, touched = { VolumeProgress.compute(it.item, store).isTouched }, pinned = { it.isoKey in pinned },
                    playedAt = { played[it.isoKey] ?: 0 }, addedAt = { arrived[it.isoKey] ?: 0 }, driveDiscId = { ids[it.isoKey] }, cdStarted = { resumes.get(it) != null }, cdPlayedAt = resumes::playedAt))
                fun write(r: HomeResult) {
                    fun case(kind: String, c: HomeCase, id: String) = w.write(listOf(kind, c.title, c.subtitle, c.discCount, c.inProgress, c.unwatched, c.pinned, id).joinToString("\t", "", "\n"))
                    r.dvds.forEach { case("dvd", it, it.discs[0].isoKey) }
                    r.cds.forEach { case("cd", it, it.discs[0].id) }
                    r.episodes.forEach { w.write("episode\t${it.title}\t${it.place}\t${it.disc.isoKey}\n") }
                }
                w.write("accueil\t${ops[0][1]}\n")
                for ((k, kind) in HomeKind.entries.zip(listOf("all", "dvd", "cd"))) for ((s, status) in (listOf(null) + HomeStatus.entries).zip(listOf("null", "going", "unseen", "kept"))) {
                    val f = HomeFilter(k, s)
                    for ((o, sort) in HomeSort.entries.zip(listOf("name", "played", "added"))) { w.write("montre\t$kind\t$status\t$sort\t${home.count(f)}\n"); write(home.show(f, o)) }
                    for ((q) in of("Q")) { w.write("cherche\t$kind\t$status\t$q\t${home.count(f, q)}\n"); write(home.show(f, HomeSort.NAME, q)) }
                }
            }
        }
    }

    private fun inventedCds(): List<CdDisc> {
        val rows = Json.parseToJsonElement(File("../light-web/test/cds/cds.json").readText()).jsonArray.map { it.jsonObject }
        fun JsonObject.text(k: String) = getValue(k).jsonPrimitive.content
        return rows.map { r ->
            val path = "CD/${r.text("name")}/"
            val files = r.getValue("files").jsonArray.map { it.jsonObject }.associate { f -> f.text("name").let { it to CloudFile(f.text("id"), path + it, f.text("size").toLong(), null) } }
            CdLibrary.disc(CdFolder(path, files.getValue("album.json"), files), r.text("json"))
        }
    }

    /** FEAT-082 — suites de choix de rangement (test/order/choix.txt) : l'accueil et les choix gardés après chacun. */
    @Test fun exportOrder() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        assumeTrue("export non demandé", out != null)
        File("$out.order").bufferedWriter().use { w ->
            var store = Memory()
            var listing = FolderListing(emptyList())
            for (line in File("../light-web/test/order/choix.txt").readLines().filter { it.isNotEmpty() }) {
                val o = line.split("\t")
                if (o[0] == "L") {
                    store = Memory()
                    listing = FolderListing(File("../light-web/test/library", o[1]).readLines().filter { it.isNotEmpty() }.map { l -> l.split("\t").let { DriveEntry(it[0], it[0], 1000, it.getOrNull(1)) } })
                }
                val images = CoverIds(listing.images)
                fun home() = BoxShelf.mark(SeriesShelf.arrange(LightLibrary.build(listing.isos) { null }, store), store) { images.of(it) }
                fun series(key: String) = home().first { it.key == key }
                val boxes = BoxStore(store)
                when (o[0]) {
                    "rename" -> SeriesStore(store).rename(series(o[1]), o[2], DiscNaming.valueOf(o[3]))
                    "reset" -> SeriesStore(store).reset(series(o[1]))
                    "move" -> SeriesStore(store).move(o[1], o[2].takeIf { it != "-" })
                    "separate" -> boxes.separate(o[1].split(" "))
                    "clear" -> boxes.clear(o[1].split(" "))
                    "pair" -> boxes.pair(o[1], o[2].toInt(), o[3], o[4].toInt())
                    "join" -> boxes.join(o[1], o[2], o[3].toInt())
                }
                w.write("choix\t${line.replace("\t", "|")}\n")
                store.all.toSortedMap().forEach { (k, v) -> w.write("garde\t$k\t$v\n") }
                for (s in home()) {
                    w.write("series\t${s.key}\t${s.name}\t${s.naming}\n")
                    for (d in s.discs) w.write(listOf("disc", d.isoKey, d.label, d.detail, d.box?.key, d.box?.name, d.box?.number).joinToString("\t") { it?.toString() ?: "" } + "\n")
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
            for ((starts, end) in CHAPTERS) for (generic in listOf(false, true)) {
                val c = EpisodeChapters(starts, end, generic)
                for (at in listOf(0L, 9_999, 10_000, 100_000, c.previewStartMs - 1, c.previewStartMs, end)) {
                    val seen = WatchedStore(Memory(), "d").update(103, at, c)
                    w.write("point\t${starts.joinToString(" ")}\t$end\t$at\t${ResumeStore.keeps(at, c)}\t$seen\t$generic\n")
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

    /** FEAT-080 A1 : choix de trame, images entières, image d'avant, grain et piqué, sur des suites tirées au sort (graine fixe). */
    @Test fun exportFields() {
        val out = System.getenv("LIGHT_WEB_REFERENCE")
        assumeTrue("LIGHT_WEB_REFERENCE", out != null)
        val r = java.util.Random(80); val lines = ArrayList<String>()
        fun near(v: Int, by: Int) = (v + r.nextInt(2 * by + 1) - by).coerceAtLeast(0)
        for (scene in 0 until 12) {
            // votes : 0 film en PAL à cheval, 1 vrai entrelacé, 2 Kai, 3 presque fixe
            val chooser = FieldChooser(); val grid = ByteBuffer.allocate(48 * 36); val history = FieldHistory(); val grain = GrainHistory()
            val times = ArrayList<Long>(); var t = 0L; var kind = scene % 4
            lines += "scene"
            for (i in 0 until 700) {
                if (r.nextInt(160) == 0) kind = r.nextInt(4)
                if (r.nextInt(300) == 0) { chooser.reset(); times.clear(); t += 5_000_000; lines += "reset" }
                val step = if (r.nextInt(60) == 0) 120_000L else 40_000L
                t += step
                val n = near(400, 200) + 1
                val v = if (r.nextInt(50) == 0) null else when (kind) {
                    0 -> { val up = (i / 12) % 2 == 0; val a = near(n * 6 / 10, 40); val b = near(n / 10, 20); FieldVotes(if (up) b else a, if (up) a else b, n, near(200, 60), near(60, 40), near(8, 8)) }
                    1 -> FieldVotes(near(n / 8, 20), near(n / 8, 20), n, near(200, 90), near(40, 40), near(120, 60))
                    2 -> FieldVotes(near(n * 7 / 10, 40), near(5, 5), n, near(180, 90), near(150, 30), near(2, 3))
                    else -> FieldVotes(near(10, 10), near(10, 10), n, near(6, 6), near(5, 5), 0)
                }
                chooser.onDecoded(t, v); times += t
                val at = times.getOrNull(times.size - 1 - 11 - r.nextInt(3)) ?: times.first()
                val bottom = chooser.keepBottom(at); val whole = chooser.wholeFrames.whole(at)
                lines += "votes\t$t\t${v?.run { "$inside $across $detailed $moving $movingInside $combed" } ?: "-"}\t$at\t$bottom\t$whole\t${chooser.wholeFrames.proven}"
            }
            // contours : disque net, mou, douteux
            val soft = SoftEdges()
            for (i in 0 until 500) {
                val mou = (i / 120 + scene) % 3
                val e = if (r.nextInt(12) == 0) null else IntArray(2 * SoftEdges.BUCKETS).also { a ->
                    repeat(near(9, 8)) { a[near(if (mou == 1) 34 else if (mou == 2) 26 else 18, 6).coerceAtMost(59)]++; a[60 + near(18, 5).coerceAtMost(59)]++ }
                }
                soft.onDecoded(e); val eligible = r.nextInt(40) != 0; soft.onImage(eligible)
                lines += "edges\t${e?.joinToString(" ") ?: "-"}\t$eligible\t${soft.strength}"
            }
            // images de 48 × 36 : plan fixe, mouvement, coupe, trou, plan sombre
            var plan = r.nextInt(1000); var dark = false; var us = 0L; var interlaced = true
            for (i in 0 until 60) {
                val what = r.nextInt(12)
                if (what == 0) { plan = r.nextInt(1000); dark = r.nextBoolean() }
                if (what == 1) interlaced = !interlaced
                us += if (what == 2) 120_000 else 40_000
                val move = if (what == 3) 5 else 0
                for (y in 0 until 36) for (x in 0 until 48) {
                    val v = if (dark) 16 + ((x / 7 + y / 5 + plan) * 37) % 12 else ((x + move) / 6 * 53 + y / 4 * 31 + plan * 17) % 220 + 16
                    grid.put(y * 48 + x, near(v, 2).coerceAtMost(255).toByte())
                }
                if (what == 4) grain.onSeek(); if (what == 5) grain.forget()
                val follows = history.onFrame(us, interlaced, 48, 36, grid, 48)
                grain.onFrame(us, !interlaced, 48, 36, grid, 48)
                val active = r.nextInt(15) != 0
                lines += "image\t$us\t$interlaced\t$what\t$active\t$follows\t${grain.step(active)}\t${grain.step(active)}\t${java.util.Base64.getEncoder().encodeToString(grid.array())}"
            }
        }
        File("$out.fields").writeText(lines.joinToString("\n", postfix = "\n"))
    }

    /** FEAT-085 A1 — deux appareils et Plus, au hasard : base, avancement local, nuage → document daté, fusionné, et ce que Light en garde. */
    @Test fun sync() {
        val out = System.getenv("LIGHT_WEB_REFERENCE"); assumeTrue(out != null)
        val r = kotlin.random.Random(85); val ids = listOf("a1b2c3d4e5f60718", "00ff00ff00ff00ff").map(ProgressKeys::dvd); val tracks = listOf("fr_vf", "dvd:128", "")
        fun <T> maybe(p: Int, f: () -> T): T? = if (r.nextInt(100) < p) f() else null
        fun time() = r.nextLong(1, 6) * 1_000
        fun who() = listOf("light", "rp6", "web").random(r)
        fun ms() = listOf(5_000L, 60_000L, 120_000L, 754_000L).random(r)
        fun local() = ids.mapNotNull { id -> maybe(75) { id to DiscPoints((103..105).mapNotNull { e -> maybe(50) { e to (ms() to tracks.random(r)) } }.toMap(), (103..105).filter { r.nextBoolean() }.toSet()) } }.toMap()
        fun doc() = ProgressDoc(devices = mapOf("rp6" to "RP6"), discs = ids.mapNotNull { id -> maybe(80) { id to DiscProgress(
            (listOf("", "v2") + (103..105).map { "ep$it" }).mapNotNull { s -> maybe(50) { s to Stamped(maybe(75) { ResumeData(3, ms(), listOf(0L, 9L).random(r), tracks.random(r), if (s.isEmpty()) listOf("a", "b") else emptyList()) }, time(), who()) } }.toMap(),
            maybe(70) { Stamped(maybe(80) { BookmarkData(r.nextInt(103, 106), listOf(0, 5).random(r), ms()) }, time(), who()) },
            (103..105).mapNotNull { e -> maybe(50) { "$e" to WatchMark(r.nextInt(4) > 0, time(), who()) } }.toMap()) } }.toMap())
        fun json(d: ProgressDoc) = String(ProgressCodec.encode(d))
        fun json(l: Map<String, DiscPoints>) = l.entries.joinToString(",", "{", "}") { (k, d) ->
            val points = d.points.entries.joinToString(",") { (e, p) -> """"$e":{"ms":${p.first},"track":"${p.second}"}""" }
            """"$k":{"points":{$points},"seen":[${d.seen.sorted().joinToString(",")}]}"""
        }
        File("$out.sync").printWriter().use { w -> repeat(1_500) {
            val base = doc(); val here = local(); val cloud = doc(); val now = r.nextLong(3, 9) * 1_000
            val stamped = LightProgressRules.stamp(base, here, now, "web", "iPhone"); val merged = LightProgressRules.settle(ProgressMerge.merge(stamped, cloud))
            assertEquals("stable", merged, LightProgressRules.settle(ProgressMerge.merge(merged, merged)))
            w.println(listOf(json(base), json(here), json(cloud), "$now", json(stamped), json(merged), json(LightProgressRules.local(merged))).joinToString("\t"))
        } }
    }
}
