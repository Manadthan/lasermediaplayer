package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudFile
import java.util.Locale

/**
 * FEAT-066 — ce que le nom dit de la place d'un disque : sous-ensemble ([group], affiché [base]), saison ou coffret ([part]),
 * numéro. [explicit] : le nom parle bien d'un « disque » n (et pas d'un volume ou d'un film n) ; [auto] faux : volumes DBZ,
 * vendus séparément, jamais regroupés d'office.
 */
data class DiscSlot(val group: String, val base: String, val part: String?, val number: Int?, val explicit: Boolean, val auto: Boolean = true,
    /** FEAT-086 — dossier de 2e niveau : il fait le coffret et lui donne son nom. */
    val folder: String? = null) {
    val key: String get() = folder?.let { "f:${SeriesShelf.keyOf(it)}" } ?: "a:$group|${part.orEmpty()}"
}

/** FEAT-066 — place d'un disque dans un coffret : [key] commune à ses disques, [name] affiché, [number] de la pastille. */
data class BoxPlace(val key: String, val name: String, val number: Int)

/** FEAT-066 — coffret affiché en une case : au moins 2 disques visibles, par numéro. */
data class BoxSet(val key: String, val name: String, val discs: List<SeriesDisc>) {
    val countLabel: String get() = "${discs.size} disques"
}

/** Une case d'une série : un coffret, ou un disque seul. */
sealed class ShelfEntry {
    data class One(val disc: SeriesDisc) : ShelfEntry()
    data class Box(val box: BoxSet) : ShelfEntry()
}

/** S1, S5 — les cases de la série ; un coffret est à la place de son premier disque. Un disque resté seul est une case normale. */
val Series.entries: List<ShelfEntry> get() = group(discs, { it.box?.key }, { it.box!!.number }).map { g ->
    if (g.size == 1) ShelfEntry.One(g[0]) else ShelfEntry.Box(BoxSet(g[0].box!!.key, g[0].box!!.name, g))
}

/** Regroupe ce qui a la même clé non nulle, à la place du premier, trié par numéro ; le reste seul. */
private fun <T> group(items: List<T>, key: (T) -> String?, number: (T) -> Int): List<List<T>> {
    val sets = items.filter { key(it) != null }.groupBy { key(it)!! }
    val done = HashSet<String>()
    return items.mapNotNull { x ->
        val k = key(x) ?: return@mapNotNull listOf(x)
        if (done.add(k)) sets.getValue(k).sortedBy(number) else null
    }
}

/**
 * FEAT-066 S7 — choix de l'utilisateur, sur l'appareil : `box_disc|<identifiant Drive>` ou `box_cd|<identifiant du CD>` =
 * `-` (jamais dans un coffret) ou `<numéro>;<clé du coffret>`. Survit au renommage des fichiers.
 */
class BoxStore(private val store: KeyValueStore, private val prefix: String = DISCS) {
    sealed class Choice {
        object Apart : Choice()
        data class In(val key: String, val number: Int) : Choice()
    }

    fun get(id: String): Choice? {
        val s = store.get(prefix + id) ?: return null
        if (s == APART) return Choice.Apart
        val n = s.substringBefore(';').toIntOrNull() ?: return null
        return s.substringAfter(';', "").ifEmpty { null }?.let { Choice.In(it, n) }
    }

    fun separate(ids: Collection<String>) = ids.forEach { store.put(prefix + it, APART) }
    fun clear(ids: Collection<String>) = ids.forEach { store.remove(prefix + it) }

    /** Range [id] au n° [number] du coffret [key]. */
    fun join(id: String, key: String, number: Int) = store.put(prefix + id, "$number;$key")

    /** Nouveau coffret de deux disques seuls. */
    fun pair(id: String, number: Int, other: String, otherNumber: Int) {
        val key = "m:$other"
        join(other, key, otherNumber)
        join(id, key, number)
    }

    companion object {
        const val DISCS = "box_disc|"
        const val CDS = "box_cd|"
        private const val APART = "-"
        /** Numéro proposé : [known] s'il est libre dans [taken], sinon le suivant. */
        fun suggest(known: Int?, taken: Collection<Int>): Int = known?.takeIf { it !in taken } ?: ((taken.maxOrNull() ?: 0) + 1)
    }
}

