package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import io.github.manadthan.lmpplus.copy.openDriveDisc
import io.github.manadthan.lmpplus.library.DiscCopyFlow
import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.DecryptingSource
import io.github.manadthan.lmpplus.stream.DiscGoneException
import io.github.manadthan.lmpplus.stream.DriveDisc
import io.github.manadthan.lmpplus.stream.DriveReadException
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
 * auprès du lecteur) et sur la source cloud (clé d'écriture). Pendant la copie, le lecteur est réservé comme pour une
 * lecture (tiroir verrouillé, pas de reclassement).
 *
 * Journaux : étapes et causes seulement ; jamais la source, une clé, une URL signée ni le nom du disque.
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
        override fun canWrite(): Boolean = CloudLibraryHost.source()?.forWriting() != null

        override fun prepare(drive: String): DiscCopyFlow.Job {
            val config = CloudLibraryHost.source()?.forWriting() ?: throw IOException("pas de clé d'écriture")
            val token = DriveConnections.fd(drive) ?: throw DiscGoneException(DriveReadException(DriveReadException.LASER_ERR_NO_DEVICE))
            val drives = (app as LaserApp).drives
            drives.startPlayback(drive)
            var disc: DriveDisc? = null
            try {
                disc = openDriveDisc(token) ?: throw IOException("lecteur inaccessible")
                Log.i(TAG, "FEAT-007b: disc opened, ${disc.size / 2048} sectors")
                val index = DvdIndexer.index(DecryptingSource(disc, NO_KEYS))
                val copy = CloudCopy(S3Client(config), File(app.filesDir, "cloud-copy"))
                return Job(drive, disc, index, copy)
            } catch (e: Throwable) {
                runCatching { disc?.close() }
                drives.endPlayback(drive, eject = false)
                throw e
            }
        }
    }

    private class Job(
        private val drive: String,
        private val disc: DriveDisc,
        private val index: io.github.manadthan.lmpplus.stream.DvdIndex,
        private val copy: CloudCopy,
    ) : DiscCopyFlow.Job {
        private var closed = false

        override fun plan(): CloudCopy.Plan = copy.plan(index).also { Log.i(TAG, "FEAT-007b: plan ${it.javaClass.simpleName}") }

        override fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, cancelled: () -> Boolean): CloudCopy.Result {
            val t0 = System.nanoTime()
            // les secteurs arrivent déchiffrés par libdvdcss : aucune clé de titre à fournir ici
            return copy.run(disc, NO_KEYS, index, plan, progress, cancelled).also {
                val s = (System.nanoTime() - t0) / 1e9
                Log.i(TAG, "FEAT-007b: ${it.parts} parts in %.0f s, %.1f MB/s".format(s, it.report.sectors * 2048 / 1e6 / s))
            }
        }

        override fun discard() = copy.discard(index.discId)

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
