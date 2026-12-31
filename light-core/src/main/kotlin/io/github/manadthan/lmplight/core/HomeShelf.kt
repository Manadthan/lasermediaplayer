package io.github.manadthan.lmplight.core

/** FEAT-109 S1 — vues de l'accueil. */
enum class HomeView(val label: String) { ROWS("Rangées"), GRID("Grille"), LIST("Liste") }

/** FEAT-109 S6 — tris de la grille et de la liste. */
enum class HomeSort(val label: String) {
    NAME("Nom"), PLAYED("Dernier lu"), ADDED("Ajout récent");
    fun next(): HomeSort = entries[(ordinal + 1) % entries.size]
}

enum class HomeKind(val label: String) { ALL("Tout"), DVD("DVD"), CD("CD") }

enum class HomeStatus(val label: String) { IN_PROGRESS("En cours"), UNWATCHED("Non vus"), PINNED("Téléchargés") }

/** FEAT-109 S5 — un type et au plus un état. */
data class HomeFilter(val kind: HomeKind = HomeKind.ALL, val status: HomeStatus? = null) {
    val active: Boolean get() = kind != HomeKind.ALL || status != null
    /** Retoucher un état l'enlève. */
    fun toggle(s: HomeStatus) = copy(status = s.takeIf { it != status })
    /** S12 — hors-ligne : ni CD, ni choix du type, ni « Téléchargés » (tous le sont). */
    fun offline() = HomeFilter(status = status.takeIf { it != HomeStatus.PINNED })
}

/** FEAT-109 — ce que l'appareil sait de chaque disque (aucun réseau). Une date à 0 : inconnue. */
class HomeFacts(
    val state: (SeriesDisc) -> DiscState,
    /** Au moins un épisode vu ou commencé. */
    val touched: (SeriesDisc) -> Boolean,
    val pinned: (SeriesDisc) -> Boolean,
    val playedAt: (SeriesDisc) -> Long,
    val addedAt: (SeriesDisc) -> Long,
    /** S8 — `discId` écrit sur Drive par le copieur ; il ne sert qu'à la recherche, et celui du disque ouvert l'emporte. */
    val driveDiscId: (SeriesDisc) -> String?,
    val cdStarted: (CdDisc) -> Boolean,
    val cdPlayedAt: (CdDisc) -> Long,
)

/** FEAT-109 — une case de l'accueil : un disque seul ou un coffret. */
sealed class HomeCase {
    /** S2 — ligne principale et ligne secondaire sous la jaquette. */
    abstract val title: String
    abstract val subtitle: String
    abstract val discCount: Int
    abstract val inProgress: Boolean
    abstract val unwatched: Boolean
    abstract val pinned: Boolean
    abstract val playedAt: Long
    abstract val addedAt: Long
    internal abstract val words: SearchWords

    data class Dvd(
        val series: Series, val entry: ShelfEntry, val state: BoxState,
        override val title: String, override val subtitle: String,
        override val inProgress: Boolean, override val unwatched: Boolean, override val pinned: Boolean,
        override val playedAt: Long, override val addedAt: Long,
    ) : HomeCase() {
        val discs: List<SeriesDisc> = when (entry) { is ShelfEntry.One -> listOf(entry.disc); is ShelfEntry.Box -> entry.box.discs }
        val name: String get() = when (entry) { is ShelfEntry.One -> entry.disc.label; is ShelfEntry.Box -> entry.box.name }
        override val discCount get() = discs.size
        override val words by lazy { SearchWords(listOf(series.name, name) + discs.map { it.item.title } + if (discs.size == 1) discs[0].label else "") }
    }

    data class Cd(
        val entry: CdEntry, override val title: String, override val subtitle: String,
        override val inProgress: Boolean, override val playedAt: Long, override val addedAt: Long,
    ) : HomeCase() {
        val discs: List<CdDisc> = when (entry) { is CdEntry.One -> listOf(entry.cd); is CdEntry.Box -> entry.discs.map { it.cd } }
        override val discCount get() = discs.size
        override val unwatched get() = false
        override val pinned get() = false
        override val words by lazy { SearchWords(listOf(title) + discs.flatMap { listOfNotNull(it.title, it.artist, it.discTitle) }) }
    }

