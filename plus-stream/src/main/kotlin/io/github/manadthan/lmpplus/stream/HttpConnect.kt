package io.github.manadthan.lmpplus.stream

import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException

/**
 * FEAT-030d (LMP Light) — connexion HTTP en plusieurs essais : la phase de connexion (TCP/TLS) est faite à part, avec le
 * délai de connexion de la requête ; si elle échoue (délai dépassé, refus, pas de route), une nouvelle connexion est
 * ouverte, jusqu'à [attempts] fois. Retour Tab S3 : le renouvellement du jeton prenait 15,7 s (délai de 15 s épuisé sur
 * une 1re adresse injoignable, puis succès sur une autre). Avec [attempts] = 1 (défaut de Plus), la connexion n'est pas
 * ouverte ici : comportement d'origine inchangé.
 */
object HttpConnect {
    /** [open] crée la connexion entièrement configurée (méthode, délais, en-têtes) ; renvoyée connectée si [attempts] > 1. */
    fun open(attempts: Int, open: () -> HttpURLConnection): HttpURLConnection {
        if (attempts <= 1) return open()
        var last: IOException? = null
        for (i in 1..attempts) {
            val c = open()
            try {
                c.connect()
                return c
            } catch (e: SocketTimeoutException) { c.disconnect(); last = e
            } catch (e: ConnectException) { c.disconnect(); last = e
            } catch (e: NoRouteToHostException) { c.disconnect(); last = e }
        }
        throw last!!
    }
}
