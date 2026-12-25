package io.github.manadthan.lmpplus.cd

import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.CopyCancelledException
import io.github.manadthan.lmpplus.stream.CopyPausedException
import io.github.manadthan.lmpplus.stream.DiscGoneException
import io.github.manadthan.lmpplus.stream.DriveChunkSender
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveReadException
import io.github.manadthan.lmpplus.stream.NetworkRetry
import io.github.manadthan.lmpplus.stream.ReadTrouble
import io.github.manadthan.lmpplus.stream.TooManyUnreadableException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Le son d'un CD dans le lecteur : la bibliothèque native dans l'appli, un faux dans les tests. */
interface CdDevice : AutoCloseable {
    /** [count] secteurs audio de 2 352 octets à [lba] dans [out] ; renvoie le nombre lu, ou un statut liblaser négatif. */
    fun read(lba: Int, count: Int, out: ByteArray): Int
    override fun close()
}

/**
 * FEAT-060 — copie d'un CD audio vers Google Drive : `CD/<Artiste> - <Album>/`, un FLAC par piste, `cover.jpg`, puis
 * `album.json` en dernier. Une piste à la fois : lue et encodée dans un fichier temporaire de [workDir], puis envoyée.
 *
 * Chaque fichier envoyé porte la propriété Drive [OWNER] (identifiant du CD). Elle sert à retrouver un CD déjà copié même si
 * son dossier a été renommé, et à ne jamais remplacer ni effacer un fichier posé par l'utilisateur (S10 : illustrations).
 *
 * Reprise (S3) : les pistes envoyées sont notées dans [stateDir] ; la copie repart de la première qui manque. Annulation ou
 * échec définitif : les fichiers créés par cette copie sont effacés. [log] : étapes, sans titre, nom de fichier ni jeton.
 */
