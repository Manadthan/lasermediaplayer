package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.DriveException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/**
 * FEAT-030c — réglages du flux optimisé (défauts Q1-Q6 acceptés par le PE) et classement des erreurs réseau / Drive.
 * Une seule source pour l'appli ([FluxRunner]) et le simulateur des tests (horloge simulée).
 */
object FluxPolicy {
    /** Q2 — tampon de Media3 pour être prêt au démarrage (vidéo et FLAC) ; le départ, lui, attend [DEPART_MS] (FEAT-048). */
    const val START_AHEAD_MS = 2_000L
    /**
     * Avant la 1re image, une lecture de Media3 n'est servie que jusqu'à 2 s + 2 s de marge (instant estimé au prorata
     * des secteurs) ; filet : un lecteur bloqué plus de [START_UNBLOCK_MS] lève cette limite.
     */
    const val START_MARGIN_MS = 2_000L
    const val START_UNBLOCK_MS = 2_000L
    /** FEAT-030b A10/A11 — tampon requis par Media3 pour repartir après un saut ou un changement de piste (> FLOOR_MS). */
    const val SEEK_START_MS = 800L
    /** Q1 — mise en mémoire sous 2 s d'avance… */
    const val STALL_MS = 2_000L
    /** … reprise quand l'avance est revenue à 10 s. */
    const val RESUME_MS = 10_000L
    /**
     * FEAT-048 — avance requise pour lancer l'image et le son ensemble (démarrage, saut hors mémoire). 6 s : 0 gel sur 20
     * démarrages simulés au débit de la Tab S3 ; à 2 s, 17 sur 20 figeaient aussitôt.
     */
    const val DEPART_MS = 6_000L
    /** FEAT-048 S7 — le besoin noté au journal est calculé sur les 30 s à venir. */
    const val NEED_WINDOW_MS = 30_000L
    /** Avant le 1er « armement » (avance vue ≥ [ARM_MS] depuis le démarrage / le saut), seule une avance < [FLOOR_MS] fige. */
    const val ARM_MS = 3_000L
    const val FLOOR_MS = 500L
    /** Q1 — avance visée ≥ 30 s : la source à blocs anticipe jusqu'à 50 s, dans la borne mémoire. */
    const val TARGET_AHEAD_MS = 50_000L
    /** S2 — données gardées derrière la position (retour de −10 s sans relecture). */
    const val KEEP_BEHIND_MS = 15_000L
    /** Q3 — borne des données de lecture en mémoire : blocs de la source + tampon de Media3. */
    const val MEMORY_BYTES = 96L shl 20
    /** Part du tampon de Media3 (échantillons démuxés), `DefaultLoadControl.setTargetBufferBytes`. */
    const val PLAYER_BUFFER_BYTES = 16 shl 20
    /** Part des blocs de la source (vidéo en mémoire ; le FLAC est sur disque, Q4). */
    const val STORE_BYTES = MEMORY_BYTES - PLAYER_BUFFER_BYTES
    /** Tampon de Media3 (durées) : il lit 10 à 15 s devant la position, la source anticipe au-delà. */
    const val PLAYER_MIN_BUFFER_MS = 10_000
    const val PLAYER_MAX_BUFFER_MS = 15_000
    /** Q4 — cache disque des FLAC (LRU). */
    const val FLAC_DISK_BYTES = 300L shl 20
    /** Q6 — nouveaux essais sur 5xx / délai dépassé : 3, attente 1 s, 2 s, 4 s ; puis message. */
    val RETRY_DELAYS_MS = longArrayOf(1_000, 2_000, 4_000)
    /** S5 — réseau perdu : nouvel essai chaque seconde ; « Réseau perdu » s'il ne revient pas en 30 s. */
    const val NET_RETRY_MS = 1_000L
    const val NET_LOST_MS = 30_000L
    /** Blocs de 128 Kio (64 secteurs) ; requêtes de 1 à 8 blocs consécutifs ; 2 requêtes d'anticipation à la fois + 1 urgente. */
    const val BLOCK = 128 * 1024
    const val URGENT_BLOCKS = 2
    const val MAX_REQUEST_BLOCKS = 4
    const val PARALLEL = 2
    /** S7 — débit mesuré sur les 5 dernières secondes de téléchargement ; `Réseau bilan` toutes les ~25 s. */
    const val METER_WINDOW_MS = 5_000L
    const val NET_WINDOW_S = 25
    /** Délai d'une requête HTTP (connexion, lecture). */
    const val HTTP_TIMEOUT_MS = 10_000
}

