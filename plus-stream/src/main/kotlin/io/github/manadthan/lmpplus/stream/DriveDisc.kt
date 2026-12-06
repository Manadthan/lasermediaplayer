package io.github.manadthan.lmpplus.stream

import java.io.IOException

/**
 * FEAT-007b — le disque du lecteur USB comme [ByteSource] pour le moteur de copie (FEAT-007a, `DiscCopier`) : les
 * secteurs des VOB sont lus **déchiffrés** par libdvdcss (clé de chaque ensemble de VOB demandée au lecteur au premier
 * secteur lu de l'ensemble), les autres tels quels. Le moteur, qui passe ces octets à `DecryptingSource` sans clé,
 * n'y trouve plus de secteur brouillé ; s'il en restait un (clé refusée par le lecteur), il lève
 * `MissingTitleKeyException` : rien n'est envoyé comme déchiffré.
 *
 * Une lecture en échec lève [DriveReadException] (le moteur relit secteur par secteur, puis note les illisibles) ;
 * disque retiré ou lecteur débranché : [DiscGoneException], copie arrêtée.
 */
class DriveDisc(private val disc: SectorDevice) : ByteSource {
    override val size: Long = disc.capacity() * SECTOR

    /** Ensembles de VOB, d'après le système de fichiers (jamais brouillé). */
    private val sets: List<DecryptingSource.VobSet> = run {
        val r = SectorReader(object : ByteSource {
            override val size = this@DriveDisc.size
            override fun read(position: Long, length: Int) = readRaw(position, length, decrypt = false)
        })
        val entries = Udf.videoTs(r) ?: Iso9660.videoTs(r) ?: emptyList()
        DecryptingSource.vobSetsOf(entries)
    }
    private var keyed: Long = -1L

    override fun read(position: Long, length: Int): ByteArray {
        require(position % SECTOR == 0L) { "lecture non alignée : $position" }
        val first = position / SECTOR
        val n = ((minOf(size, position + length) - position + SECTOR - 1) / SECTOR).toInt()
        val out = ByteArray(n * SECTOR)
        var s = first
        while (s < first + n) {
            val set = sets.firstOrNull { s in it.sectors }
            // un morceau : jusqu'à la fin de l'ensemble de VOB, ou jusqu'au prochain ensemble
            val end = if (set != null) minOf(first + n, set.sectors.last + 1)
            else minOf(first + n, sets.filter { it.sectors.first > s }.minOfOrNull { it.sectors.first } ?: Long.MAX_VALUE)
            val count = (end - s).toInt()
            val keyAt = if (set != null && set.keyStart != keyed) set.keyStart.toInt() else -1
            val part = ByteArray(count * SECTOR)
            val got = disc.read(s.toInt(), count, part, keyAt, decrypt = set != null)
            if (got < 0) {
                val e = DriveReadException(got)
                if (e.gone) throw DiscGoneException(e) else throw e
            }
            if (set != null) keyed = set.keyStart
            if (got < count) throw DriveReadException(-2)          // lecture courte : le moteur relit secteur par secteur
            part.copyInto(out, ((s - first) * SECTOR).toInt())
            s = end
        }
        return out
    }

    private fun readRaw(position: Long, length: Int, decrypt: Boolean): ByteArray {
        val first = (position / SECTOR).toInt()
        val n = ((minOf(size, position + length) - position + SECTOR - 1) / SECTOR).toInt()
        val out = ByteArray(n * SECTOR)
        val got = disc.read(first, n, out, -1, decrypt)
        if (got < 0) throw DriveReadException(got)
        return if (got == n) out else out.copyOf(got * SECTOR)
    }

    override fun close() = disc.close()
}

/** Le lecteur vu par [DriveDisc] : `NativeDisc` (module `plus`) sur l'appareil, un faux lecteur dans les tests JVM. */
interface SectorDevice : AutoCloseable {
    /** Taille en secteurs (statut négatif : [DriveReadException]). */
    fun capacity(): Long

    /**
     * [count] secteurs à [lba] dans [out] ; [keyAt] ≥ 0 : clé de l'ensemble de VOB commençant à ce secteur, demandée
     * avant ; [decrypt] : secteurs brouillés déchiffrés. Renvoie le nombre de secteurs lus (lecture courte possible) ou
     * un statut négatif (liblaser `laser_status_t`, ou -1).
     */
    fun read(lba: Int, count: Int, out: ByteArray, keyAt: Int, decrypt: Boolean): Int

    override fun close()
}

/** Lecture du lecteur en échec : [status] = `laser_status_t` de liblaser (négatif), -1 pour libdvdcss. */
class DriveReadException(val status: Int) : IOException("lecture du disque impossible ($status)") {
    /** Le disque ou le lecteur a disparu : inutile de réessayer (copie arrêtée, reprise possible). */
    val gone: Boolean get() = status == LASER_ERR_MEDIA_GONE || status == LASER_ERR_NO_DEVICE || status == LASER_ERR_CANCELLED

    companion object {
        const val LASER_ERR_MEDIA_GONE = -3
        const val LASER_ERR_CANCELLED = -9
        const val LASER_ERR_NO_DEVICE = -10
    }
}

/** Disque retiré ou lecteur débranché pendant la copie : arrêt immédiat, l'envoi reste repris plus tard (S3). */
class DiscGoneException(cause: DriveReadException) : RuntimeException("disque retiré", cause)
