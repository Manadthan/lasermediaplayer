package io.github.manadthan.lmpplus.cd

import io.github.manadthan.lmpplus.stream.Base64Compat
import java.security.MessageDigest

/** Une piste audio : numéro sur le disque, premier secteur, nombre de secteurs (2 352 octets, 75 par seconde). */
data class CdTrack(val number: Int, val start: Int, val sectors: Int) {
    val durationMs: Long get() = sectors * 1000L / 75
}

/**
 * FEAT-060 — les pistes **audio** d'un CD, d'après sa table des matières. [dataTracks] : pistes de données laissées de
 * côté (S6, CD mixte). [id] : identifiant MusicBrainz du CD, calculé sur ses pistes audio ; le même pour chaque exemplaire
 * d'un pressage.
 */
data class CdToc(val tracks: List<CdTrack>, val dataTracks: Int) {
    val sectors: Long get() = tracks.sumOf { it.sectors.toLong() }

    val id: String by lazy {
        val end = tracks.last().let { it.start + it.sectors }
        val s = StringBuilder()
        fun hex(v: Int, width: Int) = s.append(Integer.toHexString(v).uppercase(java.util.Locale.ROOT).padStart(width, '0'))
        hex(tracks.first().number, 2); hex(tracks.last().number, 2); hex(end + LEAD_IN, 8)
        val starts = tracks.associate { it.number to it.start + LEAD_IN }
        for (n in 1..99) hex(starts[n] ?: 0, 8)
        Base64Compat.encode(MessageDigest.getInstance("SHA-1").digest(s.toString().toByteArray(Charsets.US_ASCII)))
            .replace('+', '.').replace('/', '_').replace('=', '-')
    }

    companion object {
        private const val LEAD_IN = 150
        /** Entre la fin du son et la session de données d'un « Enhanced CD » : fin de session, début de la suivante, pré-intervalle. */
        private const val SESSION_GAP = 11_400
        private const val LEAD_OUT = 0xAA

        /**
         * [toc] : réponse de READ TOC format 0 (adresses en secteurs) ; [sessions] : format 1 (première piste de la dernière
         * session), ou null si le lecteur ne le dit pas. Null : réponse inutilisable, ou aucune piste audio.
         */
        fun parse(toc: ByteArray, sessions: ByteArray?): CdToc? {
            fun ByteArray.u(i: Int) = this[i].toInt() and 0xFF
            if (toc.size < 4) return null
            val length = minOf(toc.size, ((toc.u(0) shl 8) or toc.u(1)) + 2)
            data class Entry(val number: Int, val data: Boolean, val lba: Int)
            val all = (4..length - 8 step 8).map { o ->
                Entry(toc.u(o + 2), toc.u(o + 1) and 0x04 != 0,
                      (toc.u(o + 4) shl 24) or (toc.u(o + 5) shl 16) or (toc.u(o + 6) shl 8) or toc.u(o + 7))
            }
            val end = all.firstOrNull { it.number == LEAD_OUT }?.lba ?: return null
            val entries = all.filter { it.number in 1..99 }.sortedBy { it.number }
            val lastSession = sessions?.takeIf { it.size >= 12 && it.u(3) > 1 }?.u(6)
            val audio = ArrayList<CdTrack>()
            for ((i, e) in entries.withIndex()) {
                if (e.data) continue
                val next = entries.getOrNull(i + 1)
                var stop = next?.lba ?: end
                if (next != null && next.number == lastSession) stop -= SESSION_GAP
                if (e.lba < 0 || stop <= e.lba) return null
                audio += CdTrack(e.number, e.lba, stop - e.lba)
            }
            return if (audio.isEmpty()) null else CdToc(audio, entries.count { it.data })
        }
    }
}
