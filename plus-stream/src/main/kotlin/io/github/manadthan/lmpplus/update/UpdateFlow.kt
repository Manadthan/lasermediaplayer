package io.github.manadthan.lmpplus.update

import java.io.File
import java.io.IOException

/**
 * FEAT-017 — machine d'états de la bannière « Version N disponible » de l'accueil (flavor `plus`).
 *
 * Un clic sur la bannière : télécharge l'APK de la release, compare son SHA-256 à celui du `.sha256` publié par la CI,
 * puis demande l'installation par-dessus l'appli ([Backend.install], résultat par [onInstallResult]). Un clic pendant
 * le téléchargement l'annule (S6) ; pendant l'installation, il la relance (APK gardé, SHA-256 revérifié). Sans dépendance Android : [background] et [post] fournis par l'hôte
 * (exécuteur d'E/S, fil principal) ; les tests passent des exécuteurs synchrones.
 */
class UpdateFlow(
    private val backend: Backend,
    private val background: (Runnable) -> Unit,
    private val post: (Runnable) -> Unit,
) {

    interface Backend {
        /** Copie de DVD (FEAT-015/007b) ou téléchargement hors-ligne (FEAT-016) en cours (S8). */
        fun busy(): Boolean
        /** Octets libres là où l'APK est téléchargé. */
        fun freeBytes(): Long
        /** Fichier de travail de l'APK de [release] (dans le cache de l'appli). */
        fun apkFile(release: PlusRelease): File
        /** Empreinte attendue lue dans le `.sha256` de la release ; null si absent ou illisible (S4). */
        @Throws(IOException::class)
        fun expectedSha256(release: PlusRelease): String?
        @Throws(IOException::class)
        fun download(release: PlusRelease, dest: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean)
        /** Ouvre l'installation de [apk] ; le résultat revient par [onInstallResult]. */
        fun install(release: PlusRelease, apk: File)
        fun log(message: String) {}
    }

    enum class Problem { NETWORK, CORRUPT, BUSY, SPACE, INSTALL, SIGNATURE, PERMISSION }

    enum class InstallResult { SUCCESS, CANCELLED, PERMISSION_NEEDED, SIGNATURE, FAILED }

    sealed interface State {
        data object Hidden : State
        /** [focus] : remettre le focus sur la bannière (retour de l'écran système, S7). */
        data class Available(val release: PlusRelease, val focus: Boolean = false) : State
        data class Downloading(val release: PlusRelease, val percent: Int) : State
        data class Verifying(val release: PlusRelease) : State
        data class Installing(val release: PlusRelease) : State
        data class Failed(val release: PlusRelease, val problem: Problem, val focus: Boolean = false) : State
    }

    var state: State = State.Hidden
        private set(value) {
            field = value
            listener(value)
        }
    var listener: (State) -> Unit = {}

    private var generation = 0
    @Volatile private var cancelGeneration = -1
    /** APK déjà téléchargé et vérifié, gardé jusqu'au prochain clic si l'installation n'a pas eu lieu (S7). */
    private var verified: Pair<Int, String>? = null

    private val release: PlusRelease?
        get() = when (val s = state) {
            State.Hidden -> null
            is State.Available -> s.release
            is State.Downloading -> s.release
            is State.Verifying -> s.release
            is State.Installing -> s.release
            is State.Failed -> s.release
        }

    private val working: Boolean
        get() = state is State.Downloading || state is State.Verifying || state is State.Installing

    /** Résultat d'une vérification (null : à jour, S2). N'interrompt jamais un téléchargement en cours. */
    fun offer(newest: PlusRelease?) {
        if (working) return
        val current = release
        if (newest == null) {
            if (current != null) forget(current)
            state = State.Hidden
            return
        }
        if (current != null && current.build == newest.build && state !is State.Hidden) return
        if (current != null) forget(current)
        backend.log("FEAT-017: version ${newest.build} disponible (${newest.tag})")
        state = State.Available(newest)
    }

    fun click() {
        when (val s = state) {
            State.Hidden -> Unit
            /* Écran système fermé sans statut (anciens Android) : un clic relance l'installation de l'APK gardé. */
            is State.Installing -> start(s.release)
            is State.Downloading, is State.Verifying -> cancel()
            is State.Available -> start(s.release)
            is State.Failed -> start(s.release)
        }
    }

    /** Le focus a été rendu à la bannière : ne plus le redemander. */
    fun focusConsumed() {
        when (val s = state) {
            is State.Available -> if (s.focus) state = s.copy(focus = false)
            is State.Failed -> if (s.focus) state = s.copy(focus = false)
            else -> Unit
        }
    }

    fun onInstallResult(result: InstallResult) {
        val r = (state as? State.Installing)?.release ?: return
        backend.log("FEAT-017: installation de ${r.build} : $result")
        state = when (result) {
            InstallResult.SUCCESS -> { forget(r); State.Hidden }
            InstallResult.CANCELLED -> State.Available(r, focus = true)
            InstallResult.PERMISSION_NEEDED -> State.Failed(r, Problem.PERMISSION, focus = true)
            InstallResult.SIGNATURE -> { forget(r); State.Failed(r, Problem.SIGNATURE, focus = true) }
            InstallResult.FAILED -> State.Failed(r, Problem.INSTALL, focus = true)
        }
    }

    private fun cancel() {
        val r = release ?: return
        cancelGeneration = generation
        generation++
        backend.log("FEAT-017: téléchargement de ${r.build} annulé")
        runCatching { backend.apkFile(r).delete() }
        state = State.Available(r)
    }

    private fun start(r: PlusRelease) {
        if (backend.busy()) {
            backend.log("FEAT-017: mise à jour refusée, copie ou téléchargement en cours")
            state = State.Failed(r, Problem.BUSY)
            return
        }
        val gen = ++generation
        val kept = verified?.takeIf { it.first == r.build }
        state = if (kept != null) State.Verifying(r) else State.Downloading(r, 0)
        background {
            val outcome = runCatching { fetchAndVerify(r, gen, kept?.second) }
            post {
                if (gen != generation) return@post
                outcome.fold(
                    onSuccess = { file ->
                        state = State.Installing(r)
                        backend.install(r, file)
                    },
                    onFailure = { e ->
                        val problem = (e as? Failure)?.problem ?: Problem.NETWORK
                        backend.log("FEAT-017: échec ${problem.name} pour ${r.build} : ${e.message}")
                        state = State.Failed(r, problem)
                    },
                )
            }
        }
    }

    private class Failure(val problem: Problem, message: String) : IOException(message)

    /** Sur le fil d'E/S : rend l'APK vérifié, ou lève une [Failure] / une [IOException] (réseau). */
    private fun fetchAndVerify(r: PlusRelease, gen: Int, keptSha: String?): File {
        val file = backend.apkFile(r)
        if (keptSha != null && file.isFile) {
            if (PlusReleases.matches(file, keptSha)) return file
            file.delete()
        }
        val expected = try {
            backend.expectedSha256(r)
        } catch (e: IOException) {
            throw Failure(Problem.NETWORK, "fichier .sha256 : ${e.message}")
        } ?: throw Failure(Problem.CORRUPT, "fichier .sha256 absent ou illisible")
        if (r.apkSize > 0 && backend.freeBytes() < 2 * r.apkSize) {
            throw Failure(Problem.SPACE, "espace libre ${backend.freeBytes()} < 2 × ${r.apkSize}")
        }
        var lastPercent = -1
        try {
            backend.download(r, file, progress = { done, total ->
                val size = if (total > 0) total else r.apkSize
                val pct = if (size > 0) (done * 100 / size).toInt().coerceIn(0, 100) else 0
                if (pct != lastPercent) {
                    lastPercent = pct
                    post { if (gen == generation) state = State.Downloading(r, pct) }
                }
            }, cancelled = { gen != generation || cancelGeneration == gen })
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        post { if (gen == generation) state = State.Verifying(r) }
        val actual = PlusReleases.sha256(file)
        if (!actual.equals(expected, ignoreCase = true)) {
            file.delete()
            throw Failure(Problem.CORRUPT, "SHA-256 $actual ≠ attendu $expected")
        }
        backend.log("FEAT-017: APK ${r.build} vérifié (SHA-256 $actual)")
        post { verified = r.build to actual }
        return file
    }

    private fun forget(r: PlusRelease) {
        if (verified?.first == r.build) verified = null
        runCatching { backend.apkFile(r).delete() }
    }
}
