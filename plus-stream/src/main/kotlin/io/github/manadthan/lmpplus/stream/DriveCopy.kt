package io.github.manadthan.lmpplus.stream

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Copie d'un disque vers Google Drive : le moteur FEAT-007a ([DiscCopier]) écrit l'ISO déchiffré dans une session
 * d'envoi reprenable Drive API v3 ([DriveClient]), découpé en blocs de [chunkSize] octets (multiples de 256 Kio).
 * Après l'ISO, son index `.idx` (FEAT-004) est posé dans le même dossier : la bibliothèque le lit au lieu d'indexer.
 *
 * Reprise (S3) : l'URI de session est gardée par disque (`discId`) dans [stateDir] (fichier distinct de S3) ; à la
 * relance, l'avancement déjà reçu est relu sur Google ([DriveClient.queryUploadStatus]) et la copie repart à l'octet
 * suivant. Annulation ou échec définitif : la session est abandonnée, aucun fichier partiel n'est visible (S5).
 * Aucun jeton ni URI de session dans les messages.
 *
 * FEAT-063 — une fois la copie lancée, une coupure est attendue et l'envoi refait selon [retry].
 */
class DriveCopy(
    private val client: DriveClient,
    private val stateDir: File,
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    private val copier: DiscCopier = DiscCopier(),
    private val subfolder: String = "",
    private val retry: NetworkRetry = NetworkRetry.none(),
) {
    init {
        require(chunkSize >= MIN_CHUNK_SIZE && chunkSize % MIN_CHUNK_SIZE == 0 && chunkSize % SECTOR == 0) {
            "taille de bloc invalide : $chunkSize"
        }
    }

    /**
     * Le plan pour le disque d'index [index] dans le dossier Drive configuré : reprise s'il existe une session en
     * cours, « déjà copié » si un `.idx` de même `discId` existe sous le nom prévu.
     */
    fun plan(index: DvdIndex): CloudCopy.Plan {
        val folderId = client.resolveSubfolderId(subfolder)
        state(index.discId)?.takeIf { it.folderId == folderId }?.let { st ->
            when (val status = client.queryUploadStatus(st.sessionUri, st.totalBytes)) {
                is DriveClient.UploadStatus.Incomplete ->
                    return CloudCopy.Plan.Resume(st.fileName, status.receivedBytes, st.totalBytes)
                is DriveClient.UploadStatus.Complete -> {
                    uploadIndex(folderId, st.fileName, index)
                    clearState(index.discId)
                    return CloudCopy.Plan.AlreadyCopied(st.fileName)
                }
                DriveClient.UploadStatus.Gone -> {
                    // envoi terminé côté Google avant expiration de la session, seul l'index manque
                    if (client.findInFolder(folderId, st.fileName)?.size == st.totalBytes) {
                        uploadIndex(folderId, st.fileName, index)
                        clearState(index.discId)
                        return CloudCopy.Plan.AlreadyCopied(st.fileName)
                    }
                    clearState(index.discId)
                }
            }
        }
        val base = CloudCopy.safeName(index.volumeId.ifBlank { "DVD" })
        val first = "$base.iso"
        val existing = client.findInFolder(folderId, first)
        if (existing == null) return CloudCopy.Plan.Fresh(first)
        if (sameDisc(folderId, first, index)) return CloudCopy.Plan.AlreadyCopied(first)
        val alt = "${base}_${index.discId.take(8)}.iso"
        return if (client.findInFolder(folderId, alt) != null && sameDisc(folderId, alt, index))
            CloudCopy.Plan.AlreadyCopied(alt) else CloudCopy.Plan.Fresh(alt)
    }

    /**
     * Copie [raw] (déchiffré avec [keys]) selon [plan] ([CloudCopy.Plan.Fresh] ou [CloudCopy.Plan.Resume] ;
     * [CloudCopy.Plan.AlreadyCopied] = recopier en remplaçant le fichier existant). [CloudCopy.Result.key] est
     * l'identifiant du fichier Drive créé/remplacé (utilisé par la bibliothèque pour le mettre au focus).
     */
    fun run(
        raw: ByteSource,
        keys: TitleKeys,
        index: DvdIndex,
        plan: CloudCopy.Plan,
        progress: CloudCopy.Progress = CloudCopy.Progress { _, _, _ -> },
        cancelled: () -> Boolean = { false },
        paused: () -> Boolean = { false },
        trouble: ReadTrouble = ReadTrouble(),
        onLimit: (ReadTrouble) -> Boolean = { false },
    ): CloudCopy.Result {
        val total = raw.size
        val folderId = client.resolveSubfolderId(subfolder)
        var st = state(index.discId)?.takeIf { plan is CloudCopy.Plan.Resume && it.folderId == folderId && it.fileName == plan.key }
        var startByte = 0L
        if (st != null) {
            when (val status = client.queryUploadStatus(st.sessionUri, total)) {
                is DriveClient.UploadStatus.Incomplete -> startByte = status.receivedBytes
                is DriveClient.UploadStatus.Complete -> {
                    uploadIndex(folderId, st.fileName, index)
                    clearState(index.discId)
                    return CloudCopy.Result(
                        status.file.key,
                        DiscCopier.Report(index, 0, total / SECTOR, 0, emptyList(), null),
                        resumed = true,
                        parts = 0,
                    )
                }
                DriveClient.UploadStatus.Gone -> {
                    clearState(index.discId)
                    st = null
                }
            }
        }
        if (st == null) {
            val existingId = if (plan is CloudCopy.Plan.AlreadyCopied) client.findInFolder(folderId, plan.key)?.key else null
            val uri = client.startResumableUpload(folderId, plan.key, total, existingFileId = existingId)
            st = CopyState(folderId, plan.key, uri, chunkSize, total, existingId)
            saveState(index.discId, st)
            startByte = 0L
        }
        val activeState = st
        val out = ChunkStream(index.discId, activeState, startByte, total, skipInitial = (startByte % SECTOR).toInt()) { at ->
            if (cancelled()) throw CopyCancelledException(at / SECTOR)
            if (paused()) throw CopyPausedException(at / SECTOR)
        }
        val report = try {
            copier.copy(
                raw, keys, out,
                progress = { done, _, bad -> progress.update(done * SECTOR, total, bad) },
                cancelled = cancelled,
                startSector = startByte / SECTOR,
                paused = paused,
                trouble = trouble,
                onLimit = onLimit,
            ).also { out.finish() }
        } catch (e: CopyCancelledException) {
            abort(index.discId, activeState); throw e
        } catch (e: MissingTitleKeyException) {
            abort(index.discId, activeState); throw e
        } catch (e: TooManyUnreadableException) {
            abort(index.discId, activeState); throw e
        } catch (e: NotDvdVideoException) {
            abort(index.discId, activeState); throw e
        }
        val file = out.completed
            ?: (runCatching { client.queryUploadStatus(activeState.sessionUri, total) }.getOrNull() as? DriveClient.UploadStatus.Complete)?.file
            ?: throw IOException("envoi Google Drive incomplet")
        if (file.size > 0 && file.size != total) throw IOException("objet envoyé incomplet : ${file.size} / $total octets")
        // l'ISO est complet, seul l'index manque : annuler pendant une coupure garde l'état, il sera posé à la relance
        retry.run({ if (cancelled() || paused()) throw CopyPausedException(total / SECTOR) }) {
            uploadIndex(folderId, activeState.fileName, report.index)
        }
        clearState(index.discId)
        return CloudCopy.Result(file.key, report, resumed = startByte > 0, parts = out.chunksSent)
    }

    /** Abandonne l'envoi en cours de ce disque, s'il y en a un (« Recommencer » depuis l'écran de reprise). */
    fun discard(discId: String) {
        state(discId)?.let { abort(discId, it) }
    }

    private fun abort(discId: String, st: CopyState) {
        runCatching { client.abortResumableUpload(st.sessionUri) }
        clearState(discId)
    }

    private fun uploadIndex(folderId: String, isoName: String, index: DvdIndex) {
        val idxName = CloudCopy.indexKey(isoName)
        val existingIdx = client.findInFolder(folderId, idxName)?.key
        client.uploadSmall(folderId, idxName, index.toJson().toByteArray(Charsets.UTF_8), "application/json", existingIdx)
    }

    private fun sameDisc(folderId: String, isoName: String, index: DvdIndex): Boolean = runCatching {
        val idxObj = client.findInFolder(folderId, CloudCopy.indexKey(isoName)) ?: return false
        DvdIndex.fromJson(String(client.get(idxObj.key, S3Client.MAX_INDEX_BYTES), Charsets.UTF_8)).discId == index.discId
    }.getOrDefault(false)

    /** Découpe le flux de la copie en blocs envoyés au fil de l'eau (un bloc en mémoire au plus). */
    private inner class ChunkStream(
        private val discId: String,
        private val st: CopyState,
        private var sentOffset: Long,
        private val total: Long,
        private var skipInitial: Int,
        private val stop: (Long) -> Unit,
    ) : OutputStream() {
        private val sender = DriveChunkSender(client, st.sessionUri, total, retry)
        private val buf = ByteArray(st.chunkSize)
        private var fill = 0
        var completed: CloudObject? = null
            private set
        var chunksSent = 0
            private set

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var n = len
            if (skipInitial > 0) {
                val s = minOf(n, skipInitial)
                skipInitial -= s; o += s; n -= s
            }
            while (n > 0) {
                val k = minOf(n, buf.size - fill)
                System.arraycopy(b, o, buf, fill, k)
                fill += k; o += k; n -= k
                if (fill == buf.size) flushChunk()
            }
        }

        fun finish() { if (fill > 0) flushChunk() }

        private fun flushChunk() {
            val end = sentOffset + fill
            while (sentOffset < end) {
                val from = fill - (end - sentOffset).toInt()            // Google a pu ne garder que le début du bloc
                val data = if (from == 0 && fill == buf.size) buf else buf.copyOfRange(from, fill)
                when (val status = sender.send(sentOffset, data) { stop(sentOffset) }) {
                    is DriveClient.UploadStatus.Complete -> {
                        completed = status.file
                        sentOffset = end
                    }
                    is DriveClient.UploadStatus.Incomplete -> {
                        // des octets déjà confirmés ont disparu : ils ne sont plus en mémoire, la reprise les relira
                        if (status.receivedBytes < sentOffset) throw IOException("envoi Google Drive revenu en arrière")
                        sentOffset = minOf(status.receivedBytes, end)
                    }
                    DriveClient.UploadStatus.Gone -> {
                        clearState(discId)
                        throw IOException("session d'envoi expirée")
                    }
                }
            }
            chunksSent++
            fill = 0
        }
    }

    // --- état de reprise -------------------------------------------------------------------------------------------

    @Serializable
    data class CopyState(
        val folderId: String,
        val fileName: String,
        val sessionUri: String,
        val chunkSize: Int,
        val totalBytes: Long,
        val existingFileId: String? = null,
    )

    private fun stateFile(discId: String) = File(stateDir, "copy-drive-$discId.json")

    private fun state(discId: String): CopyState? = stateFile(discId).takeIf { it.isFile }?.let {
        runCatching { json.decodeFromString(CopyState.serializer(), it.readText()) }.getOrNull()
    }

    private fun saveState(discId: String, st: CopyState) {
        stateDir.mkdirs()
        val tmp = File(stateDir, "copy-drive-$discId.tmp")
        tmp.writeText(json.encodeToString(CopyState.serializer(), st))
        if (!tmp.renameTo(stateFile(discId))) throw IOException("état de copie non enregistré")
    }

    private fun clearState(discId: String) { stateFile(discId).delete() }

    companion object {
        /** 16 Mio : multiple de 256 Kio et de 2048 o ; 8,5 Go en ~530 blocs, reprise fine en Wi-Fi. */
        const val DEFAULT_CHUNK_SIZE = 16 * 1024 * 1024
        /** Minimum imposé par Google Drive pour les blocs d'envoi reprenable (hors dernier bloc). */
        const val MIN_CHUNK_SIZE = 256 * 1024

        private val json = Json { ignoreUnknownKeys = true }
    }
}
