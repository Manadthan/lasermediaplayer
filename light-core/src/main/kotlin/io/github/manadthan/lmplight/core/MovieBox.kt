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

    /** Le disque du coffret nommé par [text] (nom de fichier ou étiquette du disque), sinon null. */
    fun find(text: String?): Disc? =
        text?.let { CODE.find(it) }?.groupValues?.get(1)?.toInt()?.let { Disc(it, FILMS[it - 1]) }
}
