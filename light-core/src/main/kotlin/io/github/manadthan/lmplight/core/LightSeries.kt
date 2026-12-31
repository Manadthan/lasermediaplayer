package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.library.CloudLibrary

/** FEAT-047 S4 — façon de nommer les disques d'une série. */
enum class DiscNaming(val label: String) {
    AUTO("Automatique"), DISC("Disque 1, 2, 3"), VOLUME("Volume 1, 2, 3"), FILE("Nom du fichier")
}

/** FEAT-047 — un disque rangé : son nom sous la jaquette ([label]) et la ligne secondaire ([detail]). */
data class SeriesDisc(val item: LibraryItem, val label: String, val detail: String, val films: List<String> = emptyList(),
    /** FEAT-066 : ce que dit son nom, et son coffret s'il en a un ([BoxShelf.mark]). */
    val slot: DiscSlot? = null, val box: BoxPlace? = null) {
    val isoKey: String get() = item.iso.key
}

/** FEAT-047 — une série : groupe d'ISO affiché ensemble, disques dans l'ordre. */
data class Series(val key: String, val name: String, val discs: List<SeriesDisc>, val naming: DiscNaming = DiscNaming.AUTO) {
    val isOther: Boolean get() = key == SeriesShelf.OTHER_KEY
    val countLabel: String get() = if (discs.size > 1) "${discs.size} disques" else "${discs.size} disque"
}

/** FEAT-047 — ce que dit un nom de fichier : base sans sa fin « SEASON n / DISC n / VOL n », ou préfixe suivi d'un numéro. */
data class DiscName(
    val pretty: String,
    val base: String,
    val season: Int? = null,
    val volume: Int? = null,
    val disc: Int? = null,
    val prefix: String? = null,
    val number: Int? = null,
    /** FEAT-066 — n° de coffret (« C1D2 », « Coffret 1 Disque 2 »), toujours avec un n° de disque. */
    val box: Int? = null,
) {
    /** Règle 4 : au moins un repère reconnu, et un nom qui reste. */
    val tagged: Boolean get() = base.isNotEmpty() && (season != null || volume != null || disc != null)

    companion object {
        private val SEPARATORS = Regex("""[_.\s]+|\s+-\s+""")
        private val SEASON_DISC = Regex("""(?i)^(.*?)[\s(\[-]*\bs0*(\d{1,2})\s*d0*(\d{1,2})[)\]]*$""")
        private val BOX_DISC = Regex("""(?i)^(.*?)[\s(\[-]*\bc0*(\d{1,2})\s*d0*(\d{1,2})[)\]]*$""")
        private val TAG = Regex("""(?i)^(.*?)[\s(\[,-]*\b(coffret|season|saison|disc|disk|disque|dvd|cd|volume|vol|tome)[\s-]*0*(\d{1,3})[)\]]*$""")
        private val NUMBERED = Regex("""^(.*?[^\d\s-])[\s-]*(\d{1,8})$""")
        private val ROMAN = Regex("^[IVX]+$")
        private val VOWEL = Regex("[AEIOUYÀÂÉÈÊËÎÏÔÙÛÜ]")

        /** « MA_SERIE » → « Ma Serie » ; les noms qui ont déjà des minuscules et les sigles (« DSSD ») sont gardés. */
        fun pretty(raw: String): String {
            val s = SEPARATORS.replace(raw, " ").trim()
            if (s.any { it.isLowerCase() }) return s
            return s.split(' ').joinToString(" ") { w ->
                if (ROMAN.matches(w) || !VOWEL.containsMatchIn(w)) w else w.take(1) + w.drop(1).lowercase()
            }
        }

        fun parse(raw: String): DiscName {
            var rest = SEPARATORS.replace(raw, " ").trim()
            var season: Int? = null; var volume: Int? = null; var disc: Int? = null; var box: Int? = null
            SEASON_DISC.find(rest)?.let { m ->
                rest = m.groupValues[1]; season = m.groupValues[2].toInt(); disc = m.groupValues[3].toInt()
            }
            if (disc == null) BOX_DISC.find(rest)?.let { m ->
                rest = m.groupValues[1]; box = m.groupValues[2].toInt(); disc = m.groupValues[3].toInt()
            }
            while (true) {
                val m = TAG.find(rest) ?: break
                val n = m.groupValues[3].toInt()
                when (m.groupValues[2].lowercase()) {
                    // « Série Coffret 2 » sans disque : un simple numéro, comme avant
                    "coffret" -> if (disc == null) break else box = box ?: n
                    "season", "saison" -> season = season ?: n
                    "volume", "vol", "tome" -> volume = volume ?: n
                    else -> disc = disc ?: n
                }
                rest = m.groupValues[1]
            }
            val base = pretty(rest.trim(' ', '-', ','))
            if (season != null || volume != null || disc != null) return DiscName(pretty(raw), base, season, volume, disc, box = box)
            val num = NUMBERED.find(rest)
            val n = num?.groupValues?.get(2)?.toInt()
            // une année (« Alien 1979 ») fait partie du titre
            if (num == null || n == null || (num.groupValues[2].length == 4 && n in 1900..2099)) return DiscName(pretty(raw), base)
            return DiscName(pretty(raw), base, prefix = pretty(num.groupValues[1].trim(' ', '-')), number = n)
        }
    }
}

