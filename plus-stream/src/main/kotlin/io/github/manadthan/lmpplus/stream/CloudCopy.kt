package io.github.manadthan.lmpplus.stream

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * FEAT-007b — copie d'un disque vers la source cloud : le moteur FEAT-007a ([DiscCopier]) écrit l'ISO déchiffré dans un
 * envoi multipart S3 ([S3Client]), découpé en parties de [partSize] octets. Après l'ISO, son index `.idx` (FEAT-004)
 * est posé à côté : la bibliothèque (FEAT-006a2) le lit au lieu d'indexer.
 *
 * Reprise (S3) : l'état de l'envoi (clé, identifiant d'envoi) est gardé par disque (`discId`) dans [stateDir] ; à la
 * relance, les parties déjà reçues sont relues sur le serveur ([S3Client.listParts]) et la copie repart au secteur de
 * la 1re partie manquante. Annulation ou échec définitif : l'envoi est abandonné, rien n'est visible (S5).
 * Aucune clé, URL signée ni nom de bucket dans les messages.
 *
 * FEAT-063 — une fois la copie lancée, une coupure est attendue et l'envoi refait selon [retry].
 */
class CloudCopy(
    private val client: S3Client,
    private val stateDir: File,
    private val partSize: Int = DEFAULT_PART_SIZE,
    private val copier: DiscCopier = DiscCopier(),
    private val subfolder: String = "",
    private val retry: NetworkRetry = NetworkRetry.none(),
) {
    init { require(partSize >= MIN_PART_SIZE && partSize % SECTOR == 0) { "taille de partie invalide : $partSize" } }

    /** Ce que la copie d'un disque va faire, avant de lancer (S1, S3, S4). */
    sealed class Plan {
        abstract val key: String
        /** Nouvelle copie vers [key]. */
        data class Fresh(override val key: String) : Plan()
        /** Copie interrompue de ce disque : reprise vers [key], [doneBytes] déjà reçus par le serveur. */
        data class Resume(override val key: String, val doneBytes: Long, val totalBytes: Long) : Plan()
        /** Ce disque (même `discId`) est déjà dans la source sous [key] (S4). */
        data class AlreadyCopied(override val key: String) : Plan()
    }

    /** Avancement : octets copiés (lus du disque, envoyés à une partie près), total, secteurs illisibles. */
    fun interface Progress { fun update(sentBytes: Long, totalBytes: Long, unreadable: Long) }

    /** Ce que l'écran de fin dit d'une copie, DVD ou CD audio (FEAT-060). */
    interface Outcome {
        val key: String
        val resumed: Boolean
        val unreadableSectors: Long
        val audioCd: Boolean get() = false
        /** CD mixte : les pistes de données n'ont pas été copiées. */
        val dataSkipped: Boolean get() = false
    }

    data class Result(override val key: String, val report: DiscCopier.Report, override val resumed: Boolean, val parts: Int) : Outcome {
        override val unreadableSectors get() = report.unreadable.sumOf { it.count }
    }

    /**
     * Le plan pour le disque d'index [index] (calculé sur le disque, [DvdIndexer] à travers [DecryptingSource]) :
     * reprise s'il existe un envoi en cours, « déjà copié » si un `.idx` de même `discId` existe sous la clé prévue.
     */
    fun plan(index: DvdIndex): Plan {
        state(index.discId)?.let { st ->
            val parts = client.listParts(st.key, st.uploadId)
            if (parts != null) return Plan.Resume(st.key, contiguous(parts).sumOf { it.size }, st.totalBytes)
            // envoi terminé côté serveur sans que la réponse soit arrivée (coupure pendant l'assemblage) : l'ISO est
            // complet, seul l'index manque → le poser, le disque est copié
            if (client.head(st.key)?.size == st.totalBytes) {
                client.put(indexKey(st.key), index.toJson().toByteArray(), "application/json")
                clearState(index.discId)
                return Plan.AlreadyCopied(st.key)
            }
            clearState(index.discId)                               // envoi expiré ou abandonné côté serveur
        }
        val key = keyFor(index, taken = { k -> client.head(k) != null && !sameDisc(k, index) })
        return if (client.head(key) != null && sameDisc(key, index)) Plan.AlreadyCopied(key) else Plan.Fresh(key)
    }

    /**
     * Copie [raw] (déchiffré avec [keys]) selon [plan] ([Plan.Fresh] ou [Plan.Resume] ; [Plan.AlreadyCopied] = recopier
     * par-dessus). [cancelled] entre deux blocs : l'envoi est abandonné et l'état effacé ([CopyCancelledException]).
     * Une erreur réseau garde l'état (reprise possible) et remonte.
     */
    fun run(
        raw: ByteSource,
        keys: TitleKeys,
        index: DvdIndex,
        plan: Plan,
        progress: Progress = Progress { _, _, _ -> },
        cancelled: () -> Boolean = { false },
        paused: () -> Boolean = { false },
        trouble: ReadTrouble = ReadTrouble(),
        onLimit: (ReadTrouble) -> Boolean = { false },
    ): Result {
        val total = raw.size
        var st = state(index.discId)?.takeIf { plan is Plan.Resume && it.key == plan.key }
        val done = st?.let { s -> client.listParts(s.key, s.uploadId)?.let { contiguous(it) } }
        if (st == null || done == null) {
            if (st != null) clearState(index.discId)
            st = CopyState(plan.key, client.createMultipart(plan.key), partSize, total)
            saveState(index.discId, st)
        }
        val parts = ArrayList(done.orEmpty())
        val startByte = parts.sumOf { it.size }
        check(startByte % SECTOR == 0L && parts.all { it.size == st.partSize.toLong() }) { "parties reçues incohérentes" }
        val sent = { parts.sumOf { it.size } / SECTOR }
        val stop = {
            if (cancelled()) throw CopyCancelledException(sent())
            if (paused()) throw CopyPausedException(sent())
        }
        val out = PartStream(st, parts, stop)
        val report = try {
            copier.copy(raw, keys, out, progress = { done, _, bad -> progress.update(done * SECTOR, total, bad) }, cancelled = cancelled,
                startSector = startByte / SECTOR, paused = paused, trouble = trouble, onLimit = onLimit)
                .also { out.finish(); retry.run(stop) { assemble(st, parts, total) } }
        } catch (e: CopyCancelledException) {
            abort(index.discId, st); throw e
        } catch (e: MissingTitleKeyException) {
            abort(index.discId, st); throw e
        } catch (e: TooManyUnreadableException) {
            abort(index.discId, st); throw e
        } catch (e: NotDvdVideoException) {
            abort(index.discId, st); throw e
        }
        // l'ISO est complet, seul l'index manque : annuler pendant une coupure garde l'état, il sera posé à la relance
        retry.run({ if (cancelled() || paused()) throw CopyPausedException(sent()) }) {
            val written = client.head(st.key)?.size
            if (written != total) throw IOException("objet envoyé incomplet : $written / $total octets")
            client.put(indexKey(st.key), report.index.toJson().toByteArray(), "application/json")
        }
        clearState(index.discId)
        return Result(st.key, report, resumed = startByte > 0, parts = parts.size)
    }

    private fun assemble(st: CopyState, parts: List<S3Client.Part>, total: Long) {
        try {
            client.completeMultipart(st.key, st.uploadId, parts)
        } catch (e: S3Exception) {
            // réponse perdue : l'objet peut être assemblé quand même (l'envoi n'existe alors plus) ; sinon l'état reste
            // pour la reprise. La taille seule ne suffit pas : en recopie, l'ancien objet a la même.
            if (e.httpCode != 404 && !NetworkRetry.isTransient(e)) throw e
            val done = runCatching { client.listParts(st.key, st.uploadId) == null && client.head(st.key)?.size == total }
            if (done.getOrDefault(false)) return
            // le réseau a coupé de nouveau pendant la vérification : c'est cette erreur qui dit de réessayer
            throw done.exceptionOrNull() ?: e
        }
    }

    /** Abandonne l'envoi en cours de ce disque, s'il y en a un (Annuler depuis l'écran de reprise). */
    fun discard(discId: String) {
        state(discId)?.let { abort(discId, it) }
    }

    private fun abort(discId: String, st: CopyState) {
        val failed = runCatching { client.abortMultipart(st.key, st.uploadId) }.exceptionOrNull()
        // hors ligne : garder la trace de l'envoi, sinon ses parties resteraient (et seraient facturées) sans moyen de les effacer
        if (failed == null || !NetworkRetry.isTransient(failed)) clearState(discId)
    }

    /** Découpe le flux de la copie en parties envoyées au fil de l'eau (une partie en mémoire au plus). */
    private inner class PartStream(
        private val st: CopyState,
        private val parts: MutableList<S3Client.Part>,
        private val stop: () -> Unit,
    ) : OutputStream() {
        private val buf = ByteArray(st.partSize)
        private var fill = 0

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var n = len
            while (n > 0) {
                val k = minOf(n, buf.size - fill)
                System.arraycopy(b, o, buf, fill, k)
                fill += k; o += k; n -= k
                if (fill == buf.size) flushPart()
            }
        }

        fun finish() { if (fill > 0) flushPart() }

        private fun flushPart() {
            val data = if (fill == buf.size) buf else buf.copyOf(fill)
            val number = parts.size + 1
            val etag = retry.run(stop) { client.uploadPart(st.key, st.uploadId, number, data) }
            parts += S3Client.Part(number, etag, fill.toLong())
            fill = 0
        }
    }

    // --- état de reprise -------------------------------------------------------------------------------------------

    @Serializable
    data class CopyState(val key: String, val uploadId: String, val partSize: Int, val totalBytes: Long)

    private fun stateFile(discId: String) = File(stateDir, "copy-$discId.json")

    private fun state(discId: String): CopyState? = stateFile(discId).takeIf { it.isFile }?.let {
        runCatching { json.decodeFromString(CopyState.serializer(), it.readText()) }.getOrNull()
    }

    private fun saveState(discId: String, st: CopyState) {
        stateDir.mkdirs()
        val tmp = File(stateDir, "copy-$discId.tmp")
        tmp.writeText(json.encodeToString(CopyState.serializer(), st))
        if (!tmp.renameTo(stateFile(discId))) throw IOException("état de copie non enregistré")
    }

    private fun clearState(discId: String) { stateFile(discId).delete() }

    private fun sameDisc(isoKey: String, index: DvdIndex): Boolean = runCatching {
        DvdIndex.fromJson(String(client.get(indexKey(isoKey), S3Client.MAX_INDEX_BYTES), Charsets.UTF_8)).discId == index.discId
    }.getOrDefault(false)

    private fun keyFor(index: DvdIndex, taken: (String) -> Boolean): String {
        val root = client.config.folder
        val sub = subfolder.trim().trim('/')
        val folder = if (sub.isEmpty()) root else "$root$sub/"
        val base = safeName(index.volumeId.ifBlank { "DVD" })
        val first = "$folder$base.iso"
        return if (!taken(first)) first else "$folder${base}_${index.discId.take(8)}.iso"
    }

    companion object {
        /** 64 Mio : 8,5 Go en ~130 parties (S3 : 10 000 parties au plus, 5 Mio au moins sauf la dernière). */
        const val DEFAULT_PART_SIZE = 64 * 1024 * 1024
        const val MIN_PART_SIZE = 5 * 1024 * 1024

        private val json = Json { ignoreUnknownKeys = true }

        /** Clé de l'index voisin d'un ISO (`x.iso` → `x.idx`), celle que lit la bibliothèque. */
        fun indexKey(isoKey: String) = isoKey.dropLast(4) + ".idx"

        /** Nom de fichier sûr à partir de l'étiquette du disque. */
        fun safeName(label: String): String =
            label.trim().map { if (it.isLetterOrDigit() || it == '_' || it == '-' || it == '.') it else '_' }.joinToString("")
                .trim('.', '_').ifEmpty { "DVD" }

        /** Parties 1..k sans trou : celles que la reprise garde (une partie au-delà d'un trou est renvoyée). */
        fun contiguous(parts: List<S3Client.Part>): List<S3Client.Part> {
            val out = ArrayList<S3Client.Part>()
            for (p in parts.sortedBy { it.number }) if (p.number == out.size + 1) out += p else break
            return out
        }
    }
}
