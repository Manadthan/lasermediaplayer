package io.github.manadthan.lmplight

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * FEAT-030a Q6 — ID client OAuth, secret et `refresh_token` chiffrés par l'Android Keystore (AES-GCM, clé non
 * exportable), comme `CloudLibraryHost.KeystoreCipher` de Plus. Jamais journalisés.
 */
class Secrets(context: Context) {
    private val prefs = context.getSharedPreferences("light_secrets", Context.MODE_PRIVATE)

    fun put(key: String, plain: String?) {
        val e = prefs.edit()
        if (plain.isNullOrBlank()) e.remove(key)
        else e.putString(key, Base64.encodeToString(encrypt(plain.trim().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
        e.apply()
    }

    fun get(key: String): String = runCatching {
        val sealed = Base64.decode(prefs.getString(key, null) ?: return "", Base64.NO_WRAP)
        String(decrypt(sealed), Charsets.UTF_8)
    }.getOrDefault("")

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return gen.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return c.iv + c.doFinal(plain)
    }

    private fun decrypt(sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12))
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    companion object { private const val ALIAS = "lmplight_google" }
}