/**
 * FEAT-047 S4 — choix de rangement de l'utilisateur, sur l'appareil : `series_name|<série automatique>` = nom choisi
 * (un nouvel ISO du même groupe suit), `series_disc|<identifiant Drive>` = série du disque (survit au renommage du
 * fichier), `series_naming|<série>` = façon de nommer les disques.
 */
class SeriesStore(private val store: KeyValueStore) {
    fun nameOf(autoKey: String): String? = store.get(NAME + autoKey)?.ifBlank { null }
    fun seriesOf(isoKey: String): String? = store.get(DISC + isoKey)?.ifBlank { null }
    fun namingOf(key: String): DiscNaming =
        store.get(NAMING + key)?.let { s -> DiscNaming.values().firstOrNull { it.name == s } } ?: DiscNaming.AUTO

    /** Range [isoKey] dans la série [name] ; null : retour au rangement automatique. */
    fun move(isoKey: String, name: String?) {
        val n = name?.trim().orEmpty()
        if (n.isEmpty()) store.remove(DISC + isoKey) else store.put(DISC + isoKey, n)
    }

    /** Renomme [series] ; renvoie sa nouvelle clé. Un nom déjà pris réunit les deux séries. */
    fun rename(series: Series, name: String, naming: DiscNaming): String {
        val n = name.trim().ifEmpty { series.name }
        val key = SeriesShelf.keyOf(n)
        if (n != series.name) {
            for (k in keysNamed(series.key)) store.put(k, n)
            for (d in series.discs) {
                val auto = SeriesShelf.autoKey(d.item)
                // le nom suit le groupe automatique, sauf s'il a déjà été envoyé vers une autre série
                if (auto != null && SeriesShelf.keyOf(nameOf(auto) ?: auto).let { it == series.key || it == key }) store.put(NAME + auto, n)
                // un volume DBZ est reconnu par son disque : pas besoin de l'attacher à son fichier
                if (d.item.volume == null) store.put(DISC + d.isoKey, n)
            }
        }
        store.remove(NAMING + series.key)
        if (naming == DiscNaming.AUTO) store.remove(NAMING + key) else store.put(NAMING + key, naming.name)
        return key
    }

    /** Revient au rangement automatique pour tous les disques de [series]. */
    fun reset(series: Series) {
        keysNamed(series.key).forEach(store::remove)
        series.discs.forEach { store.remove(DISC + it.isoKey) }
        store.remove(NAMING + series.key)
    }

    private fun keysNamed(seriesKey: String): List<String> = store.keys().filter { k ->
        (k.startsWith(NAME) || k.startsWith(DISC)) && store.get(k)?.let { SeriesShelf.keyOf(it) } == seriesKey
    }

    private companion object {
        const val NAME = "series_name|"
        const val DISC = "series_disc|"
        const val NAMING = "series_naming|"
    }
}

