package io.github.manadthan.lmplight.core

/** FEAT-102 — niveau d'Anime4K, mêmes chaînes que la page web (FEAT-098) : nettoyage (Restore), puis doublement de la définition (CNN ×2). */
enum class Anime4kLevel(val label: String) {
    LIGHT("Allégé"),
    MEDIUM("Moyen"),
    FULL("Complet");

    fun lower(): Anime4kLevel? = entries.getOrNull(ordinal - 1)

    val nets: List<Anime4kNet> get() = when (this) {
        LIGHT -> listOf(Anime4kNet.RESTORE_M)
        MEDIUM -> listOf(Anime4kNet.RESTORE_M, Anime4kNet.CNN_M)
        FULL -> listOf(Anime4kNet.RESTORE_VL, Anime4kNet.CNN_VL)
    }

    /** Textures intermédiaires nécessaires, communes aux deux réseaux. */
    val layers: Int get() = nets.maxOf { it.outputs.size }
}

/**
 * Un réseau : [passes] shaders `shaders/<folder>/pass<N>.frag`. Chacun écrit la texture du même rang dans [outputs], sauf le dernier, qui
 * écrit l'image. [depth] couches de [width] textures, puis [last] textures de sortie, nommées comme dans bloc97/Anime4K.
 */
enum class Anime4kNet(val folder: String, val passes: Int, width: Int, depth: Int, last: Int) {
    RESTORE_M("anime4k_restore_cnn", 8, 1, 7, 0),
    CNN_M("anime4k_cnn", 9, 1, 7, 1),
    RESTORE_VL("anime4k_restore_vl", 17, 2, 8, 0),
    CNN_VL("anime4k_cnn_vl", 18, 2, 7, 3);

    val outputs: List<String> = List(depth * width) { k ->
        "conv2d" + (if (k < width) "" else "_${k / width}") + "_tf" + (if (k % width == 0) "" else "${k % width}")
    } + List(last) { k -> "conv2d_last_tf" + (if (k == 0) "" else "$k") }

    fun path(pass: Int) = "shaders/$folder/pass$pass.frag"

    /** Textures lues par un shader : rang dans [outputs], ou [MAIN] pour l'image d'entrée. */
    fun inputs(shader: String): List<Pair<String, Int>> = SAMPLER.findAll(shader).map { m ->
        val name = m.groupValues[1]
        "u_$name" to if (name == "MAIN") MAIN else outputs.indexOf(name).also { require(it >= 0) { "$folder : texture $name inconnue" } }
    }.toList()

    companion object {
        const val MAIN = -1
        private val SAMPLER = Regex("""uniform sampler2D u_(\w+);""")
    }
}
