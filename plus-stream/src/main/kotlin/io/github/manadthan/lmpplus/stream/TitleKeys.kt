package io.github.manadthan.lmpplus.stream

import java.io.File

/**
 * FEAT-007a — clés de titre CSS d'un disque, par secteur de début d'ensemble de VOB (celui pour lequel libdvdcss
 * demande une clé : VIDEO_TS.VOB, VTS_nn_0.VOB, VTS_nn_1.VOB). Sur l'appareil, libdvdcss les obtient du lecteur
 * (authentification, sans cassage) quand libVLC ouvre le disque, et les écrit dans son cache (`DVDCSS_CACHE`) : on les
 * relit là ([fromDvdcssCache]). Une clé nulle = ensemble non chiffré. Jamais journalisées.
 */
class TitleKeys(private val keys: Map<Long, ByteArray>) {
    init { require(keys.values.all { it.size == CssDescrambler.KEY_SIZE }) { "clé de titre de taille invalide" } }

    /** Clé de l'ensemble de VOB qui commence au secteur [setStart], ou null si inconnue. */
    fun forSet(setStart: Long): ByteArray? = keys[setStart]

    val size: Int get() = keys.size

    companion object {
        private val KEY = Regex("""^([0-9a-fA-F]{2}):([0-9a-fA-F]{2}):([0-9a-fA-F]{2}):([0-9a-fA-F]{2}):([0-9a-fA-F]{2})""")
        private val NAME = Regex("""^[0-9a-fA-F]{10}$""")

        /** Le dossier de clés d'un disque, au format de libdvdcss 1.6 ([DvdcssCache]) : un fichier par ensemble. */
        fun fromDvdcssDir(dir: File): TitleKeys {
            val map = HashMap<Long, ByteArray>()
            dir.listFiles()?.filter { it.isFile && NAME.matches(it.name) }?.forEach { f ->
                val m = KEY.find(f.readText(Charsets.US_ASCII)) ?: return@forEach
                map[f.name.toLong(16)] = ByteArray(5) { m.groupValues[it + 1].toInt(16).toByte() }
            }
            return TitleKeys(map)
        }

        /**
         * Les clés du disque dont le secteur 16 est [sector16], dans le cache libdvdcss [cacheRoot]. Lu sur un vrai
         * lecteur, le nom du dossier finit par la clé disque (pas par des zéros comme pour un ISO, [DvdcssCache.dirName]) :
         * on cherche donc par le préfixe `<étiquette>-<date+série>-`. Null si aucun dossier.
         */
        fun fromDvdcssCache(cacheRoot: File, sector16: ByteArray): TitleKeys? {
            val prefix = DvdcssCache.dirName(sector16).dropLast(10)
            val dir = cacheRoot.listFiles()?.filter { it.isDirectory && it.name.startsWith(prefix) }
                ?.maxByOrNull { d -> d.listFiles()?.size ?: 0 } ?: return null
            return fromDvdcssDir(dir)
        }
    }
}