/**
 * FEAT-047 §3 — rangement des ISO par série, sans réseau ni ouverture d'ISO. Première règle qui s'applique : choix de
 * l'utilisateur, sous-dossier Drive (1er niveau ; le 2e est un coffret, FEAT-087), dossier de sa famille (FEAT-084), volume DBZ ou coffret des films ([MovieBox]), nom sans sa fin « SEASON / DISC / VOL n », préfixe commun numéroté,
 * sinon « Autres DVD ».
 */
object SeriesShelf {
    const val OTHER_NAME = "Autres DVD"
    const val OTHER_KEY = "autres dvd"
    const val DBZ_NAME = "Dragon Ball Z"

    /** Dossiers de rangement qui ne nomment pas une série (« DVD/ISO/… »). */
    private val PLAIN_FOLDERS = setOf("iso", "isos", "dvd", "dvds", "video", "videos")
    private val DBZ = Regex("""(?i)(dbz|dragon[\s_.-]*ball[\s_.-]*z(?![a-z]))""")
    private val PUNCTUATION = Regex("""[\s_.,;:'’-]+""")

    fun keyOf(name: String): String = PUNCTUATION.replace(LibrarySearch.normalize(name), " ").trim()

    private fun fileTitle(item: LibraryItem) = CloudLibrary.titleOf(item.iso.name)

    /** FEAT-087 — « série/coffret/ » : les deux premiers dossiers après le dernier dossier de rangement. */
    private data class Folder(val series: String, val box: String?)

    private fun placeOf(item: LibraryItem): Folder? =
        item.iso.name.substringBeforeLast('/', "").split('/').map { it.trim() }.filter { it.isNotEmpty() }
            .takeLastWhile { keyOf(it) !in PLAIN_FOLDERS }
            .let { f -> f.firstOrNull()?.let { Folder(it, f.getOrNull(1)) } }

    private fun folderOf(item: LibraryItem): String? = placeOf(item)?.series

    /** Clé de la série automatique (règles 2 à 5) ; null : « Autres DVD », si aucun autre nom n'a le même préfixe. */
    internal fun autoKey(item: LibraryItem): String? = autoName(item)?.let(::keyOf)

    private fun autoName(item: LibraryItem): String? = folderOf(item) ?: ownName(item)

    /** Série d'après le disque seul, sans son dossier. */
    private fun ownName(item: LibraryItem): String? {
        if (item.volume != null) return DBZ_NAME
        if (item.gt != null) return GtBox.NAME
        if (item.us != null) return UsBox.NAME
        if (item.box != null) return MovieBox.SERIES
        val n = DiscName.parse(fileTitle(item))
        return if (n.tagged) n.base else n.prefix
    }

    /** FEAT-084 — ce qui rapproche deux disques : la série connue, sinon les deux premiers mots du nom (« Saint Seiya … »). */
    private fun familyOf(item: LibraryItem): String? {
        val key = ownName(item)?.let(::keyOf)?.ifEmpty { null } ?: return null
        return if (item.volume != null || item.gt != null || item.us != null || item.box != null) "=$key" else key.split(' ').take(2).joinToString(" ")
    }

    /** Coffret et saison dits par le nom : deux disques d'un même coffret ont les mêmes. */
    private fun partOf(item: LibraryItem, name: DiscName): String =
        item.us?.let { "${it.box}|" } ?: "${name.box ?: ""}|${name.season ?: ""}"

    /**
     * FEAT-084 — où ranger un disque copié à côté : la série des dossiers dont tous les disques reconnus sont de sa famille ; deux séries
     * possibles : aucune. FEAT-087 : dans cette série, le seul dossier qui ait aussi son coffret et sa saison.
     */
    private class Homes(items: List<LibraryItem>, names: Map<String, DiscName>) {
        private class Leaf(val folder: Folder, val family: String, val part: String?)
        private val leaves = items.filter { placeOf(it) != null }.groupBy { i -> placeOf(i)!!.let { keyOf(it.series) to it.box?.let(::keyOf) } }.values.mapNotNull { members ->
            val family = members.mapNotNull(::familyOf).distinct().singleOrNull() ?: return@mapNotNull null
            Leaf(placeOf(members.first())!!, family, members.filter { familyOf(it) != null }.map { partOf(it, names.getValue(it.iso.key)) }.distinct().singleOrNull())
        }