    fun matches(f: HomeFilter): Boolean = when (f.kind) { HomeKind.ALL -> true; HomeKind.DVD -> this is Dvd; HomeKind.CD -> this is Cd } &&
        when (f.status) { null -> true; HomeStatus.IN_PROGRESS -> inProgress; HomeStatus.UNWATCHED -> unwatched; HomeStatus.PINNED -> pinned }
}

/** FEAT-109 S7 — épisode ou film trouvé : [title] « Épisode 1 — The Pilot », [place] « Friends, Saison 1 · Disque 1 ». */
data class HomeEpisode(val title: String, val place: String, val disc: SeriesDisc)

/** Ce qu'affichent la grille, la liste et la recherche, dans l'ordre. */
data class HomeResult(val dvds: List<HomeCase.Dvd>, val cds: List<HomeCase.Cd>, val episodes: List<HomeEpisode>) {
    val isEmpty: Boolean get() = dvds.isEmpty() && cds.isEmpty() && episodes.isEmpty()
}

/** Texte cherchable : casse, accents et ponctuation ignorés ; un nombre cherché est un nombre entier (« 3 » ne trouve pas « 13 »). */
internal class SearchWords(parts: List<String>) {
    private val text = SeriesShelf.keyOf(parts.joinToString(" "))
    private val numbers = DIGITS.findAll(text).map { it.value.trimStart('0') }.toSet()

    fun has(token: String): Boolean {
        if (!token.all { it in '0'..'9' }) return token in text
        val n = token.trimStart('0')
        return n in numbers || (n.length >= REFERENCE && numbers.any { it.startsWith(n) })
    }

    companion object {
        private val DIGITS = Regex("[0-9]+")
        /** Un nombre aussi long est le début d'une référence (« 1037 » pour DSSD10371). */
        private const val REFERENCE = 4
        fun tokens(query: String): List<String> = SeriesShelf.keyOf(query).split(' ').filter { it.isNotEmpty() }
    }
}

/**
 * FEAT-109 — toute la bibliothèque en cases, pour la grille, la liste et la recherche ; tout se fait en mémoire.
 * [cases] : dans l'ordre « Nom », DVD puis CD.
 */
class HomeShelf(series: List<Series>, cds: List<CdEntry>, private val facts: HomeFacts) {
    private class Found(val episode: HomeEpisode, val own: SearchWords, val all: SearchWords)

    val cases: List<HomeCase> =
        series.sortedWith(compareBy<Series> { it.isOther }.then { a, b -> SeriesShelf.natural(a.key, b.key) }).flatMap { s -> s.entries.map { dvd(s, it) } } +
            cds.map(::cd).sortedWith { a, b -> SeriesShelf.natural(a.title, b.title) }

    private val episodes: Map<HomeCase.Dvd, List<Found>> by lazy { cases.filterIsInstance<HomeCase.Dvd>().associateWith(::episodesOf) }

    fun show(filter: HomeFilter, sort: HomeSort, query: String = ""): HomeResult {
        val tokens = SearchWords.tokens(query)
        val kept = sorted(cases.filter { it.matches(filter) }, sort)
        val found = kept.filter { c -> tokens.all(c.words::has) }
        return HomeResult(found.filterIsInstance<HomeCase.Dvd>(), found.filterIsInstance<HomeCase.Cd>(),
            if (tokens.isEmpty()) emptyList() else kept.filterIsInstance<HomeCase.Dvd>().flatMap { episodes.getValue(it) }
                // le nom de la série seul ne fait pas sortir tous ses épisodes
                .filter { e -> tokens.all(e.all::has) && tokens.any(e.own::has) }.map { it.episode })
    }

