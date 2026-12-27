package io.github.manadthan.lmplight.core

/**
 * FEAT-052 — « Dragon Ball GT » : coffret Dragon Box GT (Pony Canyon, 2005) et DVD à l'unité (2008), mêmes disques 1 à 11 ;
 * le disque 12 (coffret) porte le téléfilm et les bonus. Répartition des épisodes : kanzenshuu.com/home-video/jp/dragon-box-gt.
 * Disposition mesurée sur le disque 1 : titre 1 = tout lire, 2 = sans génériques, 3 et suivants = un épisode chacun.
 *
 * La progression d'un disque GT garde le n° de **titre DVD** comme clé ([EpisodeRef.episode]), comme avant sa
 * reconnaissance : les reprises déjà enregistrées ou reçues par la synchro restent sur le bon épisode, sans conversion.
 */
object GtBox {
    const val NAME = "Dragon Ball GT"
    const val EPISODES = 64
    /** Disque du téléfilm et des bonus : pas d'épisode numéroté. */
    const val BONUS_DISC = 12
    const val FIRST_TITLE = 3
    private const val CHAPTERS = 6
    /** FEAT-083 S1 — le dernier épisode (disque 11, titre 7) n'a pas d'aperçu du suivant : 5 chapitres. */
    private const val LAST_CHAPTERS = 5
    private val EPISODE_MS = 20 * 60_000L..30 * 60_000L

    private const val GT = """(?:dbgt|dragon[\s_.-]*ball[\s_.-]*gt)(?![a-z])"""
    private val ANYWHERE = Regex("(?i)(?<![a-z0-9])$GT")
    private val DISC = Regex("""(?i)(?<![a-z0-9])$GT(?:[\s_.#-]|vol(?:ume)?|dis[ck]|disque|dvd|box)*(?:0*(\d{1,2})(?!\d)|(sp(?:ecial)?)(?![a-z0-9]))""")
    private val FILE = Regex("""(?i)^\s*$GT""")
    private val FILE_EPISODE = Regex("""(?i)^\s*$GT[\s_.-]*(?:[eé]p(?:isode)?|e)?[\s_.-]*0*(\d{1,3})(?!\d)""")
    /** Fichier d'un titre de DVD (`DBGT_01_T07_FR.srt`) : `01` y est le disque, pas l'épisode. */
    private val FILE_TITLE = Regex("""(?i)^\s*$GT[\s_.-]*\d{1,2}[\s_-]+T\d{1,2}(?!\d)""")

    /** Vrai si [text] (étiquette ou nom d'ISO) parle de GT, même sans numéro valable : alors jamais un volume DBZ. */
    fun mentions(text: String?): Boolean = text != null && ANYWHERE.containsMatchIn(text)

    /** N° de disque (1 à 12) d'une étiquette ou d'un nom d'ISO, ou null ; `DBGT_SP` est le disque 12 (FEAT-084 S7). */
    fun discOf(text: String?): Int? =
        text?.let { DISC.find(it) }?.groupValues?.let { (_, n, special) -> if (special.isNotEmpty()) BONUS_DISC else n.toInt() }?.takeIf { it in 1..BONUS_DISC }

    /** `dbgtsp` → `dbgt12` : nom sans ponctuation, pour qu'une image nommée d'une façon serve à l'ISO nommé de l'autre. */
    internal fun sameDisc(plainName: String): String = SPECIAL.replace(plainName, "$1$BONUS_DISC")
    private val SPECIAL = Regex("^(dbgt|dragonballgt)sp(?:ecial)?$")

    /** Épisodes du disque : 6 par disque, 5 sur les disques 10 et 11, aucun sur le 12. */
    fun episodes(disc: Int): IntRange = when (disc) {
        in 1..9 -> (disc - 1) * 6 + 1..disc * 6
        10 -> 55..59
        11 -> 60..64
        else -> IntRange.EMPTY
    }

    /** Titres DVD des épisodes du disque (clés de progression). */
    fun titles(disc: Int): IntRange = episodes(disc).let { e -> if (e.isEmpty()) IntRange.EMPTY else FIRST_TITLE until FIRST_TITLE + e.count() }

    fun refs(disc: Int): List<EpisodeRef> = episodes(disc).zip(titles(disc)) { e, t -> EpisodeRef(episode = t, title = t, gt = e) }

    /** S7 — null si les titres du disque sont ceux attendus, sinon ce qui ne va pas (pour le journal). */
    fun layoutProblem(disc: Int, titles: List<GenericTitle>): String? {
        val got = titles.filter { it.title >= FIRST_TITLE }
        val wanted = titles(disc)
        if (got.map { it.title } != wanted.toList()) return "titres ${got.map { it.title }} au lieu de ${wanted.toList()}"
        val bad = got.firstOrNull { it.chapters != chaptersOf(disc, it.title) || it.durationMs !in EPISODE_MS } ?: return null
        return "titre ${bad.title} : ${bad.chapters} chapitres, ${bad.durationMs / 1000} s"
    }

    private fun chaptersOf(disc: Int, title: Int) = if (episodes(disc).first + title - FIRST_TITLE == EPISODES) LAST_CHAPTERS else CHAPTERS

    /** S6 — le fichier [name] (FLAC, sous-titre) appartient à GT. */
    fun ownsFile(name: String): Boolean = FILE.containsMatchIn(name.substringAfterLast('/'))