        fun of(item: LibraryItem, name: DiscName): Folder? {
            val family = familyOf(item) ?: return null
            val mine = leaves.filter { it.family == family }
            if (mine.distinctBy { keyOf(it.folder.series) }.size != 1) return null
            return Folder(mine.first().folder.series, mine.filter { it.part == partOf(item, name) }.singleOrNull()?.folder?.box)
        }
    }

    /** [folder] : son dossier de 2e niveau, donc son coffret ; [apart] : séparé à la main. */
    private class Placed(val item: LibraryItem, val name: DiscName, val series: String, val numbered: Boolean, val folder: String?, val apart: Boolean) {
        val box: MovieBox.Disc? = item.box
        /** Disques d'un même sous-ensemble (même base, même préfixe) côte à côte, puis saison, volume, disque. */
        val group: String = keyOf(when {
            item.volume != null -> DBZ_NAME
            item.gt != null -> GtBox.NAME
            item.us != null -> UsBox.NAME
            box != null -> MovieBox.SERIES
            name.tagged -> name.base
            numbered -> name.prefix!!
            else -> name.pretty
        })
        val number: Int? get() = item.volume ?: item.gt ?: item.us?.number ?: box?.number ?: name.volume ?: name.disc ?: name.number.takeIf { numbered }
    }

    fun arrange(items: List<LibraryItem>, store: KeyValueStore): List<Series> {
        val choices = SeriesStore(store)
        val boxes = BoxStore(store)
        val history = LastPlayedStore(store)
        val names = items.associate { it.iso.key to DiscName.parse(fileTitle(it)) }
        val numbers = names.values.filter { it.prefix != null }.groupBy({ keyOf(it.prefix!!) }, { it.number!! })

        // « Dragon Ball film 3 » rangé à la main ou par dossier n'est pas le Vol. 3 : seuls le disque lu ou « Z » le disent
        val seen = items.associate { raw ->
            val sure = raw.known?.volume != null || DBZ.containsMatchIn(fileTitle(raw))
            raw.iso.key to if (raw.volume != null && !sure && (choices.seriesOf(raw.iso.key) != null || folderOf(raw) != null)) raw.copy(volume = null) else raw
        }
        // un disque sorti de son dossier à la main ne compte plus ; renommer la série du dossier ne l'en sort pas
        val homes = Homes(items.map { seen.getValue(it.iso.key) }.filter { item ->
            val manual = choices.seriesOf(item.iso.key)
            manual == null || folderOf(item)?.let { keyOf(choices.nameOf(keyOf(it)) ?: it) } == keyOf(manual)
        }, names)

        val placed = items.map { raw ->
            val name = names.getValue(raw.iso.key)
            val manual = choices.seriesOf(raw.iso.key)
            val item = seen.getValue(raw.iso.key)
            val prefixKey = name.prefix?.let(::keyOf)
            val numbered = prefixKey != null && (numbers.getValue(prefixKey).size > 1 || choices.nameOf(prefixKey) != null)
            val auto = autoName(item)?.takeIf { folderOf(item) != null || item.volume != null || item.gt != null || item.us != null || item.box != null || name.tagged || numbered }
            // copié à côté des dossiers de série : il rejoint le sien, sauf si sa série automatique a été renommée
            val home = if (folderOf(item) != null || ownName(item)?.let { choices.nameOf(keyOf(it)) } != null) null else homes.of(item, name)
            val series = (home?.series ?: auto)?.let { choices.nameOf(keyOf(it)) ?: it } ?: OTHER_NAME
            // déplacé vers une autre série, le disque quitte aussi son coffret
            val folder = (placeOf(item) ?: home)?.box?.takeIf { manual == null || keyOf(manual) == keyOf(series) }
            Placed(item, name, manual ?: series, numbered, folder, boxes.get(raw.iso.key) == BoxStore.Choice.Apart)
        }

        val all = placed.groupBy { keyOf(it.series) }.map { (key, members) ->
            val sorted = members.sortedWith(order(boxNumbers(members)))
            val naming = choices.namingOf(key)
            val title = if (key == OTHER_KEY) OTHER_NAME else members.first().series
            Series(key, title, label(sorted, numbers, naming, key), naming)
        }
        val played = all.associate { s -> s.key to s.discs.maxOf { history.playedAt(it.isoKey) } }
        return all.sortedWith(compareBy<Series> { it.isOther }.thenByDescending { played.getValue(it.key) }
            .then { a, b -> natural(a.key, b.key) })
    }

