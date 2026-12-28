package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.DriveException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * FEAT-093 S1 — traduction des erreurs techniques en messages français courts et actionnables pour l'utilisateur.
 * Pur JVM (testable sans Android) : aucun nom de classe Java ni trace technique brut n'est exposé.
 */
object LightErrors {
    fun userMessage(error: Throwable, fallback: String): String {
        val cause = unwrap(error)
        return when (cause) {
            is InsufficientSpaceException -> "Espace insuffisant (${cause.freeBytes shr 20} Mo libres, ${cause.neededBytes shr 20} Mo requis)."
            is DownloadCancelledException -> "Téléchargement annulé (reprise gardée)."
            is DriveException -> when (cause.kind) {
                DriveException.Kind.AUTH -> "Session Google expirée : reconnectez-vous dans les réglages."
                DriveException.Kind.QUOTA -> "Limite Google Drive atteinte : réessayez plus tard."
                DriveException.Kind.NO_SPACE -> "Espace de stockage Google Drive insuffisant."
                DriveException.Kind.NOT_FOUND -> "Fichier introuvable sur Google Drive."
                DriveException.Kind.NETWORK -> "Réseau indisponible : vérifiez la connexion."
                DriveException.Kind.OTHER -> fallback
            }
            is UnknownHostException -> "Réseau indisponible : vérifiez le Wi-Fi."
            is SocketTimeoutException -> "Délai dépassé : vérifiez la connexion réseau."
            is IOException -> fallback
            else -> fallback
        }
    }

    /** Message court affiché à la fin d'un téléchargement hors-ligne (succès, annulation ou erreur). */
    fun offlineFinishedMessage(title: String, result: Result<PinnedVolume>): String =
        result.fold(
            onSuccess = { "$title disponible hors-ligne (${it.bytesTotal shr 20} Mo)." },
            onFailure = { e ->
                when (e) {
                    is DownloadCancelledException -> "Téléchargement annulé : $title (reprise gardée)."
                    else -> "$title : ${userMessage(e, "échec du téléchargement hors-ligne.")}"
                }
            },
        )

    private fun unwrap(t: Throwable): Throwable {
        var cur: Throwable = t
        var depth = 0
        while (depth < 6) {
            if (cur is InsufficientSpaceException || cur is DownloadCancelledException || cur is DriveException ||
                cur is UnknownHostException || cur is SocketTimeoutException) return cur
            val next = cur.cause ?: return cur
            if (next === cur) return cur
            cur = next
            depth++
        }
        return cur
    }
}
