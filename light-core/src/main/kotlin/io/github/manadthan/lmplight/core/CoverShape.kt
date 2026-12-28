package io.github.manadthan.lmplight.core

import kotlin.math.abs

/** FEAT-076 — forme d'une jaquette de DVD ; même règle que la page web (`light-web/src/main.ts`). */
object CoverShape {
    /** Boîte carrée, à 10 % près : sa case l'est aussi, au lieu de couper l'image. */
    fun isSquare(width: Int, height: Int): Boolean = width > 0 && height > 0 && abs(width.toDouble() / height - 1) < 0.1
}
