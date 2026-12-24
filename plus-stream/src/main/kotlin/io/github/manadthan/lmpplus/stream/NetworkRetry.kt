package io.github.manadthan.lmpplus.stream

import java.io.IOException

/**
 * FEAT-063 — patience d'une copie devant une coupure : l'opération est refaite après 2, 4, 8… puis 30 s, jusqu'à [maxWaitMs]
 * sans réussite. Ensuite l'erreur remonte comme avant (état gardé, « Reprendre la copie »). Autorisation, quota, espace
 * plein : aucun nouvel essai ([isTransient]). [log] : ni URL, ni nom, ni jeton.
 */
class NetworkRetry(
    private val maxWaitMs: Long = DEFAULT_MAX_WAIT_MS,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val log: (String) -> Unit = {},
) {
    /** Vrai : coupure, la copie attend ; faux : l'envoi a repris. Appelé sur le fil de la copie. */
    @Volatile var listener: (Boolean) -> Unit = {}

    /**
     * [block] doit pouvoir être refait sans dommage. [stop] lève l'exception d'annulation ou de pause ; il est appelé avant
     * chaque nouvel essai et toutes les [POLL_MS] pendant l'attente.
     */
    fun <T> run(stop: () -> Unit, block: () -> T): T {
        var firstFailure = 0L
        var failures = 0
        while (true) {
            val error = try {
                val result = block()
                if (failures > 0) {
                    log("envoi rétabli après ${(clock() - firstFailure) / 1000} s, $failures échec(s)")
                    listener(false)
                }
                return result
            } catch (e: IOException) {
                if (!isTransient(e)) throw e
                e
            }
            val now = clock()
            if (failures == 0) firstFailure = now
            if (now - firstFailure >= maxWaitMs) {
                if (failures > 0) log("abandon après ${(now - firstFailure) / 1000} s sans réseau")
                throw error
            }
            if (failures++ == 0) {
                log("envoi interrompu (${error.message}), nouveaux essais pendant ${maxWaitMs / 60_000} min")
                listener(true)
            }
            var left = minOf(FIRST_WAIT_MS shl minOf(failures - 1, 10), MAX_WAIT_MS)
            while (left > 0) {
                stop()
                sleep(minOf(left, POLL_MS))
                left -= POLL_MS
            }
            stop()
        }
    }

    companion object {
        const val DEFAULT_MAX_WAIT_MS = 15 * 60_000L
        private const val FIRST_WAIT_MS = 2_000L
        private const val MAX_WAIT_MS = 30_000L
        private const val POLL_MS = 200L

        /** Aucun nouvel essai : la première coupure remonte (ligne de commande, tests). */
        fun none() = NetworkRetry(maxWaitMs = 0)

        /** Coupure, ou panne passagère du serveur. */
        fun isTransient(e: Throwable): Boolean = when (e) {
            is DriveException -> e.kind == DriveException.Kind.NETWORK || e.httpCode in SERVER_CODES && e.kind == DriveException.Kind.OTHER
            is S3Exception -> e.kind == S3Exception.Kind.NETWORK || e.kind == S3Exception.Kind.OTHER &&
                (e.httpCode in SERVER_CODES || e.s3Code == "RequestTimeout")
            else -> false
        }

        private val SERVER_CODES = setOf(408, 500, 502, 503, 504)
    }
}

/**
 * Envoi d'un bloc d'une session reprenable Google Drive, refait après une coupure. Google peut avoir reçu une partie du bloc :
 * avant de renvoyer, on lui demande où il en est. L'appelant repart de l'octet rendu, qui peut tomber au milieu du bloc.
 */
internal class DriveChunkSender(
    private val client: DriveClient,
    private val sessionUri: String,
    private val total: Long,
    private val retry: NetworkRetry,
) {
    fun send(at: Long, data: ByteArray, stop: () -> Unit): DriveClient.UploadStatus {
        var unsure = false
        return retry.run(stop) {
            val known = if (unsure) client.queryUploadStatus(sessionUri, total) else null
            if (known != null && (known !is DriveClient.UploadStatus.Incomplete || known.receivedBytes != at)) known
            else try {
                val status = client.uploadChunk(sessionUri, at, data, total)
                if (status is DriveClient.UploadStatus.Incomplete && status.receivedBytes <= at)
                    throw DriveException(DriveException.Kind.NETWORK, null, null, "bloc non reçu")
                status
            } catch (e: DriveException) {
                unsure = true
                // réponse perdue sur le dernier bloc : le fichier peut être complet côté Google
                val q = if (e.kind == DriveException.Kind.NETWORK && at + data.size == total)
                    runCatching { client.queryUploadStatus(sessionUri, total) }.getOrNull() else null
                q as? DriveClient.UploadStatus.Complete ?: throw e
            }
        }
    }
}
