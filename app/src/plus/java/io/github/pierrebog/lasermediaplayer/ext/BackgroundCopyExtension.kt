package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import io.github.manadthan.lmpplus.copy.openDriveDisc
import io.github.manadthan.lmpplus.library.BackgroundCopyController
import io.github.manadthan.lmpplus.library.BackgroundCopyController.State
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.library.DiscCopyFlow
import io.github.manadthan.lmpplus.storage.SessionLog
import io.github.manadthan.lmpplus.storage.UserPrefsStore
import io.github.manadthan.lmpplus.stream.CachedSource
import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.CloudPlayback
import io.github.manadthan.lmpplus.stream.DecryptingSource
import io.github.manadthan.lmpplus.stream.DriveCopy
import io.github.manadthan.lmpplus.stream.DvdIndexer
import io.github.manadthan.lmpplus.stream.LocalIsoServer
import io.github.manadthan.lmpplus.stream.PriorityByteSource
import io.github.manadthan.lmpplus.stream.NetworkRetry
import io.github.manadthan.lmpplus.stream.ReadTrouble
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.TitleKeys
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.drive.DriveConnections
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import io.github.pierrebog.lasermediaplayer.ui.player.PillButton
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * FEAT-015 — copie d'un DVD-Vidéo physique vers le cloud (S3 / Google Drive) en tâche de fond pendant sa lecture.
 *
 * Ouvre le disque **une seule fois** via `DriveDisc` (`NativeDisc` / `plusdisc`) et partage le lecteur grâce à
 * [PriorityByteSource] :
 *  - la lecture passe par [CachedSource] + [LocalIsoServer] avec priorité haute ;
 *  - la copie passe par [BackgroundCopyController] (`DiscCopier` → `CloudCopy` / `DriveCopy`) avec priorité basse.
 *
 * Si aucune source cloud en écriture n'est configurée, ou pour tout autre type de disque / image ISO, [open] renvoie
 * `null` et la lecture suit le chemin normal sans modification (S5).
 */
internal class BackgroundCopyExtension(private val app: LaserApp) : PlaybackExtension {

