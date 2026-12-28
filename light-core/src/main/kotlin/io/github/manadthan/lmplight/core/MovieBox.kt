package io.github.manadthan.lmplight.core

/**
 * FEAT-047 — coffret « Dragon Box The Movies » (Toei Video, 2006, 8 disques, 17 films) : reconnu à la référence du disque
 * (`DSSD10371` / `DSTD-10371` … `10378`). Contenu : kanzenshuu.com/home-video/jp/dragon-box-movies ; titres français d'usage.
 */
object MovieBox {
    const val SERIES = "Dragon Ball, les films"

    data class Disc(val number: Int, val films: List<String>)

    private val CODE = Regex("""(?i)(?<![a-z0-9])DS[ST]D[\s_-]*1037([1-8])(?![0-9])""")
    private val FILMS = listOf(
        listOf("La Légende de Shenron", "Le Château du démon", "L'Aventure mystique"),
        listOf("À la poursuite de Garlic", "Le Robot des glaces", "Le Combat fratricide"),
        listOf("La Menace de Namek", "La Revanche de Cooler"),
        listOf("Cent mille guerriers de métal", "L'Offensive des cyborgs"),
        listOf("Broly le super guerrier", "Les Mercenaires de l'espace"),
        listOf("Rivaux dangereux", "Attaque Super Warrior !"),
        listOf("Fusions", "L'Attaque du dragon"),
        listOf("L'Armée du Ruban rouge"),
    )

    /** Un film dure de 41 à 80 min sur ces disques, tout le reste (bandes-annonces, bonus) moins de 11 min. */
    const val MIN_FILM_MS = 35 * 60_000L

    /**
     * Les films sont les premiers titres DVD du disque, dans l'ordre, et les seuls à durer plus de [MIN_FILM_MS] (constaté
     * sur les 8 disques) ; sinon la raison, et aucun titre n'est nommé.
     */
    fun layoutProblem(disc: Disc, titles: List<GenericTitle>): String? {
        val long = titles.filter { it.durationMs >= MIN_FILM_MS }.map { it.title }
        val expected = (1..disc.films.size).toList()
        return if (long == expected) null else "titres de plus de 35 min : $long au lieu de $expected"
    }

    /** Le disque du coffret nommé par [text] (nom de fichier ou étiquette du disque), sinon null. */
    fun find(text: String?): Disc? =
        text?.let { CODE.find(it) }?.groupValues?.get(1)?.toIntOrNull()?.let { n -> FILMS.getOrNull(n - 1)?.let { Disc(n, it) } }
}