    /** FEAT-109 S9 — n° de chaque coffret-dossier, dit par ses disques ; vide si l'un n'en a pas un seul, ou si deux ont le même. */
    private fun boxNumbers(members: List<Placed>): Map<String, Int> {
        val all = members.filter { it.folder != null }.groupBy { keyOf(it.folder!!) }
            .mapValues { (_, m) -> m.mapNotNull { it.item.us?.box ?: it.name.box ?: it.name.season }.distinct().singleOrNull() }
        val known = all.values.filterNotNull().distinct()
        return if (known.size < all.size) emptyMap() else all.mapValues { it.value!! }
    }

    private fun order(boxes: Map<String, Int>): Comparator<Placed> = compareBy<Placed> { it.folder == null }
        .thenBy { p -> p.folder?.let { boxes[keyOf(it)] } ?: 0 }
        .then { a, b -> natural(a.folder.orEmpty(), b.folder.orEmpty()) }
        .then { a, b -> natural(a.group, b.group) }
        .thenBy { if (it.item.us != null) 0 else it.name.season ?: 0 }
        .thenBy { it.name.box ?: 0 }
        .thenBy { it.number ?: Int.MAX_VALUE }
        .thenBy { it.name.disc ?: 0 }
        .then { a, b -> natural(a.name.pretty, b.name.pretty) }

    private fun label(sorted: List<Placed>, numbers: Map<String, List<Int>>, naming: DiscNaming, key: String): List<SeriesDisc> {
        val bases = sorted.filter { it.item.volume == null && it.item.gt == null && it.item.us == null && it.box == null && it.name.tagged }.map { it.group }.distinct()
        val own = sorted.map { p ->
            if (!p.numbered || p.item.volume != null || p.item.gt != null || p.item.us != null || p.box != null || p.name.tagged) p.number
            else {
                // « DSSD10371 » : rang dans la suite ; « Film 3 » : le numéro écrit
                val first = numbers.getValue(keyOf(p.name.prefix!!)).min()
                if (first >= 100) (p.name.number!! - first + 1).takeIf { it <= 99 } else p.name.number
            }
        }
        // FEAT-087 : numéros et noms propres à chaque coffret-dossier d'au moins deux disques
        val scope = sorted.map { p -> p.folder?.takeIf { !p.apart }?.let(::keyOf) }.let { all -> all.map { k -> k?.takeIf { all.count { it == k } > 1 } } }
        val slots = sorted.mapIndexed { i, p -> slotOf(p, own[i]) }
        val seats = arrayOfNulls<Int>(sorted.size)
        for (members in sorted.indices.filter { scope[it] != null }.groupBy { scope[it] }.values) {
            for (i in members) slots[i].number?.let { n -> if (members.none { seats[it] == n }) seats[i] = n }
            for (i in members) if (seats[i] == null) seats[i] = (members.mapNotNull { seats[it] }.maxOrNull() ?: 0) + 1
        }
        /** Tous les disques numérotés du coffret-dossier disent le même coffret et la même saison : inutile de les répéter. */
        val uniform = sorted.indices.filter { scope[it] != null }.groupBy { scope[it] }
            .filterValues { m -> m.map { slots[it] }.filter { it.explicit }.distinctBy { it.group to it.part }.size == 1 }.keys
        val free = sorted.indices.filter { scope[it] == null }
        val usable = free.none { own[it] == null } && free.distinctBy { own[it] }.size == free.size
        val auto = sorted.mapIndexed { i, p ->
            val n = p.name
            when {
                key == OTHER_KEY -> n.pretty
                scope[i] in uniform && slots[i].explicit && p.item.gt == null -> "Disque ${slots[i].number}"
                p.item.volume != null || p.item.gt != null || p.item.us != null -> p.item.caption
                p.box != null -> "Disque ${p.box.number}"
                n.tagged -> {
                    // plusieurs bases dans la série : « Sanctuaire, vol. 1 » plutôt que « Vol. 1 »
                    val subset = if (bases.size < 2) null
                        else if (p.group.startsWith("$key ")) n.base.drop(key.length).trim(' ', '-', ',', ':') else n.base.takeIf { p.group != key }
                    listOfNotNull(subset, n.box?.let { "coffret $it" }, n.season?.let { "saison $it" }, n.volume?.let { "vol. $it" }, n.disc?.let { "disque $it" })
                        .joinToString(", ").replaceFirstChar { it.uppercase() }
                }
                p.numbered -> "Disque ${own[i] ?: (i + 1)}"
                else -> n.pretty
            }
        }
        return sorted.mapIndexed { i, p ->
            val file = fileTitle(p.item)
            val n = seats[i] ?: if (usable) own[i]!! else free.indexOf(i) + 1
            val text = when (naming) {
                DiscNaming.DISC -> "Disque $n"
                DiscNaming.VOLUME -> "Volume $n"
                DiscNaming.FILE -> file
                DiscNaming.AUTO -> if (auto.indices.count { auto[it] == auto[i] && (scope[i] == null || scope[it] == scope[i]) } > 1) p.name.pretty else auto[i]   // jamais deux noms identiques
            }
            val detail = when {
                p.item.volume != null || p.item.gt != null || p.item.us != null -> p.item.subCaption
                p.box != null -> p.box.films.joinToString(" · ")
                text == file || text == p.name.pretty || p.name.tagged -> "DVD"
                else -> file
            }
            SeriesDisc(p.item, text, detail, p.box?.films.orEmpty(),
                if (p.folder == null) slots[i] else slots[i].copy(folder = p.folder, number = seats[i] ?: slots[i].number, auto = true))
        }
    }

