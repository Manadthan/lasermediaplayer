package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.CopyCancelledException
import io.github.manadthan.lmpplus.stream.CopyPausedException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * FEAT-015 — machine à états de la copie DVD → cloud en tâche de fond pendant la lecture, hors Compose (testée sur
 * JVM). Toutes les erreurs (réseau, quota, autorisation, disque rayé) restent confinées à l'état [State.Failed] et
 * n'interrompent jamais la lecture (S6). Une mise en pause (bouton OSD, sortie avant 100 % ou bascule vers l'écran de
 * copie dédié) laisse les parties déjà envoyées intactes sur S3 / Google Drive pour reprise ultérieure (S3).
 */
class BackgroundCopyController(
    private val backend: Backend,
    private val background: (() -> Unit) -> Unit,
    private val post: (() -> Unit) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Opérations bloquantes (indexation, plan, envoi) exécutées hors du fil principal. */
    interface Backend {
        fun prepare(): Job
    }

    interface Job {
        fun plan(): CloudCopy.Plan
        fun run(
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            paused: () -> Boolean,
        ): CloudCopy.Result
    }

    sealed interface State {
        data object Idle : State
        data object Preparing : State
        data class Copying(
            val doneBytes: Long,
            val totalBytes: Long,
            val unreadable: Long = 0,
        ) : State {
            val percent: Int get() = DiscCopyFlow.percentOf(doneBytes, totalBytes)
        }
        data class Paused(val doneBytes: Long, val totalBytes: Long) : State {
            val percent: Int get() = DiscCopyFlow.percentOf(doneBytes, totalBytes)
        }
        data class AlreadyCopied(val key: String) : State
        data class Done(val key: String, val unreadableSectors: Long, val resumed: Boolean) : State
        data class Failed(val problem: DiscCopyFlow.Problem) : State
    }

    data class UiState(
        val state: State = State.Idle,
        val exitDialog: Boolean = false,
    ) {
        val active: Boolean get() = state is State.Preparing || state is State.Copying
        val percent: Int get() = when (state) {
            is State.Copying -> state.percent
            is State.Paused -> state.percent
            is State.Done -> 100
            else -> 0
        }
    }

    var ui: UiState = UiState()
        private set(value) { field = value; listener(value) }
    var listener: (UiState) -> Unit = {}

    /** Vrai si l'utilisateur a choisi « Continuer la copie » dans le dialogue de sortie (S3). */
    @Volatile var handoffToForeground: Boolean = false
        private set

    private var generation = 0
    @Volatile private var pauseRequested = false
    @Volatile private var activeLatch: CountDownLatch? = null
    private var pendingExit: (() -> Unit)? = null

    /** Démarre (ou reprend) la copie en tâche de fond. */
    fun start(automatic: Boolean = false) {
        val s = ui.state
        if (s is State.Preparing || s is State.Copying || s is State.Done) return
        if (automatic && s is State.AlreadyCopied) return
        val gen = ++generation
        pauseRequested = false
        ui = ui.copy(state = State.Preparing)
        val latch = CountDownLatch(1)
        activeLatch = latch
        background {
            var lastDone = (s as? State.Paused)?.doneBytes ?: 0L
            var lastTotal = (s as? State.Paused)?.totalBytes ?: 0L
            try {
                val job = backend.prepare()
                if (pauseRequested || gen != generation) {
                    post { if (gen == generation) ui = ui.copy(state = State.Paused(lastDone, lastTotal)) }
                    return@background
                }
                val plan = job.plan()
                if (plan is CloudCopy.Plan.AlreadyCopied) {
                    post { if (gen == generation) ui = ui.copy(state = State.AlreadyCopied(plan.key)) }
                    return@background
                }
                if (plan is CloudCopy.Plan.Resume) {
                    lastDone = plan.doneBytes
                    lastTotal = plan.totalBytes
                }
                post { if (gen == generation) ui = ui.copy(state = State.Copying(lastDone, lastTotal)) }
                var lastUpdate = Long.MIN_VALUE
                val res = job.run(
                    plan,
                    progress = { done, total, bad ->
                        lastDone = done
                        lastTotal = total
                        val now = clock()
                        if (done < total && lastUpdate != Long.MIN_VALUE && now - lastUpdate < UPDATE_EVERY_MS) return@run
                        lastUpdate = now
                        post {
                            if (gen == generation && ui.state is State.Copying) {
                                ui = ui.copy(state = State.Copying(done, total, bad))
                            }
                        }
                    },
                    paused = { pauseRequested || gen != generation },
                )
                post {
                    if (gen == generation) {
                        ui = ui.copy(
                            state = State.Done(res.key, res.report.unreadable.sumOf { it.count }, res.resumed),
                            exitDialog = false,
                        )
                        // si l'utilisateur avait le dialogue ouvert au moment du 100 %, on peut sortir
                        val exit = pendingExit
                        pendingExit = null
                        exit?.invoke()
                    }
                }
            } catch (_: CopyPausedException) {
                post { if (gen == generation) ui = ui.copy(state = State.Paused(lastDone, lastTotal)) }
            } catch (_: CopyCancelledException) {
                post { if (gen == generation) ui = ui.copy(state = State.Paused(lastDone, lastTotal)) }
            } catch (e: Throwable) {
                if (pauseRequested) {
                    post { if (gen == generation) ui = ui.copy(state = State.Paused(lastDone, lastTotal)) }
                } else {
                    val problem = DiscCopyFlow.problemOf(e)
                    post { if (gen == generation) ui = ui.copy(state = State.Failed(problem)) }
                }
            } finally {
                latch.countDown()
            }
        }
    }

    /** Bouton OSD : démarre/reprend si inactif/en pause/en erreur ; met en pause si actif. */
    fun toggle() {
        when (ui.state) {
            State.Idle, is State.Paused, is State.Failed -> start(automatic = false)
            State.Preparing, is State.Copying -> pause()
            is State.AlreadyCopied, is State.Done -> {}
        }
    }

    /** Met la copie en pause proprement (les parties déjà envoyées restent sur le cloud). */
    fun pause() {
        if (!ui.active) return
        pauseRequested = true
    }

    /**
     * S3 — sortie du lecteur : si une copie est en cours, affiche le dialogue et renvoie `true`.
     * Sinon renvoie `false` (sortie immédiate).
     */
    fun requestExit(onConfirmExit: () -> Unit): Boolean {
        if (!ui.active) return false
        pendingExit = onConfirmExit
        ui = ui.copy(exitDialog = true)
        return true
    }

    /** Retour sur le dialogue S3 : ferme le dialogue et poursuit la lecture + copie. */
    fun dismissExitDialog() {
        if (!ui.exitDialog) return
        pendingExit = null
        ui = ui.copy(exitDialog = false)
    }

    /** Dialogue S3 — « Mettre en pause » (focus d'arrivée) : pause propre et fermeture du lecteur. */
    fun confirmExitPause() {
        if (!ui.exitDialog) return
        handoffToForeground = false
        pauseRequested = true
        val exit = pendingExit
        pendingExit = null
        ui = ui.copy(exitDialog = false)
        exit?.invoke()
    }

    /** Dialogue S3 — « Continuer la copie » : ferme la lecture puis bascule vers l'écran de copie dédié. */
    fun confirmExitContinue() {
        if (!ui.exitDialog) return
        handoffToForeground = true
        pauseRequested = true
        val exit = pendingExit
        pendingExit = null
        ui = ui.copy(exitDialog = false)
        exit?.invoke()
    }

    /** Arrête proprement le fil de copie avant fermeture du lecteur USB (`DriveDisc.close`). */
    fun stopAndAwait(timeoutMs: Long = 3_000L) {
        pauseRequested = true
        generation++
        val latch = activeLatch ?: return
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    companion object {
        const val UPDATE_EVERY_MS = 250L
    }
}
