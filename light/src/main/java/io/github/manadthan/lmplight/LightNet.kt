package io.github.manadthan.lmplight

import io.github.manadthan.lmplight.core.AddressScout
import io.github.manadthan.lmpplus.stream.HttpRoute

/** FEAT-054 lot A — branche le choix d'adresse de Light sur toutes ses connexions à Google, une fois par processus. */
object LightNet {
    private var scout: AddressScout? = null

    @Synchronized fun install() {
        if (scout != null) return
        val s = AddressScout(log = LightLog::i)
        scout = s
        HttpRoute.opener = s::open
        // Sonde d'avance : le premier accès n'a plus à l'attendre
        for (host in listOf("oauth2.googleapis.com", "www.googleapis.com"))
            Thread({ s.warm(host) }, "LmpLight-sonde").apply { isDaemon = true }.start()
    }
}
