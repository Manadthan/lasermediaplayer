package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.cd.CdFiles
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.S3Client
import java.io.File
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * FEAT-030d — un fichier d'un dossier Drive : identifiant, chemin sous le dossier, taille, version (md5 ou date).
 * FEAT-109 : date d'arrivée sur Drive (null : inconnue) et `discId` écrit par le copieur (propriété du fichier).
 */
data class DriveEntry(val id: String, val path: String, val size: Long, val etag: String?, val createdMs: Long? = null, val discId: String? = null)

/**
 * FEAT-030d (retour Tab S3, corrections 2 et 3) — tout le contenu d'un dossier Drive, lu **une fois** : les ISO de la
 * bibliothèque (mêmes règles que `DriveClient.listIsos` : jaquette et index voisins, `S3Client.isosOf`) et les fichiers
 * auxiliaires (FLAC, sous-titres, jaquettes, catalogues : extensions de `CloudMediaCache.ALL_EXT`, comme
 * `DriveClient.listFiles`). Quand le dossier des FLAC est celui des ISO, une seule lecture sert les deux.
 */
class FolderListing(val entries: List<DriveEntry>) {
    val isos: List<CloudIso> by lazy {
        val byPath = entries.associateBy { it.path }
        S3Client.isosOf(entries.map { CloudObject(it.path, it.size, it.etag) }, "").map { iso ->
            fun real(o: CloudObject?) = o?.let { byPath[it.key] }?.let { CloudObject(it.id, it.size, it.etag) }
            CloudIso(real(iso.obj)!!, iso.name, real(iso.cover), real(iso.index))
        }
    }

    val media: List<CloudFile> by lazy {
        // FEAT-060 S8 : un CD copié n'est ni une VF, ni un sous-titre, ni une jaquette, ni un catalogue
        entries.filter { it.size > 0 && !CdFiles.isInCd(it.path) && it.path.substringAfterLast('.', "").lowercase(Locale.ROOT) in CloudMediaCache.ALL_EXT }
            .map { CloudFile(it.id, it.path, it.size, it.etag) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path })
    }

    /** Images du dossier (jaquettes, `CloudMediaCache.matchCover`). */
    val images: List<CloudFile> get() = media.filter { it.path.substringAfterLast('.', "").lowercase(Locale.ROOT) in CloudMediaCache.COVER_EXT }

    fun encode(): String = buildString {
        for (e in entries) {
            if (listOf(e.id, e.path, e.etag ?: "", e.discId ?: "").any { '\t' in it || '\n' in it }) continue
            append(e.id).append('\t').append(e.path).append('\t').append(e.size).append('\t').append(e.etag ?: "")
                .append('\t').append(e.createdMs ?: "").append('\t').append(e.discId ?: "").append('\n')
        }
    }

    companion object {
        /** Une ligne à 4 champs vient d'une version d'avant FEAT-109 : ni date ni `discId`. */
        fun decode(text: String): FolderListing = FolderListing(text.lineSequence().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size != 4 && p.size != 6) return@mapNotNull null
            DriveEntry(p[0], p[1], p[2].toLongOrNull() ?: return@mapNotNull null, p[3].ifEmpty { null },
                p.getOrNull(4)?.toLongOrNull(), p.getOrNull(5)?.ifEmpty { null })
        }.toList())
    }
}

/**
 * FEAT-030d (correction 2) — parcours d'un dossier Drive et de ses sous-dossiers, **par niveaux en parallèle**
 * ([parallel] requêtes à la fois) au lieu d'un dossier après l'autre (`DriveClient.listIsos`), avec l'avancement
 * (« n dossiers parcourus ») ; mêmes bornes (`DriveClient.MAX_FOLDERS`, `MAX_DEPTH`). [children] liste un dossier :
 * (sous-dossiers (id, nom), fichiers) — [DriveBrowser.children] sur l'appareil, un faux dans les tests.
 */
