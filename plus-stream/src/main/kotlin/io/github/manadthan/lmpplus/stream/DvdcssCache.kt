package io.github.manadthan.lmpplus.stream

import java.io.File

/**
 * FEAT-004 — remède au balayage CSS (FEAT-003) : lu en flux, libdvdcss ne peut pas interroger un lecteur, suppose
 * le disque chiffré et lit jusqu'à 2 000 secteurs par ensemble de VOB avant de conclure « non chiffré » (+2,5 s en
 * Wi-Fi, +8,2 s en 4G à la 1re ouverture). Il consulte d'abord son cache de clés : pour un ISO déchiffré, y écrire
 * d'avance une clé nulle par ensemble de VOB supprime le balayage. Format (libdvdcss 1.6, `libdvdcss.c`
 * `create_cache_subdir`, `css.c` `dvdcss_title`) :
 *  - dossier `<étiquette>-<date+série>-<clé disque>` : étiquette = secteur 16, octets 40-71, coupée au 1er caractère
 *    ≤ ' ' (signé, comme en C), '/' et '\' remplacés par '-' ; date+série = octets 813-828, ou leurs 8 premiers
 *    octets en hexadécimal s'ils ne sont pas tous des chiffres ; clé disque = 10 zéros (pas de lecteur) ;
 *  - un fichier par ensemble de VOB, nommé par son secteur de début en hexadécimal sur 10 chiffres, contenant
 *    `00:00:00:00:00\r\n`.
 * Seuls les ensembles [CssStatus.CLEAR] sont écrits : pour un état brouillé ou inconnu, libdvdcss fait son travail.
 */
object DvdcssCache {
    private const val NO_DISC_KEY = "0000000000"
    const val CLEAR_KEY = "00:00:00:00:00\r\n"

    /** Nom du dossier de cache libdvdcss d'après le secteur 16 brut. */
    fun dirName(sector16: ByteArray): String {
        val title = StringBuilder()
        for (i in 40 until 72) {
            val c = sector16[i]                     // char signé : ≥ 0x80 est négatif, donc ≤ ' '
            if (c <= ' '.code.toByte()) break
            title.append(if (c == '/'.code.toByte() || c == '\\'.code.toByte()) '-' else c.toInt().toChar())
        }
        val serial = sector16.copyOfRange(813, 829)
        val digits = serial.all { it in '0'.code.toByte()..'9'.code.toByte() }
        val s = if (digits) String(serial, Charsets.US_ASCII)
        else serial.copyOf(8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "$title-$s-$NO_DISC_KEY"
    }

    /** Nom du fichier de clé d'un ensemble de VOB commençant au secteur [sector]. */
    fun keyFile(sector: Long) = "%010x".format(sector)

    /**
     * Écrit dans [cacheRoot] (la valeur de `DVDCSS_CACHE`) les clés nulles des ensembles déchiffrés de [index].
     * Renvoie les fichiers écrits (vide si rien n'est déchiffré : rien n'est créé).
     */
    fun write(index: DvdIndex, cacheRoot: File): List<File> {
        val clear = index.css.filter { it.status == CssStatus.CLEAR }
        if (clear.isEmpty()) return emptyList()
        val dir = File(cacheRoot, index.dvdcssDir)
        dir.mkdirs()
        return clear.map { b -> File(dir, keyFile(b.sector)).also { it.writeText(CLEAR_KEY, Charsets.US_ASCII) } }
    }
}
