package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import io.github.manadthan.lmpplus.cd.CdCopy
import io.github.manadthan.lmpplus.cd.CdNames
import io.github.manadthan.lmpplus.copy.NativeCd
import io.github.manadthan.lmpplus.copy.openDriveDisc
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.library.DiscCopyFlow
import io.github.manadthan.lmpplus.storage.SessionLog
import io.github.manadthan.lmpplus.storage.UserPrefsStore
import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.DecryptingSource
import io.github.manadthan.lmpplus.stream.DiscGoneException
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveConfig
import io.github.manadthan.lmpplus.stream.DriveCopy
import io.github.manadthan.lmpplus.stream.DriveDisc
import io.github.manadthan.lmpplus.stream.DriveReadException
import io.github.manadthan.lmpplus.stream.DvdIndex
import io.github.manadthan.lmpplus.stream.DvdIndexer
import io.github.manadthan.lmpplus.stream.NetworkRetry
import io.github.manadthan.lmpplus.stream.ReadTrouble
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.TitleKeys
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.drive.DriveConnections
import io.github.pierrebog.lasermediaplayer.drive.DriveStatus
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * FEAT-007b — la copie d'un disque de l'appli : la logique ([DiscCopyFlow], `plus-stream`) branchée sur le lecteur
 * (bibliothèque native `plusdisc` : libdvdcss du fork déchiffre à la lecture, clés obtenues par authentification
 * auprès du lecteur) et sur la source cloud (S3 avec clé d'écriture ou Google Drive). Pendant la copie, le lecteur
 * est réservé comme pour une lecture (tiroir verrouillé, pas de reclassement).
 *
 * Journaux (logcat et dbz.log, donc « Exporter les journaux », FEAT-059) : étapes et causes seulement ; jamais la source, une clé, une URL signée, un jeton ni le nom du disque.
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
                    is DiscCopyFlow.Screen.Failed -> log(Log.WARN, "copie en échec : ${s.problem.kind}" + (s.problem.code?.let { " ($it)" } ?: ""))
                    is DiscCopyFlow.Screen.Done -> log(Log.INFO, "copie finie : reprise=${s.resumed} illisibles=${s.unreadableSectors}")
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

        /** FEAT-060 : un CD audio ne va que sur Google Drive. */
        override fun destinations(drive: String): List<CloudLibrary.SourceKind> =
            if (discIn(drive)?.kind == DiscKind.CD_AUDIO) destinations().filter { it == CloudLibrary.SourceKind.DRIVE } else destinations()

        override fun prepare(drive: String, destination: CloudLibrary.SourceKind): DiscCopyFlow.Job {
            if (discIn(drive)?.kind == DiscKind.CD_AUDIO) return prepareCd(drive)
            val stateDir = File(app.filesDir, "cloud-copy")
            val subfolder = UserPrefsStore(app).copySubfolder
            val retry = NetworkRetry(log = { log(Log.WARN, "copie : $it") })
            val target: Target = when (destination) {
                CloudLibrary.SourceKind.S3 -> {
                    val config = CloudLibraryHost.source()?.forWriting() ?: throw IOException("pas de clé d'écriture")
                    S3Target(CloudCopy(S3Client(config), stateDir, subfolder = subfolder, retry = retry))
                }
                CloudLibrary.SourceKind.DRIVE -> {
                    val config = CloudLibraryHost.drive() ?: throw IOException("Google Drive non configuré")
                    val client = CloudLibraryHost.driveWriterFor(config)
                    // vérifier l'accès écriture et le dossier cible avant d'ouvrir le lecteur USB
                    client.resolveSubfolderId(subfolder)
                    DriveTarget(DriveCopy(client, stateDir, subfolder = subfolder, retry = retry))
                }
            }
            val token = DriveConnections.fd(drive) ?: throw DiscGoneException(DriveReadException(DriveReadException.LASER_ERR_NO_DEVICE))
            val drives = (app as LaserApp).drives
            drives.startPlayback(drive)
            var disc: DriveDisc? = null
            try {
                disc = openDriveDisc(token) ?: throw IOException("lecteur inaccessible")
                log(Log.INFO, "disque ouvert, destination=$destination, ${disc.size / 2048} secteurs")
                val index = DvdIndexer.index(DecryptingSource(disc, NO_KEYS))
                return Job(drive, disc, index, target, retry)
            } catch (e: Throwable) {
                runCatching { disc?.close() }
                drives.endPlayback(drive, eject = false)
                throw e
            }
        }
    }

    private fun discIn(drive: String): DiscInfo? =
        ((app as LaserApp).drives.drives.value.firstOrNull { it.deviceName == drive }?.status as? DriveStatus.Ready)?.disc

    /** FEAT-060 — CD audio : titres et pochette que LMP a trouvés (MusicBrainz ou CD-Text), table des matières, dossier Drive. */
    private fun prepareCd(drive: String): DiscCopyFlow.Job {
        val library = CloudLibraryHost.drive() ?: throw IOException("Google Drive non configuré")
        val own = UserPrefsStore(app).cdFolder
        // client à part : celui de la bibliothèque reste en cache pour les DVD
        val client = if (own.isBlank()) CloudLibraryHost.driveWriterFor(library) else DriveClient(DriveConfig(own), GoogleAccount.writer)
        client.folderId()
        // la recherche des titres lit parfois le disque : la laisser finir avant de réserver le lecteur
        val limit = System.nanoTime() + LOOKUP_WAIT_NS
        while (discIn(drive)?.lookupDone == false && System.nanoTime() < limit) Thread.sleep(200)
        val album = discIn(drive)?.album
        val names = CdNames(album?.title, album?.artist, album?.year, album?.tracks.orEmpty().map { CdNames.TrackName(it.title, it.artist) },
                            album?.discNumber, album?.discCount, album?.discTitle)
        val token = DriveConnections.fd(drive) ?: throw DiscGoneException(DriveReadException(DriveReadException.LASER_ERR_NO_DEVICE))
        val drives = (app as LaserApp).drives
        drives.startPlayback(drive)
        var cd: NativeCd? = null
        try {
            cd = NativeCd.open(token) ?: throw IOException("lecteur inaccessible")
            val toc = cd.toc() ?: throw IOException("table des matières illisible")
            log(Log.INFO, "CD audio ouvert, ${toc.tracks.size} pistes, ${toc.sectors} secteurs, données=${toc.dataTracks}, titres=${album?.title != null}, disque=${album?.discNumber ?: "-"}/${album?.discCount ?: "-"}")
            val retry = NetworkRetry(log = { log(Log.WARN, "copie CD : $it") })
            val copy = CdCopy(client, File(app.filesDir, "cloud-copy"), File(app.cacheDir, "cd-copy"), toc, names, album?.cover,
                              retry = retry, log = { log(Log.INFO, "copie CD : $it") })
            return CdJob(drive, cd, copy, retry)
        } catch (e: Throwable) {
            runCatching { cd?.close() }
            drives.endPlayback(drive, eject = false)
            throw e
        }
    }

    private class CdJob(
        private val drive: String,
        private val cd: NativeCd,
        private val copy: CdCopy,
        private val retry: NetworkRetry,
    ) : DiscCopyFlow.Job {
        private var closed = false

        override fun plan(): CloudCopy.Plan = copy.plan().also { log(Log.INFO, "copie CD : plan ${it.javaClass.simpleName}") }
        override fun track() = copy.track
        override fun onNetworkLost(listener: (Boolean) -> Unit) { retry.listener = listener }
        override fun discard() = copy.discard()

        override fun run(
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            cancelled: () -> Boolean,
            paused: () -> Boolean,
            onLimit: (ReadTrouble) -> Boolean,
        ): CloudCopy.Outcome = journaled("copie CD", progress, onLimit) { p, trouble, limit ->
            copy.run(cd, plan, p, cancelled, paused, trouble, limit)
        }

        @Synchronized override fun close() {
            if (closed) return
            closed = true
            runCatching { cd.close() }
            (app as LaserApp).drives.endPlayback(drive, eject = false)
        }
    }

    /** FEAT-059 — une copie et sa trace : question des 1 %, fin ou cause d'échec, durée, secteurs illisibles. */
    private fun <T> journaled(
        what: String,
        progress: CloudCopy.Progress,
        onLimit: (ReadTrouble) -> Boolean,
        run: (CloudCopy.Progress, ReadTrouble, (ReadTrouble) -> Boolean) -> T,
    ): T {
        val t0 = System.nanoTime()
        val trouble = ReadTrouble()
        var done = 0L
        var total = 0L
        var end = "finie"
        try {
            return run({ d, t, bad -> done = d; total = t; progress.update(d, t, bad) }, trouble) {
                log(Log.WARN, "$what : plus de 1 % illisible à ${DiscCopyFlow.percentOf(done, total)} %, question posée · ${it.describe()}")
                onLimit(it).also { yes -> log(Log.INFO, "$what : ${if (yes) "continuer" else "arrêter"}") }
            }
        } catch (e: Throwable) {
            end = "arrêtée, ${CloudLibrary.describe(e)}"
            throw e
        } finally {
            log(Log.INFO, "$what $end à ${DiscCopyFlow.percentOf(done, total)} % en ${(System.nanoTime() - t0) / 1_000_000_000} s" +
                if (trouble.count > 0) " · ${trouble.describe()}" else "")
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
            trouble: ReadTrouble,
            onLimit: (ReadTrouble) -> Boolean,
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
            trouble: ReadTrouble,
            onLimit: (ReadTrouble) -> Boolean,
        ) = copy.run(disc, NO_KEYS, index, plan, progress, cancelled, paused, trouble, onLimit)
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
            trouble: ReadTrouble,
            onLimit: (ReadTrouble) -> Boolean,
        ) = copy.run(disc, NO_KEYS, index, plan, progress, cancelled, paused, trouble, onLimit)
        override fun discard(discId: String) = copy.discard(discId)
    }

    private class Job(
        private val drive: String,
        private val disc: DriveDisc,
        private val index: DvdIndex,
        private val target: Target,
        private val retry: NetworkRetry,
    ) : DiscCopyFlow.Job {
        private var closed = false

        override fun onNetworkLost(listener: (Boolean) -> Unit) { retry.listener = listener }

        override fun plan(): CloudCopy.Plan = target.plan(index).also { log(Log.INFO, "copie : plan ${it.javaClass.simpleName}") }

        override fun run(
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            cancelled: () -> Boolean,
            paused: () -> Boolean,
            onLimit: (ReadTrouble) -> Boolean,
        ): CloudCopy.Result {
            // les secteurs arrivent déchiffrés par libdvdcss : aucune clé de titre à fournir ici
            return journaled("copie", progress, onLimit) { p, trouble, limit ->
                target.run(disc, index, plan, p, cancelled, paused, trouble, limit)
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

    private fun log(priority: Int, msg: String) = SessionLog.tagged(app, TAG, priority, msg)

    private val NO_KEYS = TitleKeys(emptyMap())
    private const val LOOKUP_WAIT_NS = 20_000_000_000L
    private const val TAG = "LmpPlus/Copy"
}