    /** S6 — `DBGT_005_FR.srt` est à l'épisode 5 ; le 1er nombre fait foi, un fichier de titre n'est à aucun épisode. */
    fun fileIsEpisode(name: String, episode: Int): Boolean {
        val n = name.substringAfterLast('/')
        return !FILE_TITLE.containsMatchIn(n) && FILE_EPISODE.find(n)?.groupValues?.get(1)?.toInt() == episode
    }

    /** Titre français de l'épisode, traduit du japonais (ce n'est pas le titre officiel de la VF). */
    fun titleOf(episode: Int): String? = TITLES.getOrNull(episode - 1)

    private val TITLES = listOf(
        "Les mystérieuses Dragon Balls apparaissent !! Goku redevient un enfant !?",
        "C'est moi l'héroïne ! Pan s'envole dans l'espace !!",
        "Quels radins !! Imegga, la planète des marchands",
        "Wanted !! Goku est recherché !?",
        "J'ai trouvé un costaud !! Ledgic, le garde du corps",
        "Ça va piquer un peu !? Goku dentiste",
        "Ma chérie d'amour !? Trunks est la mariée",
        "Goku s'y met aussi !! Le pouvoir des moustaches à fond",
        "Zut alors !! Goku fonce vers la planète piège !?",
        "Dansez et attaquez !? Bon Para Para !!",
        "La malédiction de Lud !? Pan changée en poupée",
        "L'oracle divin est bien embêtant !! Lud s'éveille",
        "C'est lui le chef !? Myu, le mystérieux savant",
        "Le rythme est parfait !? Comment vaincre Lud !!",
        "Puisque c'est comme ça !! La fugue de Pan !?",
        "M2, la planète des machines… Gill, un traître !?",
        "Laissez faire Pan ! Opération sauvetage de Goku !!",
        "Ce n'est pas dans les données !! Goku passe aux choses sérieuses",
        "En avant !! Rild, le plus puissant des mutants",
        "Incroyable !! Un raz-de-marée de métal s'abat sur Goku",
        "Quelle histoire !! Goku changé en plaque de métal",
        "L'ambition dévoilée !! Baby, la forme de vie maléfique",
        "Un danger caché !? L'épave et le mystérieux garçon",
        "La contre-attaque de Baby !! Les Saiyans pris pour cible !!",
        "Catastrophe !! Baby est apparu sur Terre",
        "Gohan et Goten… la pire des bagarres entre frères !?",
        "L'ambition accomplie !? Vegeta possédé",
        "Goku est de retour… toute la Terre contre moi !?",
        "Ça sent le roussi !? Le Super Saiyan 3 est vaincu !!",
        "Goku anéanti !? Me voilà mort",
        "Quelle surprise !? Le monde du jeu de l'oie s'effondre",
        "Rends-nous Goku !! Oob, le guerrier en colère",
        "Prends ça, Baby ! Le rayon mortel du nouvel Oob !!",
        "Transformation ratée !? Goku, le grand singe déchaîné !!",
        "Le plus fort !! Goku devient Super Saiyan 4 !!",
        "Un monstre immortel !? Baby, le grand singe maléfique",
        "Terrible !! Double K.-O. entre Baby et Goku !!",
        "Avec la force de tous… le retour du Super Saiyan 4",
        "Cette fois, c'est fini ! La disparition de Baby",
        "La Terre explose !! La grave décision de Piccolo",
        "Le championnat du monde des arts martiaux : qui succédera à Satan ?",
        "Meurs, Goku !! De puissants ennemis reviennent de l'enfer",
        "Les guerriers démoniaques de l'enfer ! Le retour de Cell et Freezer",
        "Le cyborg ultime ! La fusion des deux C-17",
        "Vite, Goku !! La grande évasion de l'enfer",
        "Choc frontal !! Super Saiyan 4 contre Super C-17",
        "Grand renversement ! La double attaque de Goku et C-18",
        "Quelle surprise ! Shenron devient un ennemi !?",
        "L'ennemi le plus fort !? Le dragon aux terribles coups bas",
        "La puissance saiyanne brisée !? Le dragon à cinq étoiles, la bête électrique",
        "Le dragon à six étoiles ! Trouvez le point faible de sa grande tornade",
        "Pan, attention ! La botte secrète du dragon à sept étoiles",
        "Pan a disparu !? Un Kamehameha décuplé et des larmes",
        "Une puissance de 6 000 degrés ! Le guerrier du soleil",
        "Bulma passe à l'action ! Le plan pour transformer Vegeta",
        "Après le soleil, le froid extrême ! Les dragons frères du feu et de la glace",
        "Une force écrasante !! Le dragon qui règne sur les dragons maléfiques",
        "La contre-attaque commence !! Dépasser le Super Saiyan 4",
        "Ami ou ennemi… Vegeta, le grand singe déchaîné",
        "Fusion !! Le Super Gogeta ultime",
        "Je gagnerai, c'est sûr ! Goku a avalé la boule à quatre étoiles",
        "Sauvez Goku ! L'arrivée du dernier allié",
        "Une victoire miraculeuse !! Goku a sauvé l'univers",
        "Adieu, Goku… jusqu'au jour où nous nous reverrons",
    )
}
