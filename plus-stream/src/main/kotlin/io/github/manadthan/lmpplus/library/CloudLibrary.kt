package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.stream.Cancellation
import io.github.manadthan.lmpplus.stream.CancelledException
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudOpener
import io.github.manadthan.lmpplus.stream.DriveConfig
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.NotDvdVideoException
import io.github.manadthan.lmpplus.stream.S3Config
import io.github.manadthan.lmpplus.stream.S3Exception
import java.io.Closeable
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale

/**
 * FEAT-006a2 — la logique des écrans de la bibliothèque cloud, hors Compose (testée sur JVM, A1/A2) : quel écran,
 * quel focus, quel message. L'appli ([Backend] : S3, Keystore, lecteur) et l'interface ne font qu'afficher [screen]
 * et appeler les actions.
 *
 * Fils : les opérations réseau partent par [background] ; leurs résultats reviennent par [post] (fil principal dans
 * l'appli, synchrone dans les tests). Un résultat arrivé après un Retour est ignoré (et une lecture ouverte, fermée).
 */
class CloudLibrary(
    private val backend: Backend,
    private val background: (() -> Unit) -> Unit,
    private val post: (() -> Unit) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Ce que la logique demande à l'appli. Les méthodes réseau sont appelées hors du fil principal. */
    interface Backend {
        fun loadSource(): S3Config?
        fun saveSource(config: S3Config)
        /** Oublier la source S3 enregistrée. */
        fun clearSource() {}
        /** Lève [S3Exception] (S6). */
        fun test(config: S3Config)
        fun list(config: S3Config): List<CloudIso>
        /** Ouvre [iso] ; lève [S3Exception], [NotDvdVideoException], [IOException], [CancelledException]. */
        fun open(config: S3Config, iso: CloudIso, cancel: Cancellation, progress: (CloudOpener.Step) -> Unit): Opened

        /** FEAT-006b — la source Google Drive ; null : pas de Drive (ancienne appli, tests S3). */
        val drive: DriveBackend? get() = null

        /** FEAT-006b Q3 — le `discId` de [iso] s'il a déjà été indexé sur l'appareil (dédoublonnage) ; null sinon. */
        fun discIdOf(kind: SourceKind, iso: CloudIso): String? = null
    }

    /**
     * FEAT-006b — Google Drive. Le jeton vient du compte Google de l'appareil (connexion faite par l'interface avant
     * [submitDrive] / [googleConnected]) ; une méthode réseau lève [DriveException] (AUTH : se reconnecter).
     */
    interface DriveBackend {
        fun loadDrive(): DriveConfig?
        /** null : oublier la source Drive. */
        fun saveDrive(config: DriveConfig?)
        fun test(config: DriveConfig)
        fun list(config: DriveConfig): List<CloudIso>
        fun open(config: DriveConfig, iso: CloudIso, cancel: Cancellation, progress: (CloudOpener.Step) -> Unit): Opened
    }

    /** FEAT-006b — d'où vient un ISO. */
    enum class SourceKind { S3, DRIVE }

    /** Un exemplaire d'un ISO sur une source. */
    data class Copy(val kind: SourceKind, val iso: CloudIso)

    /** Une lecture ouverte, prête pour le lecteur ([io.github.manadthan.lmpplus.stream.CloudPlayback]). */
    interface Opened : Closeable {
        /** ISO encore chiffré : 1re ouverture longue (Q8). */
        val encrypted: Boolean
    }

    /**
     * Un ISO de la grille : [title] = nom du fichier sans dossier ni extension (S3). FEAT-006b Q3 : un même DVD présent
     * sur S3 et sur Drive = une seule jaquette, avec ses [copies] (la source est choisie au lancement) ; [iso] = le 1er.
     */
    data class Item(val iso: CloudIso, val title: String, val copies: List<Copy> = listOf(Copy(SourceKind.S3, iso))) {
        val kind: SourceKind get() = copies.first().kind
    }

    data class Problem(val kind: Kind, val code: String? = null, val field: Field? = null) {
        enum class Kind {
            /** Champ obligatoire vide / point d'accès ou bucket mal formé (écran Source, avant tout test). */
            MISSING_FIELD, INVALID_FIELD,
            CREDENTIALS, BUCKET_NOT_FOUND, NETWORK, OTHER,
            /** FEAT-007b : la clé d'écriture est refusée (la clé de lecture, elle, passe). */
            WRITE_CREDENTIALS,
            /** Bucket sans `.iso` (S6). */
            EMPTY,
            /** L'ISO choisi n'est pas un DVD-Video : message, retour à la liste (S6). */
            NOT_DVD,
            /** S7 : réseau perdu pendant la lecture, revenu à la liste. */
            NETWORK_LOST,
            /** Plafond du compte atteint (B2 « Caps & Alerts ») : le stockage refuse les lectures ; [code] = lequel. */
            CAP_EXCEEDED,
            /** FEAT-006b S4 — accès Google expiré ou retiré : « Se reconnecter » a le focus. */
            GOOGLE_AUTH,
            /** FEAT-006b S5 — quota de Google Drive (débit, téléchargement). */
            DRIVE_QUOTA,
            /** FEAT-006b — dossier Drive introuvable (écran Source). */
            FOLDER_NOT_FOUND,
        }
    }

    /** Ce qui a le focus à l'arrivée sur un écran (manette). */
    enum class Focus { FIELD, SUBMIT, FIRST_COVER, COVER, EDIT_SOURCE, CANCEL, CONTINUE, RECONNECT, SOURCE_S3, SOURCE_DRIVE }

    sealed interface Screen {
        /** Écran fermé : retour à l'accueil. */
        data object Closed : Screen
        data object Loading : Screen
        /** S2 — [focusField] : le champ qui a le focus (null : « Tester et enregistrer »). */
        data class Setup(
            val form: SourceForm,
            val focusField: Field?,
            val problem: Problem? = null,
            val testing: Boolean = false,
            /** Une source est déjà enregistrée : Retour revient à la grille. */
            val fromLibrary: Boolean = false,
        ) : Screen {
            val focus get() = if (focusField != null) Focus.FIELD else Focus.SUBMIT
        }
        /** S3 — [focusIndex] : la jaquette qui a le focus ; [notice] : message à afficher par-dessus (NOT_DVD, NETWORK_LOST). */
        data class Grid(val items: List<Item>, val focusIndex: Int = 0, val notice: Problem? = null) : Screen {
            val focus get() = if (focusIndex == 0) Focus.FIRST_COVER else Focus.COVER
        }
        /** S6 — la liste n'a pas pu être lue (ou est vide) : message, « Modifier la source » a le focus (S4 : « Se reconnecter »). */
        data class Failure(val problem: Problem) : Screen {
            val focus get() = if (problem.kind == Problem.Kind.GOOGLE_AUTH) Focus.RECONNECT else Focus.EDIT_SOURCE
        }
        /**
         * FEAT-006b S1 — écran Source, onglet Google Drive : [folder] = dossier saisi (vide : tout « Mon Drive ») ;
         * [testing] : connexion / test en cours.
         */
        data class DriveSetup(
            val folder: String,
            val problem: Problem? = null,
            val testing: Boolean = false,
            val fromLibrary: Boolean = false,
            /** Une source Drive est déjà enregistrée : « Retirer Google Drive » possible. */
            val saved: Boolean = false,
        ) : Screen {
            val focus get() = if (problem?.kind == Problem.Kind.GOOGLE_AUTH) Focus.RECONNECT else Focus.SUBMIT
        }
        /** FEAT-006b Q3 — ISO présent sur S3 et sur Drive : choisir la source ; [focus] = la dernière choisie (S3 d'abord). */
        data class ChooseSource(val item: Item, val focusKind: SourceKind) : Screen {
            val focus get() = if (focusKind == SourceKind.DRIVE) Focus.SOURCE_DRIVE else Focus.SOURCE_S3
        }
        /** S4 — ouverture en cours : l'attente ne s'affiche qu'après [WAIT_DELAY_MS] ([waitShown]). */
        data class Opening(val item: Item, val step: CloudOpener.Step?, val sinceMs: Long) : Screen {
            fun waitShown(nowMs: Long) = nowMs - sinceMs >= WAIT_DELAY_MS
            val focus get() = Focus.CANCEL
        }
        /** Q8 — ISO chiffré : prévenir de la 1re ouverture longue, puis lire (« Continuer » a le focus). */
        data class EncryptedNotice(val item: Item, val opened: Opened) : Screen {
            val focus get() = Focus.CONTINUE
        }
        /** Prêt : l'appli passe [opened] au lecteur puis appelle [handedOff]. */
        data class Ready(val item: Item, val opened: Opened) : Screen
    }

    var screen: Screen = Screen.Closed
        private set(value) { field = value; listener(value) }
    var listener: (Screen) -> Unit = {}

    private var source: S3Config? = null
    private var drive: DriveConfig? = null
    private var grid: Screen.Grid? = null
    /** Q3 : la source choisie la dernière fois pour un ISO présent sur les deux (focus du choix suivant). */
    private var lastKind = SourceKind.S3

    /** La source en service (jaquettes posées à côté des ISO). */
    val currentSource: S3Config? get() = source
    /** FEAT-006b — la source Drive en service. */
    val currentDrive: DriveConfig? get() = drive
    private val hasSource get() = source != null || drive != null
    /** La dernière grille, affichée sous un message (ISO chiffré, reprise). */
    val lastGrid: Screen.Grid? get() = grid
    private var generation = 0
    private var cancel: Cancellation? = null
    /** FEAT-007b : l'ISO à mettre au focus à la prochaine liste (disque copié). */
    private var focusKey: String? = null

    /** FEAT-007b S1 — un disque vient d'être copié sous [key] : la grille sera relue, focus sur lui. */
    fun copied(key: String) {
        focusKey = key
        grid = null
    }

    /** Entrée « Bibliothèque cloud » (S1) : la source enregistrée, sinon l'écran « Source » (S2). */
    fun start() {
        generation++
        source = backend.loadSource()
        drive = backend.drive?.loadDrive()
        if (!hasSource) screen = setup(SourceForm(), fromLibrary = false)
        else if (grid != null) screen = grid!!.copy(notice = null)
        else load()
    }

    fun edit(field: Field, value: String) {
        val s = screen as? Screen.Setup ?: return
        if (s.testing) return
        screen = s.copy(form = s.form.with(field, value), focusField = field, problem = null)
    }

    /** « Tester et enregistrer » (S2) : rien n'est enregistré si le test échoue ; champs conservés. */
    fun submit() {
        val s = screen as? Screen.Setup ?: return
        if (s.testing) return
        s.form.firstEmpty()?.let { screen = s.copy(focusField = it, problem = Problem(Problem.Kind.MISSING_FIELD, field = it)); return }
        s.form.invalid()?.let { screen = s.copy(focusField = it, problem = Problem(Problem.Kind.INVALID_FIELD, field = it)); return }
        val config = s.form.toConfig()
        screen = s.copy(testing = true, problem = null)
        val gen = ++generation
        background {
            val r = runCatching {
                backend.test(config)
                config.forWriting()?.let { w ->
                    try { backend.test(w) } catch (e: S3Exception) {
                        throw if (e.kind == S3Exception.Kind.CREDENTIALS) WriteKeyRefused(e) else e
                    }
                }
                backend.saveSource(config); listAll(config, drive)
            }
            post {
                if (gen != generation) return@post
                r.fold(
                    onSuccess = { source = config; showList(it) },
                    onFailure = { e ->
                        val p = problemOf(e)
                        screen = s.copy(testing = false, problem = p, focusField = fieldOf(p))
                    },
                )
            }
        }
    }

    /** « Modifier la source » (S3, S6) : l'écran Source rempli avec la source enregistrée. */
    fun editSource() {
        generation++
        if (source == null && drive != null) { screen = driveSetup(); return }
        val form = source?.let(SourceForm::of) ?: SourceForm()
        screen = setup(form, fromLibrary = hasSource)
    }

    /** « Réessayer » sur l'écran d'erreur. */
    fun retry() { if (hasSource) load() else editSource() }

    // --- FEAT-006b : Google Drive -------------------------------------------------------------------------------

    /** Onglet de l'écran Source : S3 (formulaire) ou Google Drive (connexion + dossier). */
    fun chooseKind(kind: SourceKind) {
        val from = when (val s = screen) { is Screen.Setup -> s.fromLibrary; is Screen.DriveSetup -> s.fromLibrary; else -> return }
        if (backend.drive == null && kind == SourceKind.DRIVE) return
        generation++
        screen = if (kind == SourceKind.DRIVE) driveSetup().copy(fromLibrary = from)
                 else setup(source?.let(SourceForm::of) ?: SourceForm(), fromLibrary = from)
    }

    fun editFolder(value: String) {
        val s = screen as? Screen.DriveSetup ?: return
        if (!s.testing) screen = s.copy(folder = value, problem = null)
    }

    /**
     * « Se connecter et enregistrer » (S1), appelé par l'interface une fois le compte Google connecté : teste le
     * dossier, l'enregistre et affiche la grille réunie ; rien n'est enregistré si le test échoue.
     */
    fun submitDrive() {
        val s = screen as? Screen.DriveSetup ?: return
        val db = backend.drive ?: return
        if (s.testing) return
        val config = DriveConfig(s.folder.trim())
        screen = s.copy(testing = true, problem = null)
        val gen = ++generation
        background {
            val r = runCatching { db.test(config); db.saveDrive(config); listAll(source, config) }
            post {
                if (gen != generation) return@post
                r.fold(onSuccess = { drive = config; showList(it) },
                       onFailure = { screen = s.copy(testing = false, problem = problemOf(it)) })
            }
        }
    }

    /** « Retirer Google Drive » : la source S3 reste. */
    fun removeDrive() {
        val s = screen as? Screen.DriveSetup ?: return
        if (s.testing) return
        generation++
        backend.drive?.saveDrive(null)
        drive = null
        grid = null
        if (source != null) load() else screen = setup(SourceForm(), fromLibrary = false)
    }

    /** « Retirer S3 » : la source Google Drive reste si elle est configurée. */
    fun removeSource() {
        val s = screen as? Screen.Setup ?: return
        if (s.testing) return
        generation++
        backend.clearSource()
        source = null
        grid = null
        if (drive != null) load() else screen = setup(SourceForm(), fromLibrary = false)
    }

    /** La connexion Google demandée par l'interface a échoué ou a été annulée ([code] : raison, sans secret). */
    fun googleSignInFailed(code: String?) {
        val p = Problem(Problem.Kind.GOOGLE_AUTH, code)
        when (val s = screen) {
            is Screen.DriveSetup -> screen = s.copy(testing = false, problem = p)
            is Screen.Failure -> if (s.problem.kind == Problem.Kind.GOOGLE_AUTH) screen = Screen.Failure(p)
            is Screen.Grid -> if (s.notice?.kind == Problem.Kind.GOOGLE_AUTH) { grid = s.copy(notice = p); screen = grid!! }
            else -> {}
        }
    }

    /** « Se reconnecter » (S4) a réussi : écran Source Drive → test ; ailleurs, la liste est relue. */
    fun googleConnected() {
        when (screen) {
            is Screen.DriveSetup -> submitDrive()
            else -> if (hasSource) { grid = grid?.copy(notice = null); load() }
        }
    }

    /** Q3 — la source choisie pour un ISO présent sur les deux. */
    fun chooseSource(kind: SourceKind) {
        val c = screen as? Screen.ChooseSource ?: return
        val copy = c.item.copies.firstOrNull { it.kind == kind } ?: return
        lastKind = kind
        openCopy(c.item, copy)
    }

    /** La jaquette [index] a reçu le focus : il y revient au retour du lecteur. */
    fun focused(index: Int) {
        val g = screen as? Screen.Grid ?: return
        if (index in g.items.indices && index != g.focusIndex) { grid = g.copy(focusIndex = index); screen = grid!! }
    }

    fun dismissNotice() {
        val g = screen as? Screen.Grid ?: return
        if (g.notice != null) { grid = g.copy(notice = null); screen = grid!! }
    }

    /** A / toucher sur une jaquette (S4) ; FEAT-006b Q3 : présent sur les deux sources → choix de la source. */
    fun open(index: Int) {
        val g = screen as? Screen.Grid ?: return
        val item = g.items.getOrNull(index) ?: return
        grid = g.copy(focusIndex = index, notice = null)
        if (item.copies.size > 1) {
            screen = Screen.ChooseSource(item, if (item.copies.any { it.kind == lastKind }) lastKind else item.kind)
            return
        }
        openCopy(item, item.copies.first())
    }

    private fun openCopy(item: Item, copy: Copy) {
        val s3 = source
        val dc = drive
        val db = backend.drive
        val gen = ++generation
        val c = Cancellation().also { cancel = it }
        screen = Screen.Opening(item, null, clock())
        background {
            val r = runCatching {
                val progress: (CloudOpener.Step) -> Unit = { step ->
                    post { (screen as? Screen.Opening)?.takeIf { gen == generation }?.let { screen = it.copy(step = step) } }
                }
                when (copy.kind) {
                    SourceKind.S3 -> backend.open(s3 ?: throw IOException("source S3 absente"), copy.iso, c, progress)
                    SourceKind.DRIVE -> db!!.open(dc ?: throw IOException("source Drive absente"), copy.iso, c, progress)
                }
            }
            post {
                val opened = r.getOrNull()
                if (gen != generation || c.cancelled) { opened?.let { runCatching { it.close() } }; return@post }
                cancel = null
                if (opened != null) {
                    screen = if (opened.encrypted) Screen.EncryptedNotice(item, opened) else Screen.Ready(item, opened)
                    return@post
                }
                val p = problemOf(r.exceptionOrNull()!!)
                screen = when (p.kind) {
                    Problem.Kind.NOT_DVD -> grid!!.copy(notice = p).also { grid = it }
                    else -> Screen.Failure(p)
                }
            }
        }
    }

    /** « Continuer » après le message de 1re ouverture longue (Q8). */
    fun confirmEncrypted() {
        val n = screen as? Screen.EncryptedNotice ?: return
        screen = Screen.Ready(n.item, n.opened)
    }

    /** L'appli a passé la lecture au lecteur : au retour, la grille (focus sur l'ISO lu). */
    fun handedOff() {
        if (screen !is Screen.Ready) return
        screen = grid ?: Screen.Closed
    }

    /** Fin de la lecture ; [networkLost] : le réseau n'est pas revenu dans les 30 s (S7) → message réseau sur la grille. */
    fun playbackEnded(networkLost: Boolean) {
        val g = grid ?: return
        if (networkLost) grid = g.copy(notice = Problem(Problem.Kind.NETWORK_LOST))
        if (screen is Screen.Grid || screen == Screen.Closed) screen = grid!!
    }

    /** Retour (manette ou système). */
    fun back() {
        when (val s = screen) {
            is Screen.Setup -> {
                generation++
                val g = grid
                when {
                    !s.fromLibrary || !hasSource -> screen = close()
                    g != null -> screen = g
                    else -> load()
                }
            }
            is Screen.Opening -> {                       // S4 : annule, aucune requête ensuite
                generation++
                cancel?.cancel(); cancel = null
                screen = grid ?: close()
            }
            is Screen.EncryptedNotice -> {
                runCatching { s.opened.close() }
                screen = grid ?: close()
            }
            is Screen.DriveSetup -> {
                generation++
                when {
                    !s.fromLibrary || !hasSource -> screen = close()
                    grid != null -> screen = grid!!
                    else -> load()
                }
            }
            is Screen.ChooseSource -> screen = grid ?: close()
            is Screen.Grid -> if (s.notice != null) dismissNotice() else screen = close()
            else -> screen = close()
        }
    }

    private fun close(): Screen { generation++; return Screen.Closed }

    private fun setup(form: SourceForm, fromLibrary: Boolean) =
        Screen.Setup(form, focusField = form.firstEmpty(), fromLibrary = fromLibrary)

    private fun driveSetup() = Screen.DriveSetup(drive?.folder.orEmpty(), fromLibrary = hasSource, saved = drive != null)

    /** Les sources lues ensemble (FEAT-006b) : ce qui a été listé, et l'erreur d'une source qui a échoué. */
    private class Listed(val items: List<Item>, val failure: Throwable?)

    /** Liste S3 et Drive (hors fil principal) ; une source en erreur n'empêche pas l'autre (S4). */
    private fun listAll(s3: S3Config?, dc: DriveConfig?): Listed {
        var failure: Throwable? = null
        val a = s3?.let { c -> runCatching { backend.list(c) }.onFailure { failure = it }.getOrNull() }.orEmpty()
        val db = backend.drive
        val b = if (dc != null && db != null) runCatching { db.list(dc) }.onFailure { failure = failure ?: it }.getOrNull().orEmpty() else emptyList()
        // la clé S3 d'abord : si les deux ont échoué, l'erreur S3 est montrée (sauf Google à reconnecter)
        if (a.isEmpty() && b.isEmpty() && failure != null) throw failure!!
        val ids = HashMap<CloudIso, String?>()
        fun id(kind: SourceKind, iso: CloudIso) = ids.getOrPut(iso) { runCatching { backend.discIdOf(kind, iso) }.getOrNull() }
        return Listed(merge(itemsOf(a), itemsOf(b, SourceKind.DRIVE), ::id), failure)
    }

    private fun load() {
        screen = Screen.Loading
        val s3 = source
        val dc = drive
        val gen = ++generation
        background {
            val r = runCatching { listAll(s3, dc) }
            post {
                if (gen != generation) return@post
                r.fold(onSuccess = ::showList, onFailure = { screen = Screen.Failure(problemOf(it)) })
            }
        }
    }

    private fun showList(listed: Listed) {
        val items = listed.items
        if (items.isEmpty()) {
            grid = null
            screen = Screen.Failure(listed.failure?.let(::problemOf) ?: Problem(Problem.Kind.EMPTY))
            return
        }
        val keep = focusKey ?: grid?.let { g -> g.items.getOrNull(g.focusIndex)?.iso?.key }
        focusKey = null
        val focus = items.indexOfFirst { it -> it.copies.any { c -> c.iso.key == keep } }.coerceAtLeast(0)
        // S4 : une source en erreur (Google à reconnecter, quota) n'empêche pas d'afficher l'autre
        grid = Screen.Grid(items, focus, notice = listed.failure?.let(::problemOf))
        screen = grid!!
    }

    companion object {
        /** S4 : l'attente ne s'affiche que si l'ouverture dépasse 1 s. */
        const val WAIT_DELAY_MS = 1_000L

        /** Les ISO en jaquettes : titre = nom sans dossier ni `.iso`, triés par titre (S3). */
        fun itemsOf(isos: List<CloudIso>, kind: SourceKind = SourceKind.S3): List<Item> =
            isos.map { Item(it, titleOf(it.name), listOf(Copy(kind, it))) }
                .sortedWith(compareBy<Item, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.iso.key })

        /**
         * FEAT-006b Q3 — réunit les ISO de S3 ([s3]) et de Drive ([drive]) : un même DVD = une jaquette avec ses deux
         * exemplaires. Même DVD : même `discId` s'il est connu des deux côtés ([discId]), sinon même taille et même
         * titre aux espaces, tirets et majuscules près. Trié par titre.
         */
        fun merge(s3: List<Item>, drive: List<Item>, discId: (SourceKind, CloudIso) -> String? = { _, _ -> null }): List<Item> {
            val out = s3.toMutableList()
            val used = HashSet<Int>()
            for (d in drive) {
                val dId = discId(SourceKind.DRIVE, d.iso)
                val i = out.indices.firstOrNull { i ->
                    val s = out[i]
                    i !in used && s.copies.size == 1 && s.kind == SourceKind.S3 && run {
                        val sId = dId?.let { discId(SourceKind.S3, s.iso) }
                        if (dId != null && sId != null) dId == sId else s.iso.size == d.iso.size && sameTitle(s.title, d.title)
                    }
                }
                if (i == null) out += d
                else { used += i; out[i] = out[i].copy(copies = out[i].copies + d.copies) }
            }
            return out.sortedWith(compareBy<Item, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.iso.key })
        }

        private fun sameTitle(a: String, b: String) =
            a.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() } == b.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

        fun titleOf(name: String): String =
            name.substringAfterLast('/').let { if (it.lowercase(Locale.ROOT).endsWith(".iso")) it.dropLast(4) else it }

        /** Erreur → message visible (S6). */
        fun problemOf(e: Throwable): Problem = when (e) {
            is S3Exception -> when (e.kind) {
                S3Exception.Kind.CREDENTIALS -> Problem(Problem.Kind.CREDENTIALS, e.httpCode?.toString())
                S3Exception.Kind.BUCKET_NOT_FOUND -> Problem(Problem.Kind.BUCKET_NOT_FOUND)
                S3Exception.Kind.NETWORK -> Problem(Problem.Kind.NETWORK)
                S3Exception.Kind.OTHER -> Problem(Problem.Kind.OTHER, listOfNotNull(e.httpCode?.toString(), e.s3Code).joinToString(" ").ifEmpty { null })
                S3Exception.Kind.CAP_EXCEEDED -> Problem(Problem.Kind.CAP_EXCEEDED, e.s3Code)
            }
            is DriveException -> when (e.kind) {
                DriveException.Kind.AUTH -> Problem(Problem.Kind.GOOGLE_AUTH, e.httpCode?.toString())
                DriveException.Kind.QUOTA, DriveException.Kind.NO_SPACE -> Problem(Problem.Kind.DRIVE_QUOTA, e.reason)
                DriveException.Kind.NOT_FOUND -> Problem(Problem.Kind.FOLDER_NOT_FOUND)
                DriveException.Kind.NETWORK -> Problem(Problem.Kind.NETWORK)
                DriveException.Kind.OTHER -> Problem(Problem.Kind.OTHER, listOfNotNull(e.httpCode?.toString(), e.reason).joinToString(" ").ifEmpty { null })
            }
            is NotDvdVideoException -> Problem(Problem.Kind.NOT_DVD)
            is WriteKeyRefused -> Problem(Problem.Kind.WRITE_CREDENTIALS, e.cause.httpCode?.toString())
            is UnknownHostException, is SocketTimeoutException, is SocketException -> Problem(Problem.Kind.NETWORK)
            is IOException -> if (e.cause is UnknownHostException || e.cause is SocketException || e.cause is SocketTimeoutException ||
                e.message?.contains("muette") == true) Problem(Problem.Kind.NETWORK) else Problem(Problem.Kind.OTHER, describe(e))
            else -> Problem(Problem.Kind.OTHER, describe(e))
        }

        /**
         * Une erreur, à afficher ou journaliser : sa classe et son message, sauf un message qui pourrait porter une URL
         * présignée ou une signature (`FileNotFoundException` de HttpURLConnection : l'URL entière). Avant : la classe seule,
         * sans la cause (« IOException », retour RP6).
         */
        fun describe(e: Throwable): String {
            val m = e.message?.trim()?.takeIf {
                it.isNotEmpty() && !it.contains("://") && !it.contains("amz", ignoreCase = true) &&
                    !it.contains("signature", ignoreCase = true) && !it.contains("credential", ignoreCase = true)
            }
            return if (m == null) e.javaClass.simpleName else "${e.javaClass.simpleName}: ${m.take(120)}"
        }

        /** Le champ à corriger après un test refusé (focus de l'écran Source). */
        fun fieldOf(p: Problem): Field? = when (p.kind) {
            Problem.Kind.CREDENTIALS -> Field.KEY_ID
            Problem.Kind.WRITE_CREDENTIALS -> Field.WRITE_KEY_ID
            Problem.Kind.BUCKET_NOT_FOUND -> Field.BUCKET
            Problem.Kind.NETWORK, Problem.Kind.OTHER -> Field.ENDPOINT
            else -> p.field
        }

        /**
         * S3/Q9 — la jaquette d'un ISO, dans l'ordre : l'image posée à côté de l'ISO ([beside]) ; sinon le dossier de
         * jaquettes FEAT-002 ([folder]) par le nom de l'ISO, puis par étiquette/`discId` si l'ISO a déjà été indexé
         * ([known]) ; sinon la jaquette générée. Une étape en erreur passe à la suivante.
         */
        fun <T> chooseCover(
            item: Item,
            known: Pair<String, String>?,
            beside: (CloudIso) -> T?,
            folder: (label: String?, discId: String?) -> T?,
        ): Cover<T> {
            if (item.iso.cover != null) runCatching { beside(item.iso) }.getOrNull()?.let { return Cover(CoverSource.BESIDE, it) }
            runCatching { folder(item.title, null) }.getOrNull()?.let { return Cover(CoverSource.FOLDER_NAME, it) }
            if (known != null) runCatching { folder(known.first, known.second) }.getOrNull()?.let { return Cover(CoverSource.FOLDER_DISC, it) }
            return Cover(CoverSource.GENERATED, null)
        }
    }

    /** La clé d'écriture saisie est refusée au test de la source. */
    private class WriteKeyRefused(override val cause: S3Exception) : Exception(cause)

    enum class CoverSource { BESIDE, FOLDER_NAME, FOLDER_DISC, GENERATED }
    data class Cover<T>(val source: CoverSource, val image: T?)
}
