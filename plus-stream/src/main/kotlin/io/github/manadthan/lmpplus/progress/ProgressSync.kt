package io.github.manadthan.lmpplus.progress

import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.S3Exception
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

/** FEAT-020a — fichier de progression illisible : [unsupportedVersion] = écrit par une version plus récente de l'appli. */
class ProgressFormatException(message: String, val unsupportedVersion: Int? = null, cause: Throwable? = null) :
    IOException(message, cause)

/** FEAT-020a — lecture / écriture JSON du fichier de progression (`"version": 1`). */
object ProgressCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }

    fun encode(doc: ProgressDoc): ByteArray = json.encodeToString(ProgressDoc.serializer(), doc).toByteArray(Charsets.UTF_8)

    @Throws(ProgressFormatException::class)
    fun decode(bytes: ByteArray): ProgressDoc {
        val text = bytes.toString(Charsets.UTF_8)
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: IllegalArgumentException) {
            throw ProgressFormatException("fichier de progression illisible", cause = e)
        }
        val version = root["version"]?.jsonPrimitive?.intOrNull
            ?: throw ProgressFormatException("fichier de progression sans version")
        if (version != ProgressDoc.VERSION) {
            throw ProgressFormatException("version $version du fichier de progression inconnue", unsupportedVersion = version)
        }
        return try {
            json.decodeFromJsonElement(ProgressDoc.serializer(), root)
        } catch (e: SerializationException) {
            throw ProgressFormatException("fichier de progression mal formé", cause = e)
        } catch (e: IllegalArgumentException) {
            throw ProgressFormatException("fichier de progression mal formé", cause = e)
        }
    }
}

/** FEAT-020a — l'emplacement du fichier de progression dans le cloud. */
interface ProgressRemote {
    /** Le contenu, ou null s'il n'existe pas encore. */
    @Throws(IOException::class)
    fun read(): ByteArray?

    @Throws(IOException::class)
    fun write(data: ByteArray)

    /** Vrai si [e] (levée par [write]) signifie « écriture interdite » (clé en lecture seule, portée insuffisante). */
    fun isWriteDenied(e: IOException): Boolean
}

/** Objet `<préfixe>/.lmpplus/progress.json` du bucket ([S3Client] de lecture, [writer] de la clé d'écriture). */
class S3ProgressRemote(
    private val reader: S3Client,
    private val writer: S3Client?,
    private val key: String,
) : ProgressRemote {
    override fun read(): ByteArray? = try {
        reader.get(key, MAX_BYTES)
    } catch (e: S3Exception) {
        if (e.httpCode == 404) null else throw e
    }

    override fun write(data: ByteArray) {
        val w = writer ?: throw S3Exception(S3Exception.Kind.CREDENTIALS, 403, "AccessDenied", "pas de clé d'écriture")
        w.put(key, data, "application/json")
    }

    override fun isWriteDenied(e: IOException) = e is S3Exception && (e.httpCode == 403 || e.kind == S3Exception.Kind.CREDENTIALS)

    companion object {
        const val MAX_BYTES = 4L * 1024 * 1024

        /** Clé de l'objet sous le dossier de la bibliothèque (`S3Config.folder`, vide = racine du bucket). */
        fun keyFor(folder: String): String = folder.trim('/').let { if (it.isEmpty()) "" else "$it/" } + ".lmpplus/progress.json"
    }
}

/** Fichier `lmpplus-progress.json` du dossier de la bibliothèque Google Drive ([writer] : portée `drive`). */
class DriveProgressRemote(
    private val reader: DriveClient,
    private val writer: DriveClient?,
    private val name: String = NAME,
) : ProgressRemote {
    override fun read(): ByteArray? {
        val file = reader.findInFolder(reader.folderId(), name) ?: return null
        return reader.get(file.key, S3ProgressRemote.MAX_BYTES)
    }

    override fun write(data: ByteArray) {
        val w = writer ?: throw DriveException(DriveException.Kind.AUTH, 403, "insufficientPermissions", "pas d'accès en écriture")
        val folder = w.folderId()
        val existing = w.findInFolder(folder, name)
        w.uploadSmall(folder, name, data, "application/json", existing?.key)
    }

    /* 403 de portée insuffisante, ou jeton d'écriture jamais accordé sur l'appareil (« resolution » : il faudrait l'écran
     * de consentement Google, que la synchro n'ouvre jamais d'elle-même — FEAT-020b). */
    override fun isWriteDenied(e: IOException) = e is DriveException && (
        (e.httpCode == 403 && e.reason in setOf("insufficientPermissions", "forbidden", "insufficientFilePermissions")) ||
            (e.kind == DriveException.Kind.AUTH && e.reason == "resolution"))

    companion object { const val NAME = "lmpplus-progress.json" }
}

