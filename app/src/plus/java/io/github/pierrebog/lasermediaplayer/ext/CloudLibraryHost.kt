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
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveConfig
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.RemoteStore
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
        GoogleAccount.init(app)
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

    private var driveClient: Pair<DriveConfig, DriveClient>? = null
    private var driveWriterClient: Pair<DriveConfig, DriveClient>? = null

    /** FEAT-006b — le client Drive de [config] (compte Google de l'appareil, lecture seule). */
    @Synchronized fun driveFor(config: DriveConfig): DriveClient =
        driveClient?.takeIf { it.first == config }?.second ?: DriveClient(config, GoogleAccount).also { driveClient = config to it }

    /** Le client Drive de [config] avec portée écriture (copie d'un DVD vers Google Drive). */
    @Synchronized fun driveWriterFor(config: DriveConfig): DriveClient =
        driveWriterClient?.takeIf { it.first == config }?.second
            ?: DriveClient(config, GoogleAccount.writer).also { driveWriterClient = config to it }

    /** Le stockage d'un exemplaire de la grille (jaquettes, identité). */
    fun storeOf(kind: CloudLibrary.SourceKind): RemoteStore? = when (kind) {
        CloudLibrary.SourceKind.S3 -> library?.currentSource?.let(::clientFor)
        CloudLibrary.SourceKind.DRIVE -> library?.currentDrive?.let(::driveFor)
    }

    /** L'ouvreur d'un stockage (index, cache, clés libdvdcss). */
    fun openerOf(store: RemoteStore): CloudOpener = CloudImage.opener(app, store)

    fun coversDir(): File = File(app.cacheDir, "cloud-covers")

    /** La source S3 enregistrée (FEAT-007b : sa clé d'écriture sert à la copie d'un disque) ; null si aucune. */
    fun source(): S3Config? = Backend.loadSource()

    /** La source Google Drive enregistrée ; null si aucune. */
    fun drive(): DriveConfig? = Drive.loadDrive()

    /** Au moins une source cloud (S3 ou Google Drive) est enregistrée. */
    fun hasAnySource(): Boolean = source() != null || drive() != null

    /** Fin d'une lecture du cloud (S7). Fil principal. */
    fun playbackEnded(networkLost: Boolean) {
        if (networkLost) Log.w(TAG, "FEAT-006a2: network lost during playback, back to the library")
        library?.playbackEnded(networkLost)
    }

    private object Backend : CloudLibrary.Backend {
        override val drive: CloudLibrary.DriveBackend get() = Drive

        override fun discIdOf(kind: CloudLibrary.SourceKind, iso: CloudIso): String? =
            storeOf(kind)?.let { openerOf(it).knownIdentity(iso)?.second }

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
        override fun clearSource() {
            store.clear()
            synchronized(this@CloudLibraryHost) { client = null }
        }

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

    /** FEAT-006b — Google Drive : le dossier enregistré (rien de secret : le jeton vient du compte de l'appareil). */
    private object Drive : CloudLibrary.DriveBackend {
        private val prefs by lazy { app.getSharedPreferences("cloud_library", Context.MODE_PRIVATE) }
        private const val KEY = "cloud_drive_v1"

        override fun loadDrive(): DriveConfig? = prefs.getString(KEY, null)?.let { DriveConfig(it) }
        override fun saveDrive(config: DriveConfig?) {
            prefs.edit().apply { if (config == null) remove(KEY) else putString(KEY, config.folder) }.apply()
            if (config == null) GoogleAccount.forget()
        }

        override fun test(config: DriveConfig) {
            Log.i(TAG, "FEAT-006b: testing the Drive source")
            try { driveFor(config).test() } catch (e: Exception) { Log.w(TAG, "FEAT-006b: Drive test failed: ${detail(e)}"); throw e }
        }

        override fun list(config: DriveConfig): List<CloudIso> =
            try { driveFor(config).listIsos().also { Log.i(TAG, "FEAT-006b: ${it.size} ISO(s) listed on Drive") } }
            catch (e: Exception) { Log.w(TAG, "FEAT-006b: Drive listing failed: ${detail(e)}"); throw e }

        override fun open(config: DriveConfig, iso: CloudIso, cancel: Cancellation,
                          progress: (CloudOpener.Step) -> Unit): CloudLibrary.Opened {
            val t0 = System.nanoTime()
            return try {
                openerOf(driveFor(config)).open(iso, cancel) { step -> Log.i(TAG, "FEAT-006b: opening from Drive, $step"); progress(step) }
                    .also { Log.i(TAG, "FEAT-006b: opened from Drive in ${(System.nanoTime() - t0) / 1_000_000} ms, encrypted=${it.encrypted}") }
            } catch (e: Throwable) {
                if (e !is CancelledException) Log.w(TAG, "FEAT-006b: Drive open failed after ${(System.nanoTime() - t0) / 1_000_000} ms: ${detail(e)}")
                throw e
            }
        }

        private fun detail(e: Throwable) =
            CloudLibrary.describe(e) + ((e as? DriveException)?.let { " [kind=${it.kind} http=${it.httpCode} reason=${it.reason}]" } ?: "")
    }

    /** S8 — AES-GCM d'une clé AES-256 non exportable de l'Android Keystore (API 23+). */
    internal object KeystoreCipher : SourceStore.SecretCipher {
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