/** FEAT-030c S5 / S6 — erreur de flux montrée à l'utilisateur. */
class FluxException(val kind: Kind, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Kind {
        /** Jeton refusé après renouvellement (accès révoqué) : « Reconnexion à Google nécessaire ». */
        AUTH,
        /** 403 `downloadQuotaExceeded` (ou autre quota Drive). */
        QUOTA,
        /** Réseau absent depuis plus de [FluxPolicy.NET_LOST_MS]. */
        NETWORK_LOST,
        /** 5xx / délai dépassé après les nouveaux essais (Q6). */
        SERVER,
        /** Autre (fichier introuvable…). */
        OTHER,
    }

    /** Texte de l'écran d'erreur (S5 / S6). */
    val userMessage: String get() = when (kind) {
        Kind.AUTH -> "Reconnexion à Google nécessaire."
        Kind.QUOTA -> "Quota de téléchargement Google Drive dépassé pour ce fichier, réessayer plus tard."
        Kind.NETWORK_LOST -> "Réseau perdu."
        Kind.SERVER -> "Google Drive ne répond pas ($message) : réessayer."
        Kind.OTHER -> "Erreur Google Drive ($message)."
    }
}

/** FEAT-030c — que faire d'un échec de requête : abandon (message), nouvel essai borné (Q6), attente du réseau (S5). */
enum class FailureKind { FATAL, TRANSIENT, NETWORK }

object FluxFailures {
    fun kind(e: Throwable): FailureKind = when (e) {
        is FluxException -> FailureKind.FATAL
        is DriveException -> when {
            e.kind == DriveException.Kind.NETWORK -> FailureKind.NETWORK
            e.httpCode == 429 -> FailureKind.TRANSIENT                      // limite de débit : réessayer
            (e.httpCode ?: 0) >= 500 -> FailureKind.TRANSIENT
            e.kind == DriveException.Kind.OTHER && e.httpCode == null -> FailureKind.TRANSIENT
            else -> FailureKind.FATAL                                       // AUTH (après renouvellement), QUOTA, 404…
        }
        is SocketTimeoutException -> FailureKind.TRANSIENT                  // délai dépassé (S6)
        is InterruptedIOException -> FailureKind.FATAL                      // lecture abandonnée (fermeture)
        is IOException -> FailureKind.NETWORK                               // hôte inconnu, connexion refusée / coupée
        else -> FailureKind.FATAL
    }

    /** L'erreur montrée après abandon. */
    fun fatal(e: Throwable): FluxException = when {
        e is FluxException -> e
        e is DriveException && e.kind == DriveException.Kind.AUTH -> FluxException(FluxException.Kind.AUTH, e.message ?: "HTTP 401", e)
        e is DriveException && e.kind == DriveException.Kind.QUOTA -> FluxException(FluxException.Kind.QUOTA, e.message ?: "quota", e)
        kind(e) == FailureKind.TRANSIENT -> FluxException(FluxException.Kind.SERVER,
            (e as? DriveException)?.message ?: if (e is SocketTimeoutException) "délai dépassé" else (e.message ?: e.javaClass.simpleName), e)
        kind(e) == FailureKind.NETWORK -> FluxException(FluxException.Kind.NETWORK_LOST, e.javaClass.simpleName, e)
        else -> FluxException(FluxException.Kind.OTHER, e.message ?: e.javaClass.simpleName, e)
    }
}

/**
 * FEAT-030c — suivi des nouveaux essais d'une requête : Q6 (5xx, délai dépassé : 1 s, 2 s, 4 s puis abandon) et S5
 * (réseau : chaque seconde, sans limite — c'est le lecteur bloqué qui abandonne après [FluxPolicy.NET_LOST_MS]).
 */
class RetryState {
    var transientAttempts = 0; private set

    /** Attente avant le nouvel essai (ms), ou null : abandonner. */
    fun next(kind: FailureKind): Long? = when (kind) {
        FailureKind.FATAL -> null
        FailureKind.NETWORK -> FluxPolicy.NET_RETRY_MS
        FailureKind.TRANSIENT -> FluxPolicy.RETRY_DELAYS_MS.getOrNull(transientAttempts++)
    }