    /** FEAT-066 — place du disque d'après son nom ; [number] : son numéro dans la série. */
    private fun slotOf(p: Placed, number: Int?): DiscSlot {
        val n = p.name
        val us = p.item.us
        return when {
            p.item.volume != null -> DiscSlot(p.group, DBZ_NAME, null, number, explicit = false, auto = false)
            p.item.gt != null -> DiscSlot(p.group, GtBox.NAME, null, number, explicit = true)
            us != null -> DiscSlot(p.group, UsBox.NAME, "Coffret ${us.box}", us.disc, explicit = true)
            p.box != null -> DiscSlot(p.group, MovieBox.SERIES, null, number, explicit = true)
            n.tagged -> DiscSlot(p.group, n.base, listOfNotNull(n.box?.let { "coffret $it" }, n.season?.let { "saison $it" }, n.volume?.takeIf { n.disc != null }?.let { "vol. $it" })
                .joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { null }, n.disc ?: n.volume, explicit = n.disc != null)
            p.numbered -> DiscSlot(p.group, n.prefix!!, null, number, explicit = false)
            else -> DiscSlot(p.group, n.pretty, null, null, explicit = false, auto = false)
        }
    }

    private val CHUNKS = Regex("""\d+|\D+""")

    /** Ordre « naturel » : « disque 10 » après « disque 2 ». */
    fun natural(a: String, b: String): Int {
        val x = CHUNKS.findAll(LibrarySearch.normalize(a)).map { it.value }.toList()
        val y = CHUNKS.findAll(LibrarySearch.normalize(b)).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val c = if (x[i][0].isDigit() && y[i][0].isDigit()) x[i].toBigInteger().compareTo(y[i].toBigInteger()) else x[i].compareTo(y[i])
            if (c != 0) return c
        }
        return x.size.compareTo(y.size)
    }

    /** S5 — disques dont essayer la jaquette, dans l'ordre : le disque, puis sa série (jamais dans « Autres DVD »). */
    fun coverCandidates(series: Series, disc: SeriesDisc): List<SeriesDisc> =
        if (series.isOther) listOf(disc) else listOf(disc) + series.discs.filter { it.isoKey != disc.isoKey }
            .sortedBy { if (disc.box != null && it.box?.key == disc.box.key) 0 else 1 }   // FEAT-066 : son coffret d'abord

    /** S7 — disques de toutes les séries qui répondent à la recherche (série, nom, volume, épisode) et au filtre. */
    fun search(
        series: List<Series>, query: String, filter: LibraryFilter,
        isPinned: (LibraryItem) -> Boolean, progressOf: (LibraryItem) -> VolumeProgress,
    ): List<Pair<Series, SeriesDisc>> = series.flatMap { s -> s.discs.map { s to it } }.filter { (s, d) ->
        LibrarySearch.matchesFilter(d.item, filter, isPinned(d.item), progressOf(d.item)) &&
            LibrarySearch.matchesQuery(d.item, query, "${s.name} ${d.label} ${d.films.joinToString(" ")}")
    }
}