    /** S5 — nombre de cases que montrerait [filter]. */
    fun count(filter: HomeFilter, query: String = ""): Int {
        val tokens = SearchWords.tokens(query)
        return cases.count { c -> c.matches(filter) && tokens.all(c.words::has) }
    }

    /** Tri stable : à date égale ou inconnue (à la fin), l'ordre « Nom ». */
    private fun sorted(cases: List<HomeCase>, sort: HomeSort): List<HomeCase> = when (sort) {
        HomeSort.NAME -> cases
        HomeSort.PLAYED -> cases.sortedByDescending { it.playedAt }
        HomeSort.ADDED -> cases.sortedByDescending { it.addedAt }
    }

    private fun dvd(s: Series, e: ShelfEntry): HomeCase.Dvd {
        val discs = when (e) { is ShelfEntry.One -> listOf(e.disc); is ShelfEntry.Box -> e.box.discs }
        val name = when (e) { is ShelfEntry.One -> e.disc.label; is ShelfEntry.Box -> e.box.name }
        val states = discs.map(facts.state)
        val pinned = discs.map(facts.pinned)
        val touched = discs.any(facts.touched)
        val same = SeriesShelf.keyOf(name) == SeriesShelf.keyOf(s.name)
        val vague = !s.isOther && VAGUE.containsMatchIn(SeriesShelf.keyOf(name))
        return HomeCase.Dvd(s, e, BoxState.of(states, pinned),
            title = if (vague) s.name else name,
            subtitle = if (vague) name else if (s.isOther || same) "DVD" else s.name,
            inProgress = touched && !states.all { it.seen }, unwatched = !touched, pinned = pinned.any { it },
            playedAt = discs.maxOf(facts.playedAt), addedAt = discs.maxOf(facts.addedAt))
    }

    private fun cd(e: CdEntry): HomeCase.Cd {
        val discs = when (e) { is CdEntry.One -> listOf(e.cd); is CdEntry.Box -> e.discs.map { it.cd } }
        val (title, artist) = when (e) {
            is CdEntry.One -> e.cd.title to if (e.cd.playable) e.cd.artist else "Indisponible"
            is CdEntry.Box -> e.title to e.artist
        }
        return HomeCase.Cd(e, title, artist ?: "CD audio", discs.any(facts.cdStarted), discs.maxOf(facts.cdPlayedAt), discs.maxOf { it.addedMs })
    }

    private fun episodesOf(c: HomeCase.Dvd): List<Found> = c.discs.flatMap { d ->
        val place = if (c.discCount > 1) "Disque ${d.box!!.number}" else null
        val where = listOf(if (c.subtitle == "DVD") c.title else "${c.series.name}, ${c.name}").plus(listOfNotNull(place)).joinToString(" · ")
        titlesOf(d).map { t -> Found(HomeEpisode(t, where, d), SearchWords(listOf(t)), SearchWords(listOf(t, where, d.item.title))) }
    }

    /** « Épisode 105 », « Épisode 1 — The Pilot », « Fusions » : sans les bonus, ni les titres qui en répètent d'autres. */
    private fun titlesOf(d: SeriesDisc): List<String> {
        val item = d.item
        if (item.gt != null && !item.episodes.isEmpty()) return item.episodes.map { n -> listOfNotNull("Épisode $n", GtBox.titleOf(n)).joinToString(" — ") }
        if (item.recognized) return item.episodes.map { "Épisode $it" }
        val named = DiscTitles.of(item.known?.discId ?: facts.driveDiscId(d))?.let { t ->
            (t.titles.values.filter { it.detail != null && !REPEATED.containsMatchIn(it.label) } + t.chapters.values.flatMap { it.values }).map { it.full }.distinct()
        }.orEmpty()
        return d.films + named
    }

    private companion object {
        /** Nom de case qui ne dit rien sans celui de sa série. */
        val VAGUE = Regex("""^((vol|volume|tome|partie|part|saison|season|coffret|box|disque|disc|dvd|film) \d|the movies$|\d+$)""")
        val REPEATED = Regex("""^Épisodes |\(copie\)$""")
    }
}
