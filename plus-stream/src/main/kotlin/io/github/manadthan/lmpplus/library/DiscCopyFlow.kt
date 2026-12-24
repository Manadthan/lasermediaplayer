package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.CopyCancelledException
import io.github.manadthan.lmpplus.stream.CopyPausedException
import io.github.manadthan.lmpplus.stream.DiscGoneException
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.DriveReadException
import io.github.manadthan.lmpplus.stream.MissingTitleKeyException
import io.github.manadthan.lmpplus.stream.NotDvdVideoException
import io.github.manadthan.lmpplus.stream.ReadTrouble
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.S3Exception
import io.github.manadthan.lmpplus.stream.TooManyUnreadableException
import java.io.Closeable
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * FEAT-007b — la logique des écrans « Copier ce disque dans la bibliothèque », hors Compose (testée sur JVM) : quel
 * écran, quel focus, quel message ; même découpage que [CloudLibrary] ([background] pour le travail, [post] pour les
 * résultats, un résultat arrivé après un Retour est ignoré).
 *
 * Écrans : choix de la destination (si S3 et Drive sont disponibles) → préparation (lecture de l'index du disque, état
 * de la source) → « Reprendre la copie » (S3) ou « déjà copié » (S4) ou copie directe → copie (pourcentage, débit,
 * temps restant ; Retour = « Annuler ? », Non par défaut) → fini (S1) ou message d'erreur distinct (S5).
 */
