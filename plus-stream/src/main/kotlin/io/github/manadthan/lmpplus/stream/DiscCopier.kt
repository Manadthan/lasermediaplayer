package io.github.manadthan.lmpplus.stream

import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/**
 * FEAT-007a — moteur de copie : un DVD (lecteur USB, ou image brute dans les tests) → flux d'ISO **déchiffré**, écrit
 * dans l'ordre des secteurs dans [OutputStream] (FEAT-007b : envoi multipart vers le cloud), avec l'index FEAT-004 de
 * cet ISO calculé avant la copie à travers la vue déchiffrée ([DecryptingSource]) : rien n'est relu après.
 *
 * Mémoire bornée : un tampon de [chunkSectors] secteurs (1 Mio par défaut). Secteurs illisibles (disque rayé, S3) :
 * une lecture de bloc en échec est refaite secteur par secteur, chaque secteur essayé [tries] fois puis remplacé par des
 * zéros et noté dans le rapport ; au-delà de [maxUnreadableRatio] du disque, [TooManyUnreadableException]. Une clé de
 * titre manquante lève [MissingTitleKeyException] (S4).
 */
class DiscCopier(
    private val chunkSectors: Int = 512,
    private val tries: Int = 3,
    private val maxUnreadableRatio: Double = 0.01,
) {
    /** Avancement : secteurs écrits, total, secteurs illisibles jusqu'ici. */
    fun interface Progress { fun update(done: Long, total: Long, unreadable: Long) }

    /**
     * Résultat d'une copie. [sha256] : empreinte de tout le flux (null pour une copie reprise en cours de disque :
     * l'envoi est alors contrôlé partie par partie, FEAT-007b).
     */
    data class Report(
        val index: DvdIndex,
        /** Masque de régions du VMG (octet 0x23 de VIDEO_TS.IFO, bit à 1 = région interdite), identité du disque. */
        val regionMask: Int,
        val sectors: Long,
        val decryptedSectors: Long,
        val unreadable: List<SectorRange>,
        val sha256: String?,
    )

    /**
     * Indexe puis copie [raw] déchiffré avec [keys] dans [out]. [out] n'est pas fermé. [cancelled] est consulté entre
     * deux blocs ([CopyCancelledException]). [startSector] (reprise, FEAT-007b) : la copie écrit à partir de ce secteur
     * (l'index est calculé comme pour une copie entière).
     */
    fun copy(
        raw: ByteSource,
        keys: TitleKeys,
        out: OutputStream,
        progress: Progress = Progress { _, _, _ -> },
        cancelled: () -> Boolean = { false },
        startSector: Long = 0,
        paused: () -> Boolean = { false },
    ): Report {
        val src = DecryptingSource(raw, keys)
        val total = raw.size / SECTOR
        val maxBad = (total * maxUnreadableRatio).toLong()
        val tolerant = Tolerant(src, maxBad, total)
        // l'index lit à travers la même vue tolérante : un IFO illisible → son BUP (DvdIndexer)
        val index = DvdIndexer.index(tolerant)
        val vmg = index.files.firstOrNull { it.name == "VIDEO_TS.IFO" }
        val regionMask = vmg?.let { tolerant.read(it.sector * SECTOR, SECTOR).u8(0x23) } ?: 0xFF
        val before = src.decryptedSectors
        val sha = MessageDigest.getInstance("SHA-256")
        require(startSector in 0..total) { "secteur de reprise hors du disque : $startSector" }
        var s = startSector
        while (s < total) {
            if (cancelled()) throw CopyCancelledException(s)
            if (paused()) throw CopyPausedException(s)
            val n = minOf(chunkSectors.toLong() - s % chunkSectors, total - s).toInt()
            val block = tolerant.read(s * SECTOR, n * SECTOR)
            out.write(block)
            sha.update(block)
            s += n
            progress.update(s, total, tolerant.bad.size.toLong())
        }
        return Report(
            index = index,
            regionMask = regionMask,
            sectors = total,
            decryptedSectors = src.decryptedSectors - before,
            unreadable = ranges(tolerant.bad.toList()),
            sha256 = if (startSector == 0L) sha.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) } else null,
        )
    }

    /**
     * Lecture tolérante : un bloc en échec est relu secteur par secteur, chaque secteur essayé [tries] fois puis rendu
     * en zéros et noté dans [bad] (un secteur noté n'est plus relu). Au-delà de [maxBad], [TooManyUnreadableException].
     */
    private inner class Tolerant(private val src: DecryptingSource, private val maxBad: Long, private val total: Long) : ByteSource {
        val bad = java.util.TreeSet<Long>()
        override val size get() = src.size

        override fun read(position: Long, length: Int): ByteArray {
            val start = position / SECTOR
            val n = ((minOf(size, position + length) - position + SECTOR - 1) / SECTOR).toInt()
            val block = try {
                if (bad.subSet(start, start + n).isEmpty()) src.read(position, n * SECTOR).takeIf { it.size == n * SECTOR } else null
            } catch (e: IOException) { null } ?: sectorBySector(start, n)
            if (bad.size > maxBad) throw TooManyUnreadableException(ranges(bad.toList()), total)
            return block
        }

        private fun sectorBySector(start: Long, n: Int): ByteArray {
            val block = ByteArray(n * SECTOR)
            for (i in 0 until n) {
                val s = start + i
                if (s in bad) continue
                var data: ByteArray? = null
                for (t in 1..tries) {
                    data = try { src.read(s * SECTOR, SECTOR).takeIf { it.size == SECTOR } } catch (e: IOException) { null }
                    if (data != null) break
                }
                if (data != null) data.copyInto(block, i * SECTOR) else bad += s     // sinon : zéros
            }
            return block
        }
    }

    companion object {
        /** Secteurs consécutifs regroupés en plages. */
        fun ranges(sectors: List<Long>): List<SectorRange> {
            val out = mutableListOf<SectorRange>()
            for (s in sectors.sorted()) {
                val last = out.lastOrNull()
                if (last != null && last.sector + last.count == s) out[out.size - 1] = last.copy(count = last.count + 1)
                else out += SectorRange(s, 1)
            }
            return out
        }
    }
}

/** Trop de secteurs illisibles (plus de 1 % du disque par défaut) : copie arrêtée. */
class TooManyUnreadableException(val unreadable: List<SectorRange>, val total: Long) :
    IOException("trop de secteurs illisibles : ${unreadable.sumOf { it.count }} sur $total")

/** Copie annulée par l'utilisateur après [sectors] secteurs. */
class CopyCancelledException(val sectors: Long) : IOException("copie annulée")

/** FEAT-015 : copie mise en pause après [sectors] secteurs (parties déjà envoyées conservées pour reprise). */
class CopyPausedException(val sectors: Long) : IOException("copie mise en pause")
