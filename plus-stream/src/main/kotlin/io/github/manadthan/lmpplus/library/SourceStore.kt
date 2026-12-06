package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.stream.S3Config
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * FEAT-006a2 S8 — la source enregistrée, **chiffrée au repos** : toute la configuration (point d'accès, bucket,
 * préfixe, ID de clé, clé secrète, et la clé d'écriture FEAT-007b) est sérialisée puis chiffrée par [cipher] (Android Keystore dans l'appli) avant
 * d'être écrite dans [storage]. Rien n'est jamais journalisé ici.
 */
class SourceStore(private val storage: KeyValue, private val cipher: SecretCipher) {

    /** Un stockage clé → texte (SharedPreferences dans l'appli). */
    interface KeyValue {
        fun get(key: String): String?
        fun put(key: String, value: String?)
    }

    /** Chiffrement authentifié (AES-GCM d'une clé non exportable du Keystore, dans l'appli). */
    interface SecretCipher {
        fun encrypt(plain: ByteArray): ByteArray
        /** Lève une exception si [sealed] a été altéré ou si la clé a disparu. */
        fun decrypt(sealed: ByteArray): ByteArray
    }

    @Serializable
    private data class Stored(
        val endpoint: String, val region: String? = null, val bucket: String,
        val prefix: String = "", val keyId: String, val secret: String,
        /** FEAT-007b : absents des sources enregistrées avant. */
        val writeKeyId: String? = null, val writeSecret: String? = null,
    )

    /** La source enregistrée ; null si aucune, ou illisible (clé du Keystore perdue : à ressaisir). */
    fun load(): S3Config? {
        val sealed = storage.get(KEY) ?: return null
        return runCatching {
            val s = JSON.decodeFromString(Stored.serializer(), String(cipher.decrypt(unhex(sealed)), Charsets.UTF_8))
            S3Config(s.endpoint, s.region, s.bucket, s.prefix, s.keyId, s.secret, s.writeKeyId, s.writeSecret)
        }.getOrNull()
    }

    fun save(c: S3Config) {
        val plain = JSON.encodeToString(Stored.serializer(), Stored(c.endpoint, c.region, c.bucket, c.prefix, c.keyId, c.secret, c.writeKeyId, c.writeSecret))
        storage.put(KEY, hex(cipher.encrypt(plain.toByteArray(Charsets.UTF_8))))
    }

    fun clear() = storage.put(KEY, null)

    companion object {
        const val KEY = "cloud_source_v1"
        private val JSON = Json { ignoreUnknownKeys = true }

        // hexadécimal plutôt que java.util.Base64 (API 26 ; l'appli tourne dès Android 6)
        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
