package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.stream.S3Config
import java.net.URL

/** FEAT-006a2 S2 — les champs de l'écran « Source », dans l'ordre de l'écran. */
enum class Field(val required: Boolean) {
    ENDPOINT(true), REGION(false), BUCKET(true), PREFIX(false), KEY_ID(true), SECRET(true),
    /** FEAT-007b : clé lecture + écriture, pour copier un disque (facultative ; les deux ou aucun). */
    WRITE_KEY_ID(false), WRITE_SECRET(false);

    /** Saisie masquée (clés secrètes). */
    val secret get() = this == SECRET || this == WRITE_SECRET
}

/** Ce que l'utilisateur a saisi sur l'écran « Source » (rien n'est enregistré avant un test réussi). */
data class SourceForm(
    val endpoint: String = "",
    val region: String = "",
    val bucket: String = "",
    val prefix: String = "",
    val keyId: String = "",
    val secret: String = "",
    val writeKeyId: String = "",
    val writeSecret: String = "",
) {
    fun value(f: Field): String = when (f) {
        Field.ENDPOINT -> endpoint
        Field.REGION -> region
        Field.BUCKET -> bucket
        Field.PREFIX -> prefix
        Field.KEY_ID -> keyId
        Field.SECRET -> secret
        Field.WRITE_KEY_ID -> writeKeyId
        Field.WRITE_SECRET -> writeSecret
    }

    fun with(f: Field, v: String): SourceForm = when (f) {
        Field.ENDPOINT -> copy(endpoint = v)
        Field.REGION -> copy(region = v)
        Field.BUCKET -> copy(bucket = v)
        Field.PREFIX -> copy(prefix = v)
        Field.KEY_ID -> copy(keyId = v)
        Field.SECRET -> copy(secret = v)
        Field.WRITE_KEY_ID -> copy(writeKeyId = v)
        Field.WRITE_SECRET -> copy(writeSecret = v)
    }

    /**
     * Le champ qui reçoit le focus à l'arrivée (S2) : le 1er champ **obligatoire** vide, dans l'ordre de l'écran ;
     * null si tous sont remplis (le focus va alors sur « Tester et enregistrer »). Région et préfixe sont facultatifs :
     * vides, ils ne retiennent pas le focus.
     */
    fun firstEmpty(): Field? = Field.entries.firstOrNull { it.required && value(it).isBlank() }

    /**
     * Le 1er champ invalide (vide obligatoire, point d'accès qui n'est pas une URL http(s), bucket mal formé, clé
     * d'écriture à moitié saisie) ; null si tout va.
     */
    fun invalid(): Field? = firstEmpty()
        ?: Field.ENDPOINT.takeIf { endpointHost(endpoint) == null }
        ?: Field.BUCKET.takeIf { !BUCKET.matches(bucket.trim()) }
        ?: when {
            writeKeyId.isBlank() && writeSecret.isNotBlank() -> Field.WRITE_KEY_ID
            writeKeyId.isNotBlank() && writeSecret.isBlank() -> Field.WRITE_SECRET
            else -> null
        }

    /** La région déduite du point d'accès (S2 : « déduite de l'URL si possible ») ; null si on ne sait pas. */
    fun deducedRegion(): String? = endpointHost(endpoint)?.let { REGION_IN_HOST.find(it)?.groupValues?.get(1) }

    fun toConfig() = S3Config(
        endpoint = endpoint.trim().let { if (it.contains("://")) it else "https://$it" },
        region = region.trim().ifEmpty { null },
        bucket = bucket.trim(),
        prefix = prefix.trim(),
        keyId = keyId.trim(),
        secret = secret.trim(),
        writeKeyId = writeKeyId.trim().ifEmpty { null },
        writeSecret = writeSecret.trim().ifEmpty { null },
    )

    /** Jamais la clé secrète ni l'ID de clé (S8). */
    override fun toString() = "SourceForm(endpoint=$endpoint, bucket=${if (bucket.isEmpty()) "" else "…"})"

    companion object {
        fun of(c: S3Config) = SourceForm(c.endpoint, c.region.orEmpty(), c.bucket, c.prefix, c.keyId, c.secret,
                                         c.writeKeyId.orEmpty(), c.writeSecret.orEmpty())

        private val BUCKET = Regex("""^[A-Za-z0-9][A-Za-z0-9._-]{1,62}$""")
        private val REGION_IN_HOST = Regex("""^s3[.-]([a-z0-9-]+)\.(?:backblazeb2\.com|amazonaws\.com)$""")

        /** L'hôte d'un point d'accès saisi avec ou sans `https://` ; null s'il n'est pas utilisable. */
        fun endpointHost(s: String): String? {
            val t = s.trim()
            if (t.isEmpty() || t.any { it.isWhitespace() }) return null
            val url = runCatching { URL(if (t.contains("://")) t else "https://$t") }.getOrNull() ?: return null
            if (url.protocol != "https" && url.protocol != "http") return null
            return url.host.takeIf { it.isNotEmpty() && it.contains('.') || it == "localhost" }
        }
    }
}