/** FEAT-047 S6 — état sur la jaquette : [seen] = coche ; [fraction] = barre d'un disque commencé, sinon null. */
data class DiscState(val seen: Boolean, val fraction: Float?) {
    companion object {
        fun of(progress: VolumeProgress, last: LastPlayed?): DiscState {
            if (progress.isComplete) return DiscState(true, null)
            if (!progress.isInProgress) return DiscState(false, null)
            val current = if (progress.hasResume) last?.progressFraction ?: 0f else 0f
            val f = if (progress.totalCount > 0) (progress.watchedCount + current) / progress.totalCount else current
            return DiscState(false, f.coerceIn(0.05f, 0.95f))
        }
    }
}

/**
 * FEAT-047 S3 — « Reprendre » : un épisode par disque commencé, dernier lu en premier. Le point de reprise fait foi
 * ([ResumeStore]) ; l'historique donne la date et la durée. Un disque sans historique (lu avant cette version, ou
 * progression reçue de Plus) vient à la fin.
 */
object ResumeShelf {
    fun build(discs: List<LibraryItem>, store: KeyValueStore): List<LastPlayed> {
        val history = LastPlayedStore(store)
        return discs.mapNotNull { item ->
            val last = history.get(item.iso.key)
            val discId = item.known?.discId ?: last?.discId ?: return@mapNotNull null
            val resumes = ResumeStore(store, discId)
            val point = last?.let { resumes.get(it.episode) }
                ?: item.progressKeys.firstNotNullOfOrNull { resumes.get(it) }
                ?: return@mapNotNull null
            if (last != null && last.episode == point.episode) last.copy(positionMs = point.positionMs, trackId = point.trackId,
                title = if (item.gt != null || item.us != null || item.box != null || DiscTitles.of(discId) != null) item.refOf(point.episode, discId).label else last.title)   // « Titre 7 » gardé par une version plus ancienne
            else LastPlayed(item.iso.key, item.iso.name, item.volume, discId, point.episode,
                item.refOf(point.episode, discId).label, point.positionMs, 0L, point.trackId, 0L)
        }.sortedByDescending { it.updatedAtMs }
    }
}

/** FEAT-047 S4 — essai d'un réglage de série sans rien enregistrer : lit [base], garde les écritures en mémoire. */
class DraftStore(private val base: KeyValueStore) : KeyValueStore {
    private val changes = HashMap<String, String?>()
    override fun get(key: String): String? = if (key in changes) changes[key] else base.get(key)
    override fun put(key: String, value: String) { changes[key] = value }
    override fun remove(key: String) { changes[key] = null }
    override fun keys(): Set<String> = base.keys() - changes.filterValues { it == null }.keys + changes.filterValues { it != null }.keys
}

/** FEAT-047 S4 — noms des disques de [series] si elle était nommée selon [naming] (aperçu de l'écran « Renommer »). */
fun SeriesShelf.preview(items: List<LibraryItem>, store: KeyValueStore, series: Series, naming: DiscNaming): List<String> {
    val draft = DraftStore(store)
    val key = SeriesStore(draft).rename(series, series.name, naming)
    return arrange(items, draft).firstOrNull { it.key == key }?.discs?.map { it.label }.orEmpty()
}

/** FEAT-047 S9 — les mêmes séries et les mêmes noms, réduits aux disques retenus par [keep] (hors-ligne). */
fun List<Series>.only(keep: (SeriesDisc) -> Boolean): List<Series> =
    map { s -> s.copy(discs = s.discs.filter(keep)) }.filter { it.discs.isNotEmpty() }
