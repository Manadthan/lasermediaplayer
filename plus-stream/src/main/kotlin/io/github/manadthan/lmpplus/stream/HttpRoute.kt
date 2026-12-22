package io.github.manadthan.lmpplus.stream

import java.net.HttpURLConnection
import java.net.URL

/**
 * FEAT-054 — point d'ouverture unique des connexions vers le stockage. Par défaut (LMP Plus) : `URL.openConnection()`,
 * comportement d'origine. LMP Light y branche son choix d'adresse (`AddressScout`).
 */
object HttpRoute {
    @Volatile var opener: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }

    fun open(url: String): HttpURLConnection = opener(URL(url))
}