    override fun open(request: PlaybackRequest, player: PlayerAccess): PlaybackSession? {
        if (request.image != null) return null
        if (request.row.kind != DiscKind.DVD_VIDEO || request.row.mode != PlayMode.MENUS) return null
        val drive = request.disc.deviceName
        val token = DriveConnections.fd(drive) ?: return null
        CloudLibraryHost.get(app)
        val destinations = availableDestinations()
        if (destinations.isEmpty()) return null
        val prefs = UserPrefsStore(app)
        val destination = resolveDestination(prefs.backgroundCopyDestination, destinations)

        val disc = openDriveDisc(token) ?: return null
        val shared = PriorityByteSource(disc)
        val server = try {
            val cached = CachedSource(
                shared.highPriority(),
                ramBytes = 16L * 1024 * 1024,
                maxParallel = 1,
                timeoutMs = 30_000L,
                maxWindowBlocks = 2,
                adaptiveWindow = false,
            )
            LocalIsoServer(cached).start()
        } catch (e: Throwable) {
            Log.w(TAG, "FEAT-015: cannot start shared local server, falling back to direct playback", e)
            runCatching { shared.close() }
            return null
        }

        val main = Handler(Looper.getMainLooper())
        val io = Executors.newSingleThreadExecutor { r -> Thread(r, "LmpPlus-bg-copy").apply { isDaemon = true } }
        val stateDir = File(app.filesDir, "cloud-copy")
        val low = shared.lowPriority()

        // FEAT-059 : les secteurs illisibles dans dbz.log, copie finie ou non
        fun journaled(progress: CloudCopy.Progress, run: (CloudCopy.Progress, ReadTrouble) -> CloudCopy.Result): CloudCopy.Result {
            val trouble = ReadTrouble()
            var percent = 0
            try {
                return run({ d, t, bad -> percent = DiscCopyFlow.percentOf(d, t); progress.update(d, t, bad) }, trouble)
            } finally {
                if (trouble.count > 0)
                    SessionLog.tagged(app, TAG, Log.WARN, "copie pendant la lecture, à $percent % · ${trouble.describe()}")
            }
        }

        val retry = NetworkRetry(log = { SessionLog.tagged(app, TAG, Log.WARN, "copie pendant la lecture : $it") })   // FEAT-062
        val backend = object : BackgroundCopyController.Backend {
            override fun prepare(): BackgroundCopyController.Job {
                val index = DvdIndexer.index(DecryptingSource(low, NO_KEYS))
                val subfolder = prefs.copySubfolder
                return when (destination) {
                    CloudLibrary.SourceKind.S3 -> {
                        val config = CloudLibraryHost.source()?.forWriting() ?: throw IOException("pas de clé d'écriture")
                        val copy = CloudCopy(S3Client(config), stateDir, subfolder = subfolder, retry = retry)
                        object : BackgroundCopyController.Job {
                            override fun plan() = copy.plan(index)
                            override fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, paused: () -> Boolean) =
                                journaled(progress) { p, trouble -> copy.run(low, NO_KEYS, index, plan, p, paused = paused, trouble = trouble) }
                        }
                    }
                    CloudLibrary.SourceKind.DRIVE -> {
                        val config = CloudLibraryHost.drive() ?: throw IOException("Google Drive non configuré")
                        val client = CloudLibraryHost.driveWriterFor(config)
                        client.resolveSubfolderId(subfolder)
                        val copy = DriveCopy(client, stateDir, subfolder = subfolder, retry = retry)
                        object : BackgroundCopyController.Job {
                            override fun plan() = copy.plan(index)
                            override fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, paused: () -> Boolean) =
                                journaled(progress) { p, trouble -> copy.run(low, NO_KEYS, index, plan, p, paused = paused, trouble = trouble) }
                        }
                    }
                }
            }
        }

        val uiState = mutableStateOf(BackgroundCopyController.UiState())
        var notifiedDone = false
        val controller = BackgroundCopyController(backend, background = { io.execute(it) }, post = { main.post(it) })
        controller.listener = { next ->
            uiState.value = next
            when (val st = next.state) {
                is State.Done -> if (!notifiedDone) {
                    notifiedDone = true
                    SessionLog.tagged(app, TAG, Log.INFO, "copie pendant la lecture finie : reprise=${st.resumed} illisibles=${st.unreadableSectors}")
                    CloudLibraryHost.get(app).copied(st.key)
                    Toast.makeText(app, app.getString(R.string.bg_copy_done_toast), Toast.LENGTH_LONG).show()
                }
                is State.Failed -> SessionLog.tagged(app, TAG, Log.WARN,
                    "copie pendant la lecture en échec : ${st.problem.kind}" + (st.problem.code?.let { " ($it)" } ?: ""))
                else -> {}
            }
        }

        if (prefs.autoBackgroundCopy) {
            controller.start(automatic = true)
        }

        return object : PlaybackSession {
            private var closed = false

            override val mediaMrl: String = server.url
            override val mediaOptions: List<String> = CloudPlayback.MEDIA_OPTIONS

            override fun interceptExit(onConfirmExit: () -> Unit): Boolean =
                controller.requestExit(onConfirmExit)

            override val controls: (@Composable (Dp, TextUnit) -> Unit) = { height, fontSize ->
                val cur = uiState.value
                val (label, icon) = when (val st = cur.state) {
                    State.Idle -> stringResource(R.string.bg_copy_btn) to R.drawable.ic_download
                    State.Preparing -> stringResource(R.string.bg_copy_preparing) to R.drawable.ic_download
                    is State.Copying -> stringResource(R.string.bg_copy_percent, st.percent) to R.drawable.ic_download
                    is State.Paused -> stringResource(R.string.bg_copy_paused, st.percent) to R.drawable.ic_download
                    is State.Done, is State.AlreadyCopied -> stringResource(R.string.bg_copy_done_btn) to R.drawable.ic_check
                    is State.Failed -> stringResource(R.string.bg_copy_failed_btn) to R.drawable.ic_download
                }
                PillButton(
                    icon = icon,
                    text = label,
                    description = label,
                    height = height,
                    fontSize = fontSize,
                    onClick = {
                        when (cur.state) {
                            is State.AlreadyCopied -> Toast.makeText(app, app.getString(R.string.bg_copy_already_toast), Toast.LENGTH_SHORT).show()
                            is State.Done -> Toast.makeText(app, app.getString(R.string.bg_copy_done_toast), Toast.LENGTH_SHORT).show()
                            else -> controller.toggle()
                        }
                    },
                )
            }

            override val screen: (@Composable () -> Unit) = {
                val cur = uiState.value
                if (cur.exitDialog) {
                    val pauseFocus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { runCatching { pauseFocus.requestFocus() } }
                    AlertDialog(
                        onDismissRequest = { controller.dismissExitDialog() },
                        title = { Text(stringResource(R.string.bg_copy_exit_title)) },
                        text = { Text(stringResource(R.string.bg_copy_exit_message, cur.percent)) },
                        confirmButton = {
                            TextButton(
                                onClick = { controller.confirmExitPause() },
                                modifier = Modifier.focusRequester(pauseFocus),
                            ) {
                                Text(stringResource(R.string.bg_copy_exit_pause))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { controller.confirmExitContinue() }) {
                                Text(stringResource(R.string.bg_copy_exit_continue))
                            }
                        },
                    )
                }
            }

            override fun close() {
                if (closed) return
                closed = true
                val handoff = controller.handoffToForeground
                controller.stopAndAwait(3_000L)
                runCatching { server.close() }
                runCatching { shared.close() }
                io.shutdown()
                if (handoff) {
                    main.post {
                        DiscCopyHost.get(app).start(
                            drive = drive,
                            title = request.disc.title,
                            preferredDestination = destination,
                            autoResume = true,
                        )
                    }
                }
            }
        }
    }

    companion object {
        private val NO_KEYS = TitleKeys(emptyMap())
        private const val TAG = "LmpPlus/BgCopy"

        internal fun availableDestinations(): List<CloudLibrary.SourceKind> = buildList {
            if (CloudLibraryHost.source()?.forWriting() != null) add(CloudLibrary.SourceKind.S3)
            if (CloudLibraryHost.drive() != null) add(CloudLibrary.SourceKind.DRIVE)
        }

        internal fun resolveDestination(
            saved: String?,
            available: List<CloudLibrary.SourceKind>,
        ): CloudLibrary.SourceKind {
            val parsed = when (saved) {
                CloudLibrary.SourceKind.S3.name -> CloudLibrary.SourceKind.S3
                CloudLibrary.SourceKind.DRIVE.name -> CloudLibrary.SourceKind.DRIVE
                else -> null
            }
            return if (parsed != null && parsed in available) parsed else available.first()
        }

        internal fun destinationLabel(context: Context, saved: String?): String {
            CloudLibraryHost.get(context)
            val available = availableDestinations()
            if (available.isEmpty()) return "Aucune source en écriture"
            val chosen = resolveDestination(saved, available)
            return if (chosen == CloudLibrary.SourceKind.DRIVE) "Google Drive" else "S3 / Backblaze B2"
        }
    }
}