class DriveTree(
    private val children: (folderId: String) -> Pair<List<DriveFolder>, List<Pair<String, DriveEntry>>>,
    private val parallel: Int = 4,
) {
    /** Durée max d'un dossier lors du dernier [walk] (ms, diagnostic de la 1re lecture à froid). */
    @Volatile var maxFolderMs: Long = 0L; private set

    fun walk(rootId: String, progress: (folders: Int) -> Unit = {}): FolderListing {
        val out = ArrayList<DriveEntry>()
        val seen = HashSet<String>()
        var level = listOf(rootId to "")
        val done = AtomicInteger()
        var slowest = 0L
        val pool = Executors.newFixedThreadPool(parallel) { Thread(it, "LmpLight-drive").apply { isDaemon = true } }
        try {
            while (level.isNotEmpty() && done.get() < DriveClient.MAX_FOLDERS) {
                val batch = level.take(DriveClient.MAX_FOLDERS - done.get())
                val results = batch.map { (id, path) ->
                    pool.submit(Callable {
                        val t0 = System.nanoTime()
                        val r = children(id).also { progress(done.incrementAndGet()) }
                        Triple(r, path, (System.nanoTime() - t0) / 1_000_000)
                    })
                }.map { f -> try { f.get() } catch (e: ExecutionException) { throw e.cause ?: e } }
                val next = ArrayList<Pair<String, String>>()
                for ((r, path, ms) in results) {
                    if (ms > slowest) slowest = ms
                    val (subs, files) = r
                    for ((name, e) in files) { val p = "$path$name"; if (seen.add(p)) out += e.copy(path = p) }
                    if (path.count { it == '/' } < DriveClient.MAX_DEPTH) subs.forEach { next += it.id to "$path${it.name.replace('/', '∕')}/" }   // « AC/DC » : un seul dossier
                }
                level = next
            }
        } finally { pool.shutdownNow() }
        maxFolderMs = slowest
        return FolderListing(out)
    }
}

/** Fichier de cache local (une liste par dossier) : texte, écrit d'un coup (fichier temporaire puis renommage). */
class DiskText(private val file: File) {
    fun read(): String? = runCatching { file.takeIf { it.isFile }?.readText(Charsets.UTF_8) }.getOrNull()
    fun write(text: String) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
}

/**
 * FEAT-030d (corrections 2 et 3) — la liste d'un dossier : **affichée tout de suite** depuis la mémoire ou le cache
 * disque ([peek], aucune requête), relue en arrière-plan quand elle a plus de [maxAgeMs] ([stale], [refresh]) ; une
 * relecture en erreur garde l'ancienne liste. Le moment de la dernière lecture est gardé avec la liste (1re ligne).
 */
class CachedListing(
    private val disk: DiskText,
    private val fetch: (progress: (Int) -> Unit) -> FolderListing,
    private val clock: () -> Long = System::currentTimeMillis,
    val maxAgeMs: Long = MAX_AGE_MS,
) {
    @Volatile private var value: FolderListing? = null
    @Volatile var readAtMs: Long = 0L; private set
    /** Nombre de lectures Drive faites (tests : « non relue à la 2e ouverture »). */
    @Volatile var fetches = 0; private set
    @Volatile var fromDisk = false; private set

    /** La dernière liste connue (mémoire, sinon disque), sans réseau ; null : jamais lue sur cet appareil. */
    @Synchronized fun peek(): FolderListing? {
        value?.let { return it }
        val text = disk.read() ?: return null
        val at = text.substringBefore('\n').toLongOrNull() ?: return null
        val l = FolderListing.decode(text.substringAfter('\n'))
        value = l; readAtMs = at; fromDisk = true
        return l
    }

    /** Vrai s'il faut relire (jamais lue, expirée, ou plus vieille que [maxAgeMs]). */
    fun stale(): Boolean { peek(); return value == null || readAtMs <= 0L || clock() - readAtMs > maxAgeMs }

    /** Relit le dossier (réseau) et met à jour la mémoire et le disque. */
    fun refresh(progress: (Int) -> Unit = {}): FolderListing {
        val l = fetch(progress)
        synchronized(this) {
            fetches++
            value = l; readAtMs = clock(); fromDisk = false
            disk.write("$readAtMs\n" + l.encode())
        }
        return l
    }

    /** La liste à jour : celle en mémoire si elle a moins de [maxAgeMs], sinon relue. */
    fun get(progress: (Int) -> Unit = {}): FolderListing = if (stale()) refresh(progress) else value!!

    /** « Actualiser » : la prochaine [get] / [stale] relit (0L évite le débordement Long de `clock() - Long.MIN_VALUE`). */
    @Synchronized fun expire() { peek(); readAtMs = 0L }

    companion object {
        /** = `CloudMediaCache.SESSION_LIST_MAX_AGE_MS` (correctif de Plus `1a74b88`). */
        const val MAX_AGE_MS = 60_000L
    }
}