/**
 * FEAT-020a — une synchronisation : lire le fichier du cloud, le fusionner avec la progression locale datée, l'écrire
 * s'il change. N'écrit jamais par-dessus un fichier qu'elle ne sait pas lire (S6).
 */
class ProgressSync(private val remote: ProgressRemote, private val canWrite: Boolean = true) {

    enum class Status {
        /** Fusion envoyée (le cloud a changé). */
        SENT,
        /** Rien à envoyer : le cloud avait déjà tout. */
        UP_TO_DATE,
        /** Reçu sans envoyer : synchro en lecture seule, ou écriture refusée (clé en lecture seule, Q2). */
        RECEIVED_ONLY,
        /** Reçu, mais l'envoi a échoué (réseau) : à refaire. */
        SEND_FAILED,
        /** Cloud injoignable ou accès refusé en lecture : rien reçu. */
        READ_FAILED,
        /** Fichier du cloud illisible ou d'une version inconnue : rien reçu, rien écrit. */
        BAD_FILE,
    }

    /** [merged] : la progression à appliquer sur l'appareil (et nouvelle base de datation) ; null = garder la locale. */
    data class Outcome(val status: Status, val merged: ProgressDoc?, val error: String? = null)

    fun sync(local: ProgressDoc): Outcome {
        val bytes = try {
            remote.read()
        } catch (e: IOException) {
            return Outcome(Status.READ_FAILED, null, e.message)
        }
        val cloud = if (bytes == null) ProgressDoc.EMPTY else try {
            ProgressCodec.decode(bytes)
        } catch (e: ProgressFormatException) {
            return Outcome(Status.BAD_FILE, null, e.message)
        }
        val merged = ProgressMerge.merge(local, cloud)
        if (bytes != null && ProgressMerge.sameProgress(merged, cloud) && merged.devices == cloud.devices) {
            return Outcome(Status.UP_TO_DATE, merged)
        }
        if (!canWrite) return Outcome(Status.RECEIVED_ONLY, merged, "synchro en lecture seule")
        return try {
            remote.write(ProgressCodec.encode(merged))
            Outcome(Status.SENT, merged)
        } catch (e: IOException) {
            if (remote.isWriteDenied(e)) Outcome(Status.RECEIVED_ONLY, merged, "envoi impossible (clé en lecture seule)")
            else Outcome(Status.SEND_FAILED, merged, e.message)
        }
    }
}

/**
 * FEAT-020b — une synchronisation complète d'un appareil : datation de sa progression locale, puis synchro avec chaque
 * source (la secondaire en lecture seule d'abord, la principale ensuite, Q4), l'état fusionné de l'une nourrissant
 * l'autre. [status] et [error] : ceux de la source principale (la dernière de la liste).
 */
object ProgressSyncRun {
    data class Source(val remote: ProgressRemote, val canWrite: Boolean, val label: String)

    data class Result(
        /** Progression à appliquer et nouvelle base ; null = rien reçu (garder la locale et l'ancienne base). */
        val merged: ProgressDoc?,
        val status: ProgressSync.Status,
        val error: String?,
    )

    fun run(
        baseline: ProgressDoc,
        current: Map<String, DiscValues>,
        sources: List<Source>,
        nowMs: Long,
        device: String,
        deviceName: String,
    ): Result {
        require(sources.isNotEmpty()) { "aucune source" }
        var doc = ProgressMerge.stamp(baseline, ProgressPrefs.keepForeign(baseline, current), nowMs, device, deviceName)
        var received = false
        var last: ProgressSync.Outcome? = null
        for (s in sources) {
            val out = ProgressSync(s.remote, s.canWrite).sync(doc)
            out.merged?.let { doc = it; received = true }
            last = out
        }
        val main = last!!
        return Result(if (received) doc else null, main.status, main.error)
    }
}
