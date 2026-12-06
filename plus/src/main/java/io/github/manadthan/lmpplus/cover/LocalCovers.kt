package io.github.manadthan.lmpplus.cover

import java.security.MessageDigest

/**
 * FEAT-002 — jaquettes locales : quelle image d'un dossier choisi par l'utilisateur va avec un DVD. Logique pure
 * (testée sur JVM) ; l'accès au dossier (SAF) est dans [LocalCoverStore].
 *
 * Une image va avec un disque si son nom, sans l'extension, est l'**identifiant du disque** (libdvdread) ou, à
 * défaut, son **étiquette de volume** (ex. `DBZ_VOL_18`) — casse ignorée, extensions [EXTENSIONS]. L'identifiant
 * passe en premier : il départage deux disques de même étiquette (spec Q2).
 */
object LocalCovers {

    /** Extensions acceptées, dans l'ordre de préférence quand plusieurs existent pour le même nom. */
    val EXTENSIONS = listOf("jpg", "jpeg", "png", "webp")

    /** Le nom de fichier, parmi [names], de l'image du disque ; null s'il n'y en a pas. */
    fun match(names: Collection<String>, label: String?, discId: String?): String? {
        val byKey = names.groupBy { name ->
            val dot = name.lastIndexOf('.')
            if (dot <= 0) null
            else (name.substring(0, dot).lowercase() to name.substring(dot + 1).lowercase())
                .takeIf { it.second in EXTENSIONS }
        }
        for (base in listOfNotNull(discId, label).map { it.trim().lowercase() }.filter { it.isNotEmpty() })
            for (ext in EXTENSIONS)
                byKey[base to ext]?.let { return it.first() }
        return null
    }

    /** Le nom à donner à l'image d'un disque (spec Q4) : son étiquette, sinon son identifiant, en `.jpg`. */
    fun expectedName(label: String?, discId: String?): String? =
        (label?.trim()?.takeIf { it.isNotEmpty() } ?: discId?.trim()?.takeIf { it.isNotEmpty() })?.let { "$it.jpg" }

    /**
     * L'image du disque, ou null — jamais d'exception : un dossier qu'on ne peut pas lister ([list] nul ou en
     * erreur) ou une image qu'on ne peut pas charger ([load] nul ou en erreur) sont simplement ignorés (S5, S6).
     */
    fun <T> resolve(list: () -> Collection<String>?, label: String?, discId: String?, load: (String) -> T?): T? {
        val names = runCatching(list).getOrNull() ?: return null
        val name = match(names, label, discId) ?: return null
        return runCatching { load(name) }.getOrNull()
    }

    /** Préfixe des copies en cache de [name] : pour effacer les anciennes. */
    fun cachePrefix(name: String): String = sha1(name.lowercase()).take(16) + "-"

    /** Nom de la copie en cache de [name] : change avec la date et la taille du fichier (remplacement, S4). */
    fun cacheName(name: String, lastModified: Long, size: Long): String =
        cachePrefix(name) + sha1("$lastModified/$size").take(12) + "." + name.substringAfterLast('.').lowercase()

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