class CdCopy(
    private val client: DriveClient,
    private val stateDir: File,
    private val workDir: File,
    private val toc: CdToc,
    private val names: CdNames,
    private val cover: File? = null,
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    private val tries: Int = 3,
    private val maxUnreadableRatio: Double = 0.01,
    /** FEAT-063 — attente et nouveaux essais après une coupure, une fois la copie lancée. */
    private val retry: NetworkRetry = NetworkRetry.none(),
    private val log: (String) -> Unit = {},
) {
    init { require(chunkSize >= DriveClient.UPLOAD_UNIT && chunkSize % DriveClient.UPLOAD_UNIT == 0) { "taille de bloc invalide" } }

    data class Result(
        override val key: String,
        val album: CdAlbum,
        override val resumed: Boolean,
        override val dataSkipped: Boolean,
    ) : CloudCopy.Outcome {
        override val unreadableSectors get() = album.tracks.sumOf { it.unreadable.toLong() }
        override val audioCd get() = true
    }

    /** Piste en cours (de 1 à n) et nombre de pistes ; lu par l'écran pendant [run]. */
    @Volatile var track: Pair<Int, Int> = 0 to toc.tracks.size
        private set

    private val total = toc.sectors * CD_SECTOR
    private val owner = mapOf(OWNER to toc.id)

    /** Reprise, déjà copié, ou nouvelle copie ; ne crée rien sur Drive. */
    fun plan(): CloudCopy.Plan {
        val root = root() ?: return fresh(null).also { stateFile.delete() }
        val folders = client.folders(root)
        var st = state()
        if (st != null && folders.none { it.id == st!!.folderId }) { stateFile.delete(); st = null }
        if (st != null) {
            val kept = kept(st)
            if (kept != st) save(kept)
            return CloudCopy.Plan.Resume(kept.folderName, doneBytes(kept), total)
        }
        folderOfDisc(folders)?.let { return CloudCopy.Plan.AlreadyCopied(it.name) }
        return fresh(folders)
    }

    /**
     * Copie [disc] selon [plan] ; [CloudCopy.Plan.AlreadyCopied] = recopier dans le même dossier, fichiers de l'appli remplacés.
     * Mêmes règles que la copie de DVD : [cancelled], [paused], [onLimit] (plus de 1 % illisible) demandé une seule fois.
     */
    fun run(
        disc: CdDevice,
        plan: CloudCopy.Plan,
        progress: CloudCopy.Progress = CloudCopy.Progress { _, _, _ -> },
        cancelled: () -> Boolean = { false },
        paused: () -> Boolean = { false },
        trouble: ReadTrouble = ReadTrouble(),
        onLimit: (ReadTrouble) -> Boolean = { false },
    ): Result {
        var st = state()?.takeIf { plan is CloudCopy.Plan.Resume } ?: begin(plan)
        val before = st.done.sumOf { it.unreadable }
        val maxBad = (toc.sectors * maxUnreadableRatio).toLong()
        val reader = Reader(disc, trouble, before, maxBad, onLimit)
        val stop = {
            if (cancelled()) throw CopyCancelledException(doneBytes(st) / CD_SECTOR)
            if (paused()) throw CopyPausedException(doneBytes(st) / CD_SECTOR)
        }
        val temp = File(workDir.apply { mkdirs() }, "cd-track.flac")
        try {
            for ((i, t) in toc.tracks.withIndex()) {
                if (st.done.any { it.number == t.number }) continue
                stop()
                track = i + 1 to toc.tracks.size
                val base = doneBytes(st)
                val size = t.sectors.toLong() * CD_SECTOR
                val bad0 = trouble.count
                val t0 = System.nanoTime()
                val report = { part: Long -> progress.update(base + part, total, (before + trouble.count).toLong()) }
                encode(reader, i, t, temp, st.names, stop) { sectors -> report(sectors.toLong() * CD_SECTOR / 2) }
                val t1 = System.nanoTime()
                val file = st.names.file(i, t.number)
                val length = temp.length()
                val sent = upload(st, file, temp, stop) { bytes -> report(size / 2 + size * bytes / length / 2) }
                val lost = trouble.count - bad0
                st = st.copy(done = st.done + Done(t.number, file, sent.first, lost, sent.second), pending = null)
                save(st)
                report(size)
                log("piste ${i + 1}/${toc.tracks.size} : ${t.sectors} secteurs lus en ${ms(t1 - t0)} ms, " +
                    "${length / 1024} Kio envoyés en ${ms(System.nanoTime() - t1)} ms" + if (lost > 0) ", $lost illisibles" else "")
            }
            stop()
            // toutes les pistes sont envoyées : annuler pendant une coupure garde l'état, la relance finira
            return retry.run({ if (cancelled() || paused()) throw CopyPausedException(doneBytes(st) / CD_SECTOR) }) { finish(st) }
        } catch (e: CopyCancelledException) {
            abort(); throw e
        } catch (e: TooManyUnreadableException) {
            abort(); throw e
        } finally {
            temp.delete()
        }
    }

    /** Efface ce qui a été envoyé par la copie interrompue (« Recommencer »). */
    fun discard() = abort()

    // --- étapes ----------------------------------------------------------------------------------------------------

    private fun begin(plan: CloudCopy.Plan): State {
        val root = root() ?: client.createFolder(client.folderId(), CdFiles.ROOT)
        val folders = client.folders(root)
        val again = if (plan is CloudCopy.Plan.AlreadyCopied) folderOfDisc(folders) else null
        val name = again?.name ?: plan.key
        val existing = again?.id ?: folders.firstOrNull { it.name == name }?.id
        val st = State(existing ?: client.createFolder(root, name), name, created = existing == null, names = names)
        save(st)
        return st
    }

    private fun encode(reader: Reader, index: Int, t: CdTrack, temp: File, names: CdNames, stop: () -> Unit, progress: (Int) -> Unit) {
        val name = names.tracks.getOrNull(index)
        val tags = LinkedHashMap<String, String>()
        fun tag(key: String, value: String?) { value?.trim()?.takeIf { it.isNotEmpty() }?.let { tags[key] = it } }
        tag("TITLE", name?.title); tag("ARTIST", name?.artist ?: names.artist); tag("ALBUM", names.title)
        tag("ALBUMARTIST", names.artist); tag("DATE", names.year); tag("TRACKNUMBER", t.number.toString())
        FlacWriter(temp, t.sectors.toLong() * SAMPLES_PER_SECTOR, tags).use { flac ->
            var s = 0
            while (s < t.sectors) {
                stop()
                val n = minOf(READ_SECTORS, t.sectors - s)
                flac.write(reader.read(t.start + s, n) { stop(); progress(s) })
                s += n
                progress(s)
            }
            flac.finish()
        }
    }

    /** Envoie [file] sous [name] ; renvoie son identifiant et s'il a été créé (sinon : remplacé sur place). */
    private fun upload(st: State, name: String, file: File, stop: () -> Unit, progress: (Long) -> Unit): Pair<String, Boolean> {
        val total = file.length()
        val (old, uri) = retry.run(stop) {
            val old = owned(st.folderId, name)
            old to client.startResumableUpload(st.folderId, name, total, "audio/flac", old?.id, owner)
        }
        val sender = DriveChunkSender(client, uri, total, retry)
        // noté avant l'envoi : si la réponse finale se perd, la reprise ou l'annulation sait que ce nom est à cette copie
        if (old == null) save(st.copy(pending = name))
        try {
            RandomAccessFile(file, "r").use { f ->
                var at = 0L
                while (true) {
                    stop()
                    val data = ByteArray(minOf(chunkSize.toLong(), total - at).toInt())
                    f.seek(at)
                    f.readFully(data)
                    when (val s = sender.send(at, data, stop)) {
                        is DriveClient.UploadStatus.Complete -> return s.file.key to (old == null)
                        is DriveClient.UploadStatus.Incomplete -> {
                            if (s.receivedBytes <= at) throw IOException("envoi Google Drive sans progrès")
                            at = s.receivedBytes
                            if (at >= total) throw IOException("envoi Google Drive incomplet")
                        }
                        DriveClient.UploadStatus.Gone -> throw IOException("session d'envoi expirée")
                    }
                    progress(at)
                }
            }
        } catch (e: IOException) {
            if (e is CopyCancelledException || e is CopyPausedException) runCatching { client.abortResumableUpload(uri) }
            throw e
        }
    }

    private fun finish(st: State): Result {
        var state = st
        val files = client.filesIn(st.folderId)
        if (cover != null && cover.isFile && cover.length() in 1..MAX_COVER) {
            val there = files.firstOrNull { it.name == CdAlbum.COVER }
            if (there == null || there.isOurs()) {
                val id = client.uploadSmall(st.folderId, CdAlbum.COVER, cover.readBytes(), "image/jpeg", there?.id, owner).key
                if (there == null) { state = state.copy(extra = state.extra + id); save(state) }
            }
        }
        val album = CdAlbum(
            id = toc.id, artist = st.names.artist, title = st.names.title, year = st.names.year,
            discNumber = st.names.discNumber, discCount = st.names.discCount, discTitle = st.names.discTitle,
            tracks = toc.tracks.mapIndexed { i, t ->
                val d = st.done.first { it.number == t.number }
                val n = st.names.tracks.getOrNull(i)
                CdAlbum.Track(t.number, n?.title, n?.artist, t.durationMs, d.file, t.sectors, d.unreadable)
            })
        client.uploadSmall(st.folderId, CdAlbum.FILE, album.toJson().toByteArray(Charsets.UTF_8), "application/json",
                           files.firstOrNull { it.name == CdAlbum.FILE && it.isOurs() }?.id, owner)
        stateFile.delete()
        // recopie avec d'autres titres : les anciens FLAC de l'appli ne servent plus
        val current = album.tracks.map { it.file }.toSet()
        for (f in files) if (f.isOurs() && f.name.endsWith(".flac") && f.name !in current) runCatching { client.delete(f.id) }
        return Result(st.folderId, album, resumed = st.resumed, dataSkipped = toc.dataTracks > 0)
    }

    private fun abort() {
        val st = state() ?: return
        val failed = runCatching {
            val files = client.filesIn(st.folderId)
            // recopie : les fichiers remplacés sur place restent, le CD était déjà complet
            val again = files.any { it.name == CdAlbum.FILE && it.isOurs() }
            for (f in files) if (f.isOurs() && (f.id in st.extra || f.name == st.pending || st.done.any { it.id == f.id && (it.created || !again) })) runCatching { client.delete(f.id) }
            if (st.created && client.isEmpty(st.folderId)) client.delete(st.folderId)
        }.exceptionOrNull()
        // hors ligne : garder l'état, pour pouvoir effacer ces fichiers (« Recommencer ») ou reprendre
        if (failed == null || !NetworkRetry.isTransient(failed)) stateFile.delete()
    }

    /** Dossier des CD : celui du client s'il s'appelle déjà « CD », sinon son sous-dossier « CD » ; null : à créer. */
    private fun root(): String? {
        val id = client.folderId()
        return id.takeIf { it != "root" && client.folderName(it) == CdFiles.ROOT } ?: client.findFolder(id, CdFiles.ROOT)
    }

    // --- dossiers et fichiers ----------------------------------------------------------------------------------------

    private fun fresh(folders: List<DriveClient.Item>?): CloudCopy.Plan.Fresh {
        val name = names.folder(toc.id)
        val there = folders?.firstOrNull { it.name == name } ?: return CloudCopy.Plan.Fresh(name)
        // dossier du même nom : utilisable s'il ne contient que des illustrations ou une copie inachevée de ce CD
        val wanted = toc.tracks.mapIndexed { i, t -> names.file(i, t.number) }.toSet() + CdAlbum.FILE
        val taken = client.filesIn(there.id).any { !it.isOurs() && (it.name in wanted || OWNER in it.properties) }
        return CloudCopy.Plan.Fresh(if (taken) CdFiles.safe("$name (${CdNames.shortId(toc.id)})") else name)
    }

    private fun folderOfDisc(folders: List<DriveClient.Item>): DriveClient.Item? {
        val album = client.named(CdAlbum.FILE, folders.map { it.id }).firstOrNull { it.isOurs() } ?: return null
        return folders.firstOrNull { it.id == album.parent }
    }

    private fun owned(folderId: String, name: String) = client.filesIn(folderId).firstOrNull { it.name == name && it.isOurs() }
    private fun DriveClient.Item.isOurs() = properties[OWNER] == toc.id

    // --- état de reprise -------------------------------------------------------------------------------------------

    @Serializable
    private data class Done(val number: Int, val file: String, val id: String, val unreadable: Int = 0, val created: Boolean = true)

    /** [created] : dossier créé par cette copie ; [pending] : fichier en cours d'envoi ; [extra] : pochette. */
    @Serializable
    private data class State(
        val folderId: String,
        val folderName: String,
        val created: Boolean,
        val names: CdNames,
        val done: List<Done> = emptyList(),
        val pending: String? = null,
        val extra: List<String> = emptyList(),
        val resumed: Boolean = false,
    )

    private val stateFile = File(stateDir, "copy-cd-${toc.id}.json")

    private fun state(): State? = stateFile.takeIf { it.isFile }?.let { f ->
        runCatching { JSON.decodeFromString(State.serializer(), f.readText()) }.getOrNull()
    }

    private fun save(st: State) {
        stateDir.mkdirs()
        val tmp = File(stateDir, stateFile.name + ".tmp")
        tmp.writeText(JSON.encodeToString(State.serializer(), st))
        if (!tmp.renameTo(stateFile)) throw IOException("état de copie non enregistré")
    }

    /** Les pistes notées qui sont toujours sur Drive. */
    private fun kept(st: State): State {
        val there = client.filesIn(st.folderId).map { it.id }.toSet()
        return st.copy(done = st.done.filter { it.id in there }, resumed = true)
    }

    private fun doneBytes(st: State) = toc.tracks.filter { t -> st.done.any { it.number == t.number } }.sumOf { it.sectors.toLong() } * CD_SECTOR

    // --- lecture ---------------------------------------------------------------------------------------------------

    /** Secteurs illisibles : relus un par un, puis remplacés par du silence (S5, mêmes règles que `DiscCopier`). */
    private inner class Reader(
        private val disc: CdDevice,
        private val trouble: ReadTrouble,
        private val before: Int,
        private val maxBad: Long,
        private val onLimit: (ReadTrouble) -> Boolean,
    ) {
        private var unlimited = before > maxBad                              // accepté avant l'interruption

        fun read(lba: Int, count: Int, afterBad: () -> Unit): ByteArray {
            val out = ByteArray(count * CD_SECTOR)
            if (attempt(lba, count, out) == null) return out
            out.fill(0)
            val one = ByteArray(CD_SECTOR)
            for (i in 0 until count) {
                var error: DriveReadException? = null
                val t0 = System.nanoTime()
                for (n in 1..(if (unlimited) 1 else tries)) { error = attempt(lba + i, 1, one); if (error == null) break }
                if (error == null) { one.copyInto(out, i * CD_SECTOR); continue }
                trouble.add((lba + i).toLong(), error, System.nanoTime() - t0)
                if (!unlimited && before + trouble.count > maxBad) {
                    if (!onLimit(trouble)) throw TooManyUnreadableException(trouble.ranges, toc.sectors)
                    unlimited = true
                }
                afterBad()
            }
            return out
        }

        /** Null si tout est lu ; disque retiré : [DiscGoneException], la reprise reste possible. */
        private fun attempt(lba: Int, count: Int, out: ByteArray): DriveReadException? {
            val got = disc.read(lba, count, out)
            if (got == count) return null
            return DriveReadException(if (got < 0) got else SHORT_READ).also { if (it.gone) throw DiscGoneException(it) }
        }
    }

    companion object {
        const val CD_SECTOR = 2352
        const val SAMPLES_PER_SECTOR = 588
        /** Propriété Drive des fichiers envoyés par l'appli : identifiant du CD. */
        const val OWNER = "lmpCd"
        const val DEFAULT_CHUNK_SIZE = 4 * 1024 * 1024
        private const val READ_SECTORS = 150                                 // 2 s de son
        private const val SHORT_READ = -2
        private const val MAX_COVER = 15L * 1024 * 1024
        private val JSON = Json { ignoreUnknownKeys = true }
        private fun ms(nanos: Long) = nanos / 1_000_000
    }
}