/** Numéro et clé automatiques d'un élément ; choix de l'utilisateur d'abord, jamais deux fois le même numéro (S8). */
private fun <T> places(items: List<T>, choice: (T) -> BoxStore.Choice?, auto: (T) -> Pair<String, Int>?, valid: (List<T>) -> Boolean): Map<Int, Pair<String, Int>> {
    data class Seat(val index: Int, val key: String, val number: Int, val manual: Boolean)
    fun List<Seat>.distinctNumbers() = groupBy { it.number }.values.filter { it.size == 1 }.map { it[0] }
    val seats = items.mapIndexedNotNull { i, x ->
        when (val c = choice(x)) {
            is BoxStore.Choice.In -> Seat(i, c.key, c.number, true)
            BoxStore.Choice.Apart -> null
            null -> auto(x)?.let { (k, n) -> Seat(i, k, n, false) }
        }
    }
    val out = HashMap<Int, Pair<String, Int>>()
    for ((key, all) in seats.groupBy { it.key }) {
        val byHand = all.filter { it.manual }.distinctNumbers()
        val alone = all.filter { !it.manual }.distinctNumbers().filter { s -> byHand.none { it.number == s.number } }
        val members = byHand + if (alone.isNotEmpty() && valid(alone.map { items[it.index] })) alone else emptyList()
        if (members.size >= 2) for (m in members) out[m.index] = key to m.number
    }
    return out
}

/** FEAT-066 — image de chaque disque d'après la liste du dossier déjà lue (aucune requête), pour comparer leur contenu. */
class CoverIds(images: List<CloudFile>) {
    private val byBase = HashMap<String, String>()
    private val byName = HashMap<String, String>()

    init {
        for (f in images) {
            val base = f.path.substringAfterLast('/').substringBeforeLast('.').lowercase(Locale.ROOT)
            val id = idOf(f.key, f.etag)
            byBase.putIfAbsent(base, id)
            norm(base).takeIf { it.isNotEmpty() }?.let { byName.putIfAbsent(it, id) }
        }
    }

    /** Même ordre que [LightLibrary.cover] : à côté de l'ISO, au nom de l'ISO, au `discId`, à l'étiquette ; null : aucune image. */
    fun of(item: LibraryItem): String? = item.iso.cover?.let { idOf(it.key, it.etag) }
        ?: byName[norm(item.title.lowercase(Locale.ROOT))]
        ?: item.known?.let { k -> k.discId?.let { byBase[it.lowercase(Locale.ROOT)] } ?: byName[norm(k.label.lowercase(Locale.ROOT))] }

    private companion object {
        val MD5 = Regex("^[0-9a-f]{32}$")
        val OTHER = Regex("[^a-z0-9]+")
        /** Contenu (MD5 de Drive) ; sans MD5, chaque fichier compte pour une image différente. */
        fun idOf(key: String, etag: String?) = etag?.takeIf { MD5.matches(it) } ?: key
        fun norm(s: String) = OTHER.replace(s, "")
    }
}

/** FEAT-066 — reconnaît les coffrets de chaque série. */
object BoxShelf {
    /**
     * Règles 1 à 3 : choix de l'utilisateur ; jamais d'office les volumes DBZ ni « Autres DVD » ; même sous-ensemble et même
     * saison, numéros distincts, une seule image ([imageOf]) au plus — sans aucune image, seulement si les noms disent « disque ».
     * FEAT-086 : un dossier de 2e niveau est un coffret, sans autre condition.
     */
    fun mark(series: List<Series>, store: KeyValueStore, imageOf: (LibraryItem) -> String?): List<Series> {
        val choices = BoxStore(store)
        return series.map { s ->
            val place = places(s.discs, { choices.get(it.isoKey) },
                auto = { d -> d.slot?.takeIf { it.auto && !s.isOther }?.let { sl -> sl.number?.let { sl.key to it } } },
                valid = { m ->
                    if (m.all { it.slot!!.folder != null }) true else when (m.mapNotNull { imageOf(it.item) }.distinct().size) {
                        0 -> m.all { it.slot!!.explicit }
                        1 -> true
                        else -> false
                    }
                })
            if (place.isEmpty()) return@map s
            val bases = s.discs.mapNotNull { it.slot?.group }.distinct().size
            val names = place.entries.groupBy({ it.value.first }, { s.discs[it.key] }).mapValues { (k, m) -> nameOf(s, k, m, bases) }
            s.copy(discs = s.discs.mapIndexed { i, d -> place[i]?.let { (k, n) -> d.copy(box = BoxPlace(k, names.getValue(k), n)) } ?: d })
        }
    }

