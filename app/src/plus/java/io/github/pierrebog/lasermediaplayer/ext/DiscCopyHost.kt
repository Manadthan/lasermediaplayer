package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import io.github.manadthan.lmpplus.copy.openDriveDisc
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.library.DiscCopyFlow
import io.github.manadthan.lmpplus.storage.UserPrefsStore
import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.DecryptingSource
import io.github.manadthan.lmpplus.stream.DiscGoneException
import io.github.manadthan.lmpplus.stream.DriveCopy
import io.github.manadthan.lmpplus.stream.DriveDisc
import io.github.manadthan.lmpplus.stream.DriveReadException
import io.github.manadthan.lmpplus.stream.DvdIndex
import io.github.manadthan.lmpplus.stream.DvdIndexer
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.TitleKeys
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.drive.DriveConnections
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * FEAT-007b — la copie d'un disque de l'appli : la logique ([DiscCopyFlow], `plus-stream`) branchée sur le lecteur
 * (bibliothèque native `plusdisc` : libdvdcss du fork déchiffre à la lecture, clés obtenues par authentification
 * auprès du lecteur) et sur la source cloud (S3 avec clé d'écriture ou Google Drive). Pendant la copie, le lecteur
 * est réservé comme pour une lecture (tiroir verrouillé, pas de reclassement).
 *
 * Journaux : étapes et causes seulement ; jamais la source, une clé, une URL signée, un jeton ni le nom du disque.
 */
internal object DiscCopyHost {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "LmpPlus-copy").apply { isDaemon = true } }
    private var flow: DiscCopyFlow? = null
    private lateinit var app: Context

    val screen = mutableStateOf<DiscCopyFlow.Screen>(DiscCopyFlow.Screen.Closed)

    fun get(context: Context): DiscCopyFlow = flow ?: run {
        app = context.applicationContext
        CloudLibraryHost.get(context)
        DiscCopyFlow(Backend, background = { io.execute(it) }, post = { main.post(it) }).also { f ->
            f.listener = { s ->
                screen.value = s
                when (s) {
                    is DiscCopyFlow.Screen.Failed -> Log.w(TAG, "FEAT-007b: copy failed, ${s.problem.kind}")
                    is DiscCopyFlow.Screen.Done -> Log.i(TAG, "FEAT-007b: copy done, resumed=${s.resumed}, unreadable=${s.unreadableSectors}")
                    else -> {}
                }
            }
            flow = f
        }
    }

    private object Backend : DiscCopyFlow.Backend {
        override fun destinations(): List<CloudLibrary.SourceKind> = buildList {
            if (CloudLibraryHost.source()?.forWriting() != null) add(CloudLibrary.SourceKind.S3)
            if (CloudLibraryHost.drive() != null) add(CloudLibrary.SourceKind.DRIVE)
        }

        override fun prepare(drive: String, destination: CloudLibrary.SourceKind): DiscCopyFlow.Job {
            val stateDir = File(app.filesDir, "cloud-copy")
            val subfolder = UserPrefsStore(app).copySubfolder
            val target: Target = when (destination) {
                CloudLibrary.SourceKind.S3 -> {
                    val config = CloudLibraryHost.source()?.forWriting() ?: throw IOException("pas de clé d'écriture")
                    S3Target(CloudCopy(S3Client(config), stateDir, subfolder = subfolder))
                }
                CloudLibrary.SourceKind.DRIVE -> {
                    val config = CloudLibraryHost.drive() ?: throw IOException("Google Drive non configuré")
                    val client = CloudLibraryHost.driveWriterFor(config)
                    // vérifier l'accès écriture et le dossier cible avant d'ouvrir le lecteur USB
                    client.resolveSubfolderId(subfolder)
                    DriveTarget(DriveCopy(client, stateDir, subfolder = subfolder))
                }
            }
            val token = DriveConnections.fd(drive) ?: throw DiscGoneException(DriveReadException(DriveReadException.LASER_ERR_NO_DEVICE))
            val drives = (app as LaserApp).drives
            drives.startPlayback(drive)
            var disc: DriveDisc? = null
            try {
                disc = openDriveDisc(token) ?: throw IOException("lecteur inaccessible")
                Log.i(TAG, "FEAT-007b: disc opened ($destination), ${disc.size / 2048} sectors")
                val index = DvdIndexer.index(DecryptingSource(disc, NO_KEYS))
                return Job(drive, disc, index, target)
            } catch (e: Throwable) {
                runCatching { disc?.close() }
                drives.endPlayback(drive, eject = false)
                throw e
            }
        }
    }

    private interface Target {
        fun plan(index: DvdIndex): CloudCopy.Plan
        fun run(
            disc: DriveDisc,
            index: DvdIndex,
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            cancelled: () -> Boolean,
            paused: () -> Boolean,
        ): CloudCopy.Result
        fun discard(discId: String)
    }

    private class S3Target(private val copy: CloudCopy) : Target {
        override fun plan(index: DvdIndex) = copy.plan(index)
        override fun run(
            disc: DriveDisc,
            index: DvdIndex,
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            cancelled: () -> Boolean,
            paused: () -> Boolean,
        ) = copy.run(disc, NO_KEYS, index, plan, progress, cancelled, paused)
        override fun discard(discId: String) = copy.discard(discId)
    }

    private class DriveTarget(private val copy: DriveCopy) : Target {
        override fun plan(index: DvdIndex) = copy.plan(index)
        override fun run(
            disc: DriveDisc,
            index: DvdIndex,
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            cancelled: () -> Boolean,
            paused: () -> Boolean,
        ) = copy.run(disc, NO_KEYS, index, plan, progress, cancelled, paused)
        override fun discard(discId: String) = copy.discard(discId)
    }

    private class Job(
        private val drive: String,
        private val disc: DriveDisc,
        private val index: DvdIndex,
        private val target: Target,
    ) : DiscCopyFlow.Job {
        private var closed = false

        override fun plan(): CloudCopy.Plan = target.plan(index).also { Log.i(TAG, "FEAT-007b: plan ${it.javaClass.simpleName}") }

        override fun run(
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            cancelled: () -> Boolean,
            paused: () -> Boolean,
        ): CloudCopy.Result {
            val t0 = System.nanoTime()
            // les secteurs arrivent déchiffrés par libdvdcss : aucune clé de titre à fournir ici
            return target.run(disc, index, plan, progress, cancelled, paused).also {
                val s = (System.nanoTime() - t0) / 1e9
                Log.i(TAG, "FEAT-007b: ${it.parts} parts in %.0f s, %.1f MB/s".format(s, it.report.sectors * 2048 / 1e6 / s))
            }
        }

        override fun discard() = target.discard(index.discId)

        @Synchronized override fun close() {
            if (closed) return
            closed = true
            runCatching { disc.close() }
            (app as LaserApp).drives.endPlayback(drive, eject = false)
        }
    }

    private val NO_KEYS = TitleKeys(emptyMap())
    private const val TAG = "LmpPlus/Copy"
}
