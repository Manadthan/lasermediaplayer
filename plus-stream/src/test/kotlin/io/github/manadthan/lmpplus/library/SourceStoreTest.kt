package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.stream.S3Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** FEAT-006a2 A3 (S8) — identifiants chiffrés au repos, jamais affichés ni journalisés. */
class SourceStoreTest {
    private val config = S3Config("https://s3.eu-central-003.backblazeb2.com", null, "mon-bucket-perso", "dvd/",
        "0031a2b3c4d5e6f0000000001", "K003SecretTresSecretAbcdefghijklmnop")

    private class Mem : SourceStore.KeyValue {
        val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String?) { if (value == null) map -= key else map[key] = value }
    }

    /** Même chiffrement que l'appli (AES-GCM), clé en mémoire au lieu du Keystore. */
    private class Gcm : SourceStore.SecretCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun encrypt(plain: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key)
            return c.iv + c.doFinal(plain)
        }
        override fun decrypt(sealed: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12))
            return c.doFinal(sealed, 12, sealed.size - 12)
        }
    }

    @Test fun `chiffre au repos - aucun champ en clair dans le stockage, relu a l'identique`() {
        val mem = Mem(); val gcm = Gcm()
        SourceStore(mem, gcm).save(config)
        val stored = mem.map.values.joinToString()
        for (secret in listOf(config.secret, config.keyId, config.bucket, "backblazeb2", "dvd/"))
            assertFalse("« $secret » en clair", stored.contains(secret, ignoreCase = true))
        assertEquals(config, SourceStore(mem, gcm).load())
    }

    @Test fun `stockage altere ou cle perdue - aucune source (a ressaisir), jamais d'exception`() {
        val mem = Mem()
        SourceStore(mem, Gcm()).save(config)
        assertNull(SourceStore(mem, Gcm()).load())                              // autre clé (Keystore réinitialisé)
        val gcm = Gcm(); SourceStore(mem, gcm).save(config)
        mem.map[SourceStore.KEY] = mem.map[SourceStore.KEY]!!.replaceRange(40, 42, "00")
        assertNull(SourceStore(mem, gcm).load())
        SourceStore(mem, gcm).clear(); assertTrue(mem.map.isEmpty())
    }

    @Test fun `jamais affiches - toString sans cle ni secret`() {
        for (s in listOf(config.toString(), SourceForm.of(config).toString())) {
            assertFalse(s, s.contains(config.secret)); assertFalse(s, s.contains(config.keyId))
        }
    }

    /**
     * A3, `grep` des appels de journal : dans le code de la bibliothèque cloud (moteur et écrans), aucun `Log.*`,
     * `println` ni `System.err` ne mentionne la configuration, la clé, le secret ou une URL signée.
     */
    @Test fun `jamais journalises - grep des appels de log`() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val dirs = listOf("plus-stream/src/main", "app/src/plus/java/io/github/pierrebog/lasermediaplayer/ext")
        val files = dirs.flatMap { File(root, it).walk().filter { f -> f.extension == "kt" }.toList() }
        assertTrue("sources introuvables", files.size > 5)
        val logCall = Regex("""\b(Log\.[a-z]+|println|System\.err\.print\w*|logger\.\w+)\s*\(""")
        val forbidden = Regex("""(?i)\b(secret|keyId|key_id|config|S3Config|form|presign\w*|signedUrl)\b""")
        val bad = files.flatMap { f ->
            // seulement le texte de l'appel de journal et de ses arguments (pas ce qui le précède sur la ligne)
            f.readLines().withIndex().filter { (_, l) -> logCall.find(l)?.let { m -> forbidden.containsMatchIn(l.substring(m.range.first)) } == true }
                .map { (i, l) -> "${f.relativeTo(root)}:${i + 1}: ${l.trim()}" }
        }
        assertTrue("appels de journal suspects :\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