class DiscCopyFlow(
    private val backend: Backend,
    private val background: (() -> Unit) -> Unit,
    private val post: (() -> Unit) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Ce que la logique demande à l'appli ; [prepare] et les méthodes de [Job] sont appelées hors du fil principal. */
    interface Backend {
        /** Destinations prêtes à recevoir une copie (S3 avec clé d'écriture, Google Drive). */
        fun destinations(drive: String): List<CloudLibrary.SourceKind> = destinations()
        /** Destinations, quel que soit le disque. */
        fun destinations(): List<CloudLibrary.SourceKind> =
            if (canWrite()) listOf(CloudLibrary.SourceKind.S3) else emptyList()
        /** Une clé d'écriture est enregistrée dans la source S3 (compatibilité tests S3). */
        fun canWrite(): Boolean = false
        /** Ouvre le disque du lecteur [drive] et lit son index pour [destination] ; lève [DiscGoneException], [IOException]… */
        fun prepare(drive: String, destination: CloudLibrary.SourceKind): Job = prepare(drive)
        /** Compatibilité : préparation S3 par défaut. */
        fun prepare(drive: String): Job = throw UnsupportedOperationException()
    }

    /** Un disque ouvert pour la copie (lecteur réservé jusqu'à [close]). */
    interface Job : Closeable {
        fun plan(): CloudCopy.Plan
        fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, cancelled: () -> Boolean): CloudCopy.Outcome =
            throw UnsupportedOperationException()
        fun run(
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            cancelled: () -> Boolean,
            paused: () -> Boolean,
        ): CloudCopy.Outcome = run(plan, progress, cancelled)
        /** FEAT-059 — [onLimit] : plus de 1 % illisible, continuer ? Appelé sur le fil de la copie, qui attend la réponse. */
        fun run(
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            cancelled: () -> Boolean,
            paused: () -> Boolean,
            onLimit: (ReadTrouble) -> Boolean,
        ): CloudCopy.Outcome = run(plan, progress, cancelled, paused)
        /** CD audio (FEAT-060) : piste en cours et nombre de pistes ; null pour un DVD. Lu pendant [run]. */
        fun track(): Pair<Int, Int>? = null
        /** FEAT-062 — [listener] reçoit vrai quand la copie attend le réseau, faux quand l'envoi reprend. Posé avant [run]. */
        fun onNetworkLost(listener: (Boolean) -> Unit) {}
        /** Abandonne l'envoi interrompu de ce disque (« Recommencer » depuis l'écran de reprise). */
        fun discard()
    }

    enum class Kind {
        /** Pas de clé d'écriture dans la source : la saisir dans « Modifier la source ». */
        NO_WRITE_KEY,
        /** La source refuse l'écriture (clé sans droit d'écriture). */
        WRITE_DENIED,
        /** Accès Google Drive en écriture à autoriser ou compte Google à reconnecter. */
        GOOGLE_AUTH,
        /** Quota Google Drive atteint : la copie pourra reprendre plus tard. */
        DRIVE_QUOTA,
        /** Dossier Google Drive configuré introuvable. */
        FOLDER_NOT_FOUND,
        /** Espace de stockage insuffisant (plafond du compte atteint). */
        NO_SPACE,
        /** Clé CSS d'un titre introuvable : rien n'est copié chiffré. */
        CSS_KEY,
        /** Trop de secteurs illisibles (> 1 % du disque). */
        UNREADABLE,
        /** Disque retiré, lecteur débranché. */
        DISC_GONE,
        /** Réseau perdu : la copie pourra reprendre. */
        NETWORK,
        NOT_DVD,
        OTHER,
    }

    data class Problem(val kind: Kind, val code: String? = null) {
        /** L'envoi est gardé : « Reprendre la copie » à la prochaine copie de ce disque (S3). */
        val resumable get() = kind == Kind.NETWORK || kind == Kind.DISC_GONE || kind == Kind.DRIVE_QUOTA || kind == Kind.GOOGLE_AUTH
    }

    enum class Focus { PAUSE, CANCEL, NO, CONTINUE, RESUME, DO_NOTHING, OK, DEST_S3, DEST_DRIVE, RECONNECT }

    sealed interface Screen {
        data object Closed : Screen
        /** Plusieurs destinations disponibles (S3 et Google Drive) : choisir où copier ; focus sur la dernière choisie. */
        data class ChooseDestination(
            val title: String,
            val destinations: List<CloudLibrary.SourceKind>,
            val focusKind: CloudLibrary.SourceKind,
        ) : Screen {
            val focus get() = if (focusKind == CloudLibrary.SourceKind.DRIVE) Focus.DEST_DRIVE else Focus.DEST_S3
        }
        /** Lecture de l'index du disque et de la source ; Annuler (focus). */
        data class Preparing(val title: String) : Screen { val focus get() = Focus.CANCEL }
        /** S3 — une copie de ce disque a été interrompue : « Reprendre la copie » (focus) ou « Recommencer ». */
        data class ResumeOffer(val title: String, val plan: CloudCopy.Plan.Resume) : Screen {
            val focus get() = Focus.RESUME
            val percent get() = percentOf(plan.doneBytes, plan.totalBytes)
        }
        /** S4 — ce disque est déjà dans la source : « Ne rien faire » (focus) ou « Recopier ». */
        data class AlreadyCopied(val title: String, val key: String) : Screen { val focus get() = Focus.DO_NOTHING }
        /**
         * S1 — copie en cours. [bytesPerSecond] et [remainingMs] : null tant que la mesure n'est pas significative
         * ([MEASURE_AFTER_MS]). [askCancel] : « Annuler la copie ? » affiché, « Non » a le focus. [cancelling] : arrêt en
         * cours (abandon de l'envoi). [askContinue] (FEAT-059) : plus de 1 % illisible, « Continuer malgré tout » (focus) ou
         * « Arrêter la copie » ; la copie attend la réponse, Retour ne répond pas. [pausing] : mise en pause en cours (les parties déjà envoyées sont conservées).
         */
        data class Copying(
            val title: String,
            val doneBytes: Long,
            val totalBytes: Long,
            val unreadable: Long = 0,
            val bytesPerSecond: Long? = null,
            val remainingMs: Long? = null,
            val askCancel: Boolean = false,
            val cancelling: Boolean = false,
            val pausing: Boolean = false,
            val askContinue: Boolean = false,
            /** CD audio : piste en cours, nombre de pistes. */
            val track: Pair<Int, Int>? = null,
            /** Coupure : la copie attend et réessaie seule (FEAT-062). */
            val networkLost: Boolean = false,
        ) : Screen {
            val percent get() = percentOf(doneBytes, totalBytes)
            val focus get() = if (askContinue) Focus.CONTINUE else if (askCancel) Focus.NO else Focus.PAUSE
        }
        /** S1 — copie terminée sous [key] ; [unreadableSectors] remplacés par des zéros. OK (focus) → la bibliothèque. */
        data class Done(
            val title: String,
            val key: String,
            val unreadableSectors: Long,
            val resumed: Boolean,
            val audioCd: Boolean = false,
            val dataSkipped: Boolean = false,
        ) : Screen {
            val focus get() = Focus.OK
        }
        /** S5 — un message par cause ; OK (focus), ou « Autoriser Google Drive » si GOOGLE_AUTH. */
        data class Failed(val title: String, val problem: Problem) : Screen {
            val focus get() = if (problem.kind == Kind.GOOGLE_AUTH) Focus.RECONNECT else Focus.OK
        }
    }

    var screen: Screen = Screen.Closed
        private set(value) { field = value; listener(value) }
    var listener: (Screen) -> Unit = {}

    private var generation = 0
    private var job: Job? = null
    private var lastDestination = CloudLibrary.SourceKind.S3
    private var pendingDrive: String? = null
    private var pendingTitle: String? = null
    @Volatile private var cancelRequested = false
    @Volatile private var pauseRequested = false
    @Volatile private var continueAnswer: Answer? = null

    /** « Copier ce disque dans la bibliothèque » sur le disque [title] du lecteur [drive]. */
    fun start(
        drive: String,
        title: String,
        preferredDestination: CloudLibrary.SourceKind? = null,
        autoResume: Boolean = false,
    ) {
        if (screen != Screen.Closed) return
        val dests = backend.destinations(drive)
        if (dests.isEmpty()) { screen = Screen.Failed(title, Problem(Kind.NO_WRITE_KEY)); return }
        pendingDrive = drive
        pendingTitle = title
        if (preferredDestination != null && preferredDestination in dests) {
            lastDestination = preferredDestination
            prepareFor(drive, title, preferredDestination, autoResume)
        } else if (dests.size == 1) {
            prepareFor(drive, title, dests.single(), autoResume)
        } else {
            val focus = if (lastDestination in dests) lastDestination else dests.first()
            screen = Screen.ChooseDestination(title, dests, focus)
        }
    }

    /** Choix de la destination (S3 ou Google Drive) quand les deux sont disponibles. */
    fun chooseDestination(destination: CloudLibrary.SourceKind) {
        val s = screen as? Screen.ChooseDestination ?: return
        if (destination !in s.destinations) return
        lastDestination = destination
        val drive = pendingDrive ?: return
        prepareFor(drive, s.title, destination)
    }

    /** L'utilisateur vient d'autoriser Google Drive en écriture depuis l'écran d'erreur : relancer la copie. */
    fun googleAuthorized() {
        val s = screen as? Screen.Failed ?: return
        if (s.problem.kind != Kind.GOOGLE_AUTH) return
        val drive = pendingDrive ?: return
        prepareFor(drive, s.title, CloudLibrary.SourceKind.DRIVE)
    }

    /** Échec de la connexion Google interactive (ex. code 10 = client OAuth absent, 12501 = annulé). */
    fun googleAuthFailed(code: String) {
        val s = screen as? Screen.Failed ?: return
        if (s.problem.kind != Kind.GOOGLE_AUTH) return
        screen = s.copy(problem = Problem(Kind.GOOGLE_AUTH, code))
    }

    private fun prepareFor(
        drive: String,
        title: String,
        destination: CloudLibrary.SourceKind,
        autoResume: Boolean = false,
    ) {
        val gen = ++generation
        screen = Screen.Preparing(title)
        background {
            var opened: Job? = null
            val r = runCatching { backend.prepare(drive, destination).also { opened = it }.let { it to it.plan() } }
            post {
                if (gen != generation) { opened?.let(::closeQuietly); return@post }
                r.fold(
                    onSuccess = { (j, plan) ->
                        job = j
                        when (plan) {
                            is CloudCopy.Plan.Resume -> if (autoResume) copy(title, plan) else screen = Screen.ResumeOffer(title, plan)
                            is CloudCopy.Plan.AlreadyCopied -> screen = Screen.AlreadyCopied(title, plan.key)
                            is CloudCopy.Plan.Fresh -> copy(title, plan)
                        }
                    },
                    onFailure = { e -> opened?.let(::closeQuietly); fail(title, e) },
                )
            }
        }
    }

    /** « Reprendre la copie » (S3). */
    fun resume() {
        val s = screen as? Screen.ResumeOffer ?: return
        copy(s.title, s.plan)
    }

    /** « Recommencer » depuis l'écran de reprise : l'envoi interrompu est abandonné, nouvelle copie. */
    fun restart() {
        val s = screen as? Screen.ResumeOffer ?: return
        val j = job ?: return
        val gen = ++generation
        screen = Screen.Preparing(s.title)
        background {
            val r = runCatching { j.discard(); j.plan() }
            post {
                if (gen != generation) return@post
                r.fold(onSuccess = { plan ->
                    when (plan) {
                        is CloudCopy.Plan.AlreadyCopied -> screen = Screen.AlreadyCopied(s.title, plan.key)
                        else -> copy(s.title, plan)
                    }
                }, onFailure = { fail(s.title, it) })
            }
        }
    }

    /** « Recopier » (S4) : nouvelle copie par-dessus. */
    fun recopy() {
        val s = screen as? Screen.AlreadyCopied ?: return
        copy(s.title, CloudCopy.Plan.AlreadyCopied(s.key))
    }

    /** « Mettre en pause » pendant la copie : s'arrête au bloc suivant en conservant les parties déjà envoyées. */
    fun pause() {
        val s = screen as? Screen.Copying ?: return
        if (!s.cancelling && !s.pausing && !s.askCancel && !s.askContinue) {
            pauseRequested = true
            screen = s.copy(pausing = true)
        }
    }

    /** « Annuler » pendant la copie : demande confirmation (« Non » a le focus). */
    fun askCancel() {
        val s = screen as? Screen.Copying ?: return
        if (!s.cancelling && !s.pausing && !s.askContinue) screen = s.copy(askCancel = true)
    }

    /** Réponse à « Annuler la copie ? ». Oui : la copie s'arrête au bloc suivant, l'envoi est abandonné. */
    fun answerCancel(yes: Boolean) {
        val s = screen as? Screen.Copying ?: return
        if (!s.askCancel) return
        if (yes) { cancelRequested = true; screen = s.copy(askCancel = false, cancelling = true) }
        else screen = s.copy(askCancel = false)
    }

    /**
     * FEAT-059 — réponse à « Continuer malgré tout ? » : oui = le reste du disque est copié, zones illisibles à zéro ;
     * non = la copie s'arrête, l'envoi est abandonné ([Kind.UNREADABLE]).
     */
    fun answerContinue(yes: Boolean) {
        val s = screen as? Screen.Copying ?: return
        if (!s.askContinue) return
        screen = s.copy(askContinue = false)
        continueAnswer?.give(yes)
        continueAnswer = null
    }

    /** Sur le fil de la copie : pose la question et attend. Annulation, pause ou fermeture entre-temps : la copie le verra. */
    private fun askContinue(gen: Int, trouble: ReadTrouble): Boolean {
        val bad = trouble.count.toLong()
        val answer = Answer()
        post {
            val c = screen as? Screen.Copying
            if (gen == generation && c != null && !c.cancelling && !c.pausing) {
                continueAnswer = answer
                screen = c.copy(unreadable = bad, askCancel = false, askContinue = true)
            }
        }
        return answer.await { cancelRequested || pauseRequested || gen != generation }
    }

    private class Answer {
        private val latch = CountDownLatch(1)
        @Volatile private var yes = false
        fun give(value: Boolean) { yes = value; latch.countDown() }
        /** La réponse ; vrai dès que [moot] (la copie s'arrête d'elle-même au contrôle suivant). */
        fun await(moot: () -> Boolean): Boolean {
            while (!latch.await(ANSWER_POLL_MS, TimeUnit.MILLISECONDS)) if (moot()) return true
            return yes
        }
    }

    /** OK sur l'écran de fin ou d'erreur ; renvoie la clé copiée (la bibliothèque la met au focus), sinon null. */
    fun acknowledge(): String? {
        val key = (screen as? Screen.Done)?.key
        if (screen is Screen.Done || screen is Screen.Failed) screen = close()
        return key
    }

    /** Retour (manette ou système). */
    fun back() {
        when (val s = screen) {
            is Screen.Copying -> if (s.askCancel) answerCancel(false) else askCancel()     // sans effet si askContinue
            Screen.Closed -> {}
            else -> screen = close()                 // préparation, reprise, déjà copié (= ne rien faire), fin, erreur
        }
    }

    /** « Ne rien faire » (S4). */
    fun doNothing() { if (screen is Screen.AlreadyCopied) screen = close() }

    private fun copy(title: String, plan: CloudCopy.Plan) {
        val j = job ?: return
        val gen = ++generation
        cancelRequested = false
        pauseRequested = false
        val total = (plan as? CloudCopy.Plan.Resume)?.totalBytes ?: 0L
        val startBytes = (plan as? CloudCopy.Plan.Resume)?.doneBytes ?: 0L
        screen = Screen.Copying(title, startBytes, total)
        val meter = Meter(clock(), startBytes)
        var lostAt = 0L                                              // fil principal
        j.onNetworkLost { lost ->
            val now = clock()
            post {
                if (lost) lostAt = now else meter.skip(now - lostAt)
                val c = screen as? Screen.Copying
                if (gen == generation && c != null) screen = c.copy(networkLost = lost)
            }
        }
        background {
            val r = runCatching {
                j.run(plan, progress@{ done, all, bad ->
                    val now = clock()
                    if (!meter.due(now, done, all)) return@progress
                    val track = j.track()
                    post {
                        val c = screen as? Screen.Copying
                        if (gen == generation && c != null) {
                            val speed = meter.speed(now, done)
                            screen = c.copy(doneBytes = done, totalBytes = all, unreadable = bad, track = track, bytesPerSecond = speed,
                                            remainingMs = speed?.let { (all - done) * 1000 / it })
                        }
                    }
                }, cancelled = { cancelRequested || gen != generation }, paused = { pauseRequested }, onLimit = { askContinue(gen, it) })
            }
            post {
                if (gen != generation) return@post
                r.fold(
                    onSuccess = { res ->
                        screen = Screen.Done(title, res.key, res.unreadableSectors, res.resumed, res.audioCd, res.dataSkipped)
                        closeJob()
                    },
                    onFailure = { e ->
                        if (e is CopyCancelledException || e is CopyPausedException) { screen = close(); return@post }
                        fail(title, e)
                    },
                )
            }
        }
    }

    private fun fail(title: String, e: Throwable) {
        closeJob()
        screen = Screen.Failed(title, problemOf(e))
    }

    private fun close(): Screen { generation++; cancelRequested = true; pauseRequested = false; closeJob(); return Screen.Closed }

    private fun closeJob() { job?.let(::closeQuietly); job = null }

    private fun closeQuietly(c: Closeable) = runCatching { c.close() }

    /** Débit moyen depuis le début de cette copie ; mises à jour de l'écran limitées à [UPDATE_EVERY_MS]. */
    private class Meter(private var t0: Long, private val b0: Long) {
        private var last = Long.MIN_VALUE
        fun due(now: Long, done: Long, total: Long): Boolean {
            if (done < total && last != Long.MIN_VALUE && now - last < UPDATE_EVERY_MS) return false
            last = now; return true
        }
        /** L'attente du réseau ne compte pas dans le débit moyen. */
        fun skip(ms: Long) { t0 += ms }
        fun speed(now: Long, done: Long): Long? {
            val dt = now - t0
            if (dt < MEASURE_AFTER_MS || done <= b0) return null
            return (done - b0) * 1000 / dt
        }
    }

    companion object {
        /** Le débit et le temps restant ne s'affichent qu'après 3 s de copie. */
        const val MEASURE_AFTER_MS = 3_000L
        const val UPDATE_EVERY_MS = 250L
        private const val ANSWER_POLL_MS = 200L

        fun percentOf(done: Long, total: Long): Int = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 100)

        /** Erreur → message visible (S5). */
        fun problemOf(e: Throwable): Problem = when (e) {
            is MissingTitleKeyException -> Problem(Kind.CSS_KEY)
            is TooManyUnreadableException -> Problem(Kind.UNREADABLE)
            is DiscGoneException -> Problem(Kind.DISC_GONE)
            is DriveReadException -> if (e.gone) Problem(Kind.DISC_GONE) else Problem(Kind.OTHER, "drive ${e.status}")
            is NotDvdVideoException -> Problem(Kind.NOT_DVD)
            is S3Exception -> when {
                e.s3Code in S3Client.NO_SPACE_CODES || e.httpCode == 507 -> Problem(Kind.NO_SPACE)
                e.kind == S3Exception.Kind.CREDENTIALS -> Problem(Kind.WRITE_DENIED, e.httpCode?.toString())
                e.kind == S3Exception.Kind.NETWORK -> Problem(Kind.NETWORK)
                else -> Problem(Kind.OTHER, listOfNotNull(e.httpCode?.toString(), e.s3Code).joinToString(" ").ifEmpty { null })
            }
            is DriveException -> when (e.kind) {
                DriveException.Kind.AUTH -> Problem(Kind.GOOGLE_AUTH, e.reason ?: e.httpCode?.toString())
                DriveException.Kind.QUOTA -> Problem(Kind.DRIVE_QUOTA, e.reason)
                DriveException.Kind.NO_SPACE -> Problem(Kind.NO_SPACE, e.reason)
                DriveException.Kind.NOT_FOUND -> Problem(Kind.FOLDER_NOT_FOUND, e.reason)
                DriveException.Kind.NETWORK -> Problem(Kind.NETWORK)
                DriveException.Kind.OTHER -> Problem(Kind.OTHER, listOfNotNull(e.httpCode?.toString(), e.reason).joinToString(" ").ifEmpty { null })
            }
            is UnknownHostException, is SocketTimeoutException, is SocketException -> Problem(Kind.NETWORK)
            is IOException -> if (e.cause is UnknownHostException || e.cause is SocketException || e.cause is SocketTimeoutException)
                Problem(Kind.NETWORK) else Problem(Kind.OTHER, CloudLibrary.describe(e))
            else -> Problem(Kind.OTHER, CloudLibrary.describe(e))
        }
    }
}