    fun success() { transientAttempts = 0 }
}

/**
 * FEAT-030c Q1 / S3 — porte de mise en mémoire : la lecture (image **et** son : le lecteur entier) s'arrête quand
 * l'avance passe sous 2 s, reprend quand elle est revenue à 10 s (ou que la fin est en mémoire). Juste après un
 * démarrage ou un saut (avance ≈ 2 s), la porte n'est armée qu'une fois l'avance montée à 3 s ; d'ici là seule une
 * avance < 0,5 s fige. Pourcentage affiché = avance / 10 s.
 */
class BufferGate {
    var buffering = false; private set
    /** FEAT-048 — départ retenu jusqu'à l'avance requise (démarrage, saut) : 1re image fixe, son arrêté. */
    var starting = false; private set
    /** La lecture peut avancer. */
    val open: Boolean get() = !buffering && !starting
    private var armed = false
    var stalls = 0; private set
    var stalledMs = 0L; private set
    private var since = 0L

    /** (Re)démarrage ou saut : la porte se désarme ; [hold] : le départ attend l'avance requise (FEAT-048). */
    fun restart(hold: Boolean = false) {
        armed = false
        buffering = false
        starting = hold
    }

    /**
     * Renvoie true si la lecture doit avancer. [complete] : tout le reste de l'épisode est en mémoire ; [ready] : au
     * départ, le lecteur peut jouer (les positions de lecture des flux sont donc bien celles du démarrage ou du saut).
     */
    fun update(aheadMs: Long, complete: Boolean, now: Long, ready: Boolean = true): Boolean {
        if (starting) {
            if (!ready || (!complete && aheadMs < FluxPolicy.DEPART_MS)) return false
            starting = false
        }
        if (aheadMs >= FluxPolicy.ARM_MS) armed = true
        if (buffering) {
            if (complete || aheadMs >= FluxPolicy.RESUME_MS) {
                buffering = false
                stalledMs += now - since
                armed = true
            }
        } else if (!complete && aheadMs < if (armed) FluxPolicy.STALL_MS else FluxPolicy.FLOOR_MS) {
            buffering = true
            stalls++
            since = now
        }
        return !buffering
    }

    /** Progression affichée : vers l'avance requise au départ, ou vers la reprise à 10 s. */
    fun percent(aheadMs: Long): Int =
        (aheadMs.coerceAtMost(FluxPolicy.RESUME_MS) * 100 / (if (starting) FluxPolicy.DEPART_MS else FluxPolicy.RESUME_MS)).toInt().coerceIn(0, 99)

    /** Durée de la mise en mémoire en cours (ms), 0 sinon. */
    fun current(now: Long) = if (buffering) now - since else 0L
}

/** FEAT-030c S7 — débit mesuré : octets reçus / durée de réception, sur les 5 dernières secondes de téléchargement. */
class ThroughputMeter(private val windowMs: Long = FluxPolicy.METER_WINDOW_MS) {
    private class Bucket(val second: Long) { var bytes = 0L; var activeMs = 0L }
    private val buckets = ArrayDeque<Bucket>()
    private var active = 0
    private var activeSince = 0L

    private fun bucket(now: Long): Bucket {
        val s = now / 1000
        val last = buckets.lastOrNull()
        if (last != null && last.second == s) return last
        return Bucket(s).also { buckets.addLast(it); while (buckets.size > 120) buckets.removeFirst() }
    }

    private fun accrue(now: Long) {
        if (active == 0) { activeSince = now; return }
        var t = activeSince
        while (t < now) {
            val end = minOf(now, (t / 1000 + 1) * 1000)
            bucket(t).activeMs += end - t
            t = end
        }
        activeSince = now
    }

    fun start(now: Long) { accrue(now); active++ }
    fun stop(now: Long) { accrue(now); active = maxOf(0, active - 1) }
    fun bytes(n: Long, now: Long) { accrue(now); bucket(now).bytes += n }

    /** Mbit/s sur les dernières [windowMs] de réception, ou null si rien reçu. */
    fun mbps(now: Long): Double? {
        accrue(now)
        var bytes = 0L
        var ms = 0L
        for (b in buckets.reversed()) {
            if (ms >= windowMs) break
            bytes += b.bytes; ms += b.activeMs
        }
        if (ms <= 0 || bytes <= 0) return null
        return bytes * 8.0 / ms / 1000.0
    }
}
