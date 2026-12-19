package io.github.manadthan.lmpplus.stream

import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * FEAT-006a1 — ouvre un ISO d'une source compatible S3 pour le lecteur : index (S4), cache disque et serveur local
 * (FEAT-005/005b), puis l'URL que lit VLC ([CloudPlayback]).
 *
 * Dossiers, sous [root] (stockage privé de l'appli) : `index/` (un index par objet du bucket), `blocks/` (cache par
 * blocs, borné à [cacheMaxBytes]). [dvdcssRoot] : la valeur de `DVDCSS_CACHE` du lecteur, préremplie pour les ISO
 * déchiffrés (FEAT-004) ; null : rien n'y est écrit.
 */
class CloudOpener(
    /** S3 ou Google Drive (FEAT-006b). */
    private val client: RemoteStore,
    private val root: File,
    private val cacheMaxBytes: Long = 2_000L * 1024 * 1024,
    private val dvdcssRoot: File? = null,
    /** Cache par blocs (défaut : `blocks/` sous [root]). */
    private val blocksDir: File = File(root, "blocks"),
    /** Port du serveur local (0 : libre, cas de l'appli ; fixe pour le banc du labo). */
    private val port: Int = 0,
) {
    /** Étapes d'une ouverture, pour l'attente affichée par FEAT-006a2 (S6). */
    enum class Step { INDEX_LOCAL, INDEX_DOWNLOAD, INDEXING, PREPARING }

    /** D'où vient l'index utilisé (preuve A3). */
    enum class IndexOrigin { LOCAL, BUCKET, BUILT }

    /**
     * Ouvre [iso] : rend la lecture prête (serveur démarré, tête préchargée). Erreurs : [S3Exception] (source),
     * [NotDvdVideoException] (pas un DVD-Video, S7), [IOException].
     */
    fun open(iso: CloudIso, cancel: Cancellation? = null, progress: (Step) -> Unit = {}): CloudPlayback {
        val remote = client.rangeSource(iso)
        cancel?.onCancel(remote)                                  // FEAT-006a2 S4 : Retour → plus aucune requête
        try {
            cancel?.check()
            val (index, origin) = index(iso, remote, progress)
            cancel?.check()
            progress(Step.PREPARING)
            dvdcssRoot?.let { runCatching { DvdcssCache.write(index, it) } }
            val disk = DiskCache(blocksDir, cacheMaxBytes)
            val key = CacheKey.of(iso.size, iso.etag, index)
            if (key != null) disk.dropOtherVersions(CacheKey.prefix(iso.size, index), key)
            val cached = CachedSource(remote, disk, key, titleBlocks = index.titleBlocks(),
                maxWindowBlocks = CachedSource.CLOUD_MIN_WINDOW_BLOCKS, minWindowBlocks = CachedSource.CLOUD_MIN_WINDOW_BLOCKS)
            val link = LinkWatch()
            val server = LocalIsoServer(cached, index.head, port, index.menuCritical(), index.chapterBlocks(), link)
            val playback = CloudPlayback(server, cached, index, origin, link)
            cancel?.onCancel(playback)
            cancel?.check()
            server.start()
            return playback
        } catch (e: Throwable) {
            remote.close()
            throw if (cancel?.cancelled == true && e !is CancelledException) CancelledException() else e
        }
    }

    /**
     * FEAT-006a2 S3 : l'étiquette et le `discId` de [iso] s'il a déjà été indexé sur l'appareil (jaquette du dossier
     * FEAT-002) ; null sinon. Ne fait aucune requête.
     */
    fun knownIdentity(iso: CloudIso): Pair<String, String>? {
        val file = indexFile(iso)
        if (!file.isFile) return null
        val idx = runCatching { DvdIndex.fromJson(file.readText()) }.getOrNull() ?: return null
        return if (idx.matches(iso.size, iso.etag)) idx.volumeId to idx.discId else null
    }

    /** Fichier de l'index local de [iso] (un par objet : bucket + clé). */
    fun indexFile(iso: CloudIso): File {
        val id = SigV4.hex(SigV4.sha256("${client.storeId}/${iso.key}".toByteArray())).take(32)
        return File(File(root, "index"), "$id.json")
    }

    private fun index(iso: CloudIso, remote: ByteSource, progress: (Step) -> Unit): Pair<DvdIndex, IndexOrigin> {
        val file = indexFile(iso)
        // L'index gardé porte l'ETag de l'objet indexé : un ISO remplacé (taille ou ETag) ne s'en sert plus (S4).
        if (file.isFile) {
            progress(Step.INDEX_LOCAL)
            val kept = runCatching { DvdIndex.fromJson(file.readText()) }.getOrNull()
            if (kept != null && kept.matches(iso.size, iso.etag) && kept.sourceVersion == iso.etag) return kept to IndexOrigin.LOCAL
            file.delete()
        }
        iso.index?.let { idx ->
            progress(Step.INDEX_DOWNLOAD)
            val fromBucket = runCatching { DvdIndex.fromJson(String(client.get(idx.key, S3Client.MAX_INDEX_BYTES), Charsets.UTF_8)) }
                .getOrNull()?.takeIf { it.matches(iso.size, iso.etag) }
            if (fromBucket != null) return save(file, fromBucket.copy(sourceVersion = iso.etag)) to IndexOrigin.BUCKET
        }
        progress(Step.INDEXING)
        return save(file, DvdIndexer.index(remote, iso.etag)) to IndexOrigin.BUILT
    }

    private fun save(file: File, index: DvdIndex): DvdIndex {
        file.parentFile.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(index.toJson())
        if (!tmp.renameTo(file)) tmp.delete()
        return index
    }
}

/**
 * Une lecture ouverte par [CloudOpener] : ce que le lecteur lit ([url], [options]) et comment il reconnaît le disque
 * ([label] = étiquette du volume, [discId] = `DVDDiscID`, comme le disque physique ; FEAT-006a Q5). [close] à la fin de
 * la lecture : serveur, cache et connexions fermés, plus aucune requête (S5).
 */
class CloudPlayback internal constructor(
    private val server: LocalIsoServer,
    private val cached: CachedSource,
    val index: DvdIndex,
    val indexOrigin: CloudOpener.IndexOrigin,
    /** FEAT-006a2 S7 : état du réseau pendant la lecture. */
    val link: LinkWatch = LinkWatch(),
) : Closeable, io.github.manadthan.lmpplus.library.CloudLibrary.Opened {
    val url: String get() = server.url
    val options: List<String> get() = MEDIA_OPTIONS
    val label: String get() = index.volumeId
    val discId: String get() = index.discId
    /** ISO encore chiffré (CSS) : 1re ouverture longue, libdvdcss cherche les clés (Q8, FEAT-009). */
    override val encrypted: Boolean get() = !index.decrypted

    fun statsJson(): String = cached.statsJson()

    /** Préchargement au lancement : demande ~10 s d'ISO après la position lue par VLC ; rend les blocs déjà là. */
    fun fillAhead(blocks: Int = CachedSource.LAUNCH_AHEAD_BLOCKS): Int = cached.fillAhead(blocks)

    /** Blocs d'ISO déjà en cache après la position lue par VLC, au plus [max]. */
    fun aheadBlocks(max: Int = CachedSource.LAUNCH_AHEAD_BLOCKS): Int = cached.aheadBlocks(max)

    override fun close() = server.close()

    companion object {
        /** dvdnav sur un accès http (FEAT-003) ; tampon d'entrée de VLC réduit (FEAT-005, sinon sauts lents). */
        val MEDIA_OPTIONS = listOf(":demux=dvdnav", ":prefetch-buffer-size=256")
    }
}