    /** « Saison 1 », « Coffret 3 » ; « Mairie City, saison 1 » si la série mêle plusieurs titres ; sinon le nom de la série. */
    private fun nameOf(s: Series, key: String, members: List<SeriesDisc>, bases: Int): String {
        val slots = members.mapNotNull { it.slot }
        slots.firstOrNull { it.folder != null && it.key == key }?.let { return it.folder!! }
        val base = slots.distinctBy { it.group }.singleOrNull()?.base?.takeIf { bases > 1 || s.isOther }
        val part = slots.map { it.part }.distinct().singleOrNull()
        return listOfNotNull(base, if (base == null) part else part?.lowercase()).joinToString(", ").ifEmpty { if (s.isOther) members[0].label else s.name }
    }
}

/** FEAT-066 S1 — état d'un coffret d'après ses disques. */
data class BoxState(val disc: DiscState, val offline: Boolean) {
    companion object {
        /** Coche : tous vus ; barre : au moins un vu ou commencé, part moyenne ; [offline] : tous téléchargés. */
        fun of(discs: List<DiscState>, pinned: List<Boolean>): BoxState {
            val seen = discs.isNotEmpty() && discs.all { it.seen }
            val started = discs.any { it.seen || it.fraction != null }
            val f = if (!started || seen) null
                else discs.sumOf { (if (it.seen) 1f else it.fraction ?: 0f).toDouble() }.toFloat() / discs.size
            return BoxState(DiscState(seen, f?.coerceIn(0.05f, 0.95f)), pinned.isNotEmpty() && pinned.all { it })
        }
    }
}

/** FEAT-066 — un CD et son numéro dans le coffret. */
data class BoxCd(val number: Int, val cd: CdDisc) {
    val label: String get() = listOfNotNull("Disque $number", cd.discTitle).joinToString(" · ")
}

/** FEAT-066 — une case de la rangée « CD audio » : CD seul ou coffret. */
sealed class CdEntry {
    data class One(val cd: CdDisc) : CdEntry()
    data class Box(val key: String, val title: String, val artist: String?, val year: String?, val discs: List<BoxCd>) : CdEntry() {
        val countLabel: String get() = "${discs.size} disques"
    }
}

/** FEAT-066 règle 4, S6 — coffrets de CD : même artiste, même album, numéro connu et distinct. */
object CdShelf {
    private val DISC = Regex("""(?i)[\s(\[,_-]+(?:disque|disc|disk|cd)[\s_.-]*0*(\d{1,2})[)\]]*$""")
    /** `CdCopy` ajoute un identifiant court entre parenthèses quand le nom du dossier est déjà pris. */
    private val COPY = Regex("""\s*\([0-9A-Za-z]{8}\)$""")

    /** Numéro écrit à la fin d'un nom : « Album (Disque 2) », « Album CD 2 ». */
    fun numberOf(name: String): Int? = DISC.find(COPY.replace(name.trim(), ""))?.groupValues?.get(1)?.toInt()?.takeIf { it > 0 }

    /** Titre de l'album sans « (Disque 2) ». */
    fun albumOf(title: String): String = DISC.replace(title.trim(), "").trim().ifEmpty { title }

    fun arrange(cds: List<CdDisc>, store: KeyValueStore): List<CdEntry> {
        val choices = BoxStore(store, BoxStore.CDS)
        val place = places(cds, { choices.get(it.id) },
            auto = { d -> d.discNumber?.takeIf { d.readable }?.let { "a:${SeriesShelf.keyOf(d.artist.orEmpty())}|${SeriesShelf.keyOf(albumOf(d.title))}" to it } },
            valid = { true })
        return group(cds.indices.toList(), { place[it]?.first }, { place.getValue(it).second }).map { g ->
            if (g.size == 1) return@map CdEntry.One(cds[g[0]])
            val discs = g.map { BoxCd(place.getValue(it).second, cds[it]) }
            val first = discs.firstOrNull { it.cd.readable }?.cd ?: discs[0].cd
            CdEntry.Box(place.getValue(g[0]).first, albumOf(first.title), first.artist, first.year, discs)
        }
    }
}
