package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.library.SourceStore
import io.github.manadthan.lmpplus.stream.CancelledException
import io.github.manadthan.lmpplus.stream.Cancellation
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudOpener
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.S3Config
import io.github.manadthan.lmpplus.stream.S3Exception
import java.io.File
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * FEAT-006a2 — la bibliothèque cloud de l'appli : la logique ([CloudLibrary], `plus-stream`) branchée sur S3, le
 * Keystore et le stockage privé. Une seule par processus : l'écran revient où il était au retour du lecteur (S7 :
 * message réseau sur la grille). [screen] est l'état Compose de l'écran affiché.
 *
 * Journaux : seulement des étapes, jamais la source (point d'accès, bucket, clé) ni une URL signée (S8).
 */
internal object CloudLibraryHost {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool { r -> Thread(r, "LmpPlus-cloud").apply { isDaemon = true } }
    private var library: CloudLibrary? = null
    private lateinit var app: Context
    private var client: Pair<S3Config, S3Client>? = null

    val screen = mutableStateOf<CloudLibrary.Screen>(CloudLibrary.Screen.Closed)

    fun get(context: Context): CloudLibrary = library ?: run {
        app = context.applicationContext
        CloudLibrary(Backend, background = { io.execute(it) }, post = { main.post(it) }).also { lib ->
            lib.listener = { screen.value = it }
            library = lib
        }
    }

    /** Le client S3 de [config] (un seul gardé : la source enregistrée). */
    @Synchronized fun clientFor(config: S3Config): S3Client =
        client?.takeIf { it.first == config }?.second ?: S3Client(config).also { client = config to it }

    /** Ouvreur de l'appli (index, cache, clés libdvdcss) pour la source [config]. */
    fun opener(config: S3Config): CloudOpener = CloudImage.opener(app, clientFor(config))

    fun coversDir(): File = File(app.cacheDir, "cloud-covers")

    /** La source enregistrée (FEAT-007b : sa clé d'écriture sert à la copie d'un disque) ; null si aucune. */
    fun source(): S3Config? = Backend.loadSource()

    /** Fin d'une lecture du cloud (S7). Fil principal. */
    fun playbackEnded(networkLost: Boolean) {
        if (networkLost) Log.w(TAG, "FEAT-006a2: network lost during playback, back to the library")
        library?.playbackEnded(networkLost)
    }

    private object Backend : CloudLibrary.Backend {
        private val store by lazy {
            val prefs = app.getSharedPreferences("cloud_library", Context.MODE_PRIVATE)
            SourceStore(object : SourceStore.KeyValue {
                override fun get(key: String) = prefs.getString(key, null)
                override fun put(key: String, value: String?) {
                    prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
                }
            }, KeystoreCipher)
        }

        override fun loadSource(): S3Config? = store.load()
        override fun saveSource(config: S3Config) = store.save(config)

        override fun test(config: S3Config) {
            Log.i(TAG, "FEAT-006a2: testing the source")
            clientFor(config).test()
        }

        override fun list(config: S3Config): List<CloudIso> =
            try { clientFor(config).listIsos().also { Log.i(TAG, "FEAT-006a2: ${it.size} ISO(s) listed") } }
            catch (e: Exception) { Log.w(TAG, "FEAT-006a2: listing failed: ${CloudLibrary.describe(e)}"); throw e }

        override fun open(config: S3Config, iso: CloudIso, cancel: Cancellation,
                          progress: (CloudOpener.Step) -> Unit): CloudLibrary.Opened {
            val t0 = System.nanoTime()
            return try {
                opener(config).open(iso, cancel) { step -> Log.i(TAG, "FEAT-006a2: opening, $step"); progress(step) }
                    .also { Log.i(TAG, "FEAT-006a2: opened in ${(System.nanoTime() - t0) / 1_000_000} ms, encrypted=${it.encrypted}") }
            } catch (e: Throwable) {
                // la cause dans le journal (sans URL ni clé) : « IOException » seul ne permettait aucun diagnostic
                if (e !is CancelledException) Log.w(TAG, "FEAT-006a2: open failed after ${(System.nanoTime() - t0) / 1_000_000} ms: " +
                    CloudLibrary.describe(e) + ((e as? S3Exception)?.let { " [http=${it.httpCode} s3=${it.s3Code}]" } ?: ""))
                throw e
            }
        }
    }

    /** S8 — AES-GCM d'une clé AES-256 non exportable de l'Android Keystore (API 23+). */
    private object KeystoreCipher : SourceStore.SecretCipher {
        private const val ALIAS = "lmpplus_cloud_source"
        private const val IV = 12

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

        override fun encrypt(plain: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            return c.iv + c.doFinal(plain)
        }

        override fun decrypt(sealed: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV))
            return c.doFinal(sealed, IV, sealed.size - IV)
        }
    }

    private const val TAG = "LmpPlus/Cloud"
}
