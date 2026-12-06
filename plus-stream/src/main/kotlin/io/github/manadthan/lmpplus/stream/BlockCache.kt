package io.github.manadthan.lmpplus.stream

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** FEAT-005 — taille d'un bloc du cache : 1 Mio, aligné sur le début de l'ISO (512 secteurs). */
const val BLOCK = 1 shl 20

/**
 * FEAT-005 — identité d'un ISO dans le cache disque : celle de son index (FEAT-004) quand il existe.
 * Dossier `<discId>-<taille>-<version>` ; un ISO remplacé (autre version de source) a un autre dossier (S5).
 */
object CacheKey {
    /** Dossier du cache de cet ISO, ou null si son identité est inconnue (ni index ni version : pas de disque). */
    fun of(size: Long, sourceVersion: String?, index: DvdIndex?): String? = when {
        index != null -> "${prefix(size, index)}${hash(sourceVersion ?: index.sourceVersion)}"
        sourceVersion != null -> "noindex-$size-${hash(sourceVersion)}"
        else -> null
    }

    /** Début commun aux dossiers des versions successives d'un même disque. */
    fun prefix(size: Long, index: DvdIndex) = "${index.discId}-$size-"

    /** Empreinte courte de la version de source (une ETag peut contenir des caractères interdits dans un nom). */
    private fun hash(v: String?): String = if (v == null) "nover"
    else MessageDigest.getInstance("SHA-256").digest(v.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
}

/**
 * FEAT-005 — cache disque des blocs, borné à [maxBytes] (Q2 : 2 Go), commun à tous les ISO, gardé d'un lancement à
 * l'autre (Q9). Éviction du bloc le moins récemment utilisé, tous ISO confondus (S6) : la taille totale ne dépasse
 * jamais [maxBytes]. Un bloc = un fichier `<dossier de l'ISO>/<n° de bloc>.blk`, écrit d'un coup (fichier temporaire
 * puis renommage) : un arrêt brutal ne laisse pas de bloc tronqué.
 */
class DiskCache(val root: File, val maxBytes: Long = 2_000L * 1024 * 1024) {
    private val lru = LinkedHashMap<File, Long>(64, 0.75f, true)
    var totalBytes = 0L
        private set

    init {
        root.mkdirs()
        val files = root.listFiles().orEmpty().filter { it.isDirectory }.flatMap { d ->
            d.listFiles().orEmpty().toList().also { l -> l.filter { it.name.endsWith(".tmp") }.forEach { it.delete() } }
                .filter { it.name.endsWith(".blk") }
        }
        for (f in files.sortedBy { it.lastModified() }) { lru[f] = f.length(); totalBytes += f.length() }
        evict(0)
    }

    private fun file(dir: String, block: Long) = File(File(root, dir), "%08d.blk".format(block))

    @Synchronized fun contains(dir: String, block: Long) = lru.containsKey(file(dir, block))

    /** Blocs présents pour cet ISO. */
    @Synchronized fun blocks(dir: String): Set<Long> = lru.keys.filter { it.parentFile.name == dir }
        .mapNotNull { it.name.removeSuffix(".blk").toLongOrNull() }.toSet()

    @Synchronized fun get(dir: String, block: Long): ByteArray? {
        val f = file(dir, block)
        if (lru[f] == null) return null                    // accès : le bloc devient le plus récent
        return try {
            f.readBytes().also { f.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) { remove(f); null }
    }

    @Synchronized fun put(dir: String, block: Long, data: ByteArray) {
        val f = file(dir, block)
        if (data.size > maxBytes || lru.containsKey(f)) return
        evict(data.size.toLong())
        try {
            f.parentFile.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeBytes(data)
            if (!tmp.renameTo(f)) { tmp.delete(); return }
            lru[f] = data.size.toLong(); totalBytes += data.size
        } catch (_: IOException) { /* disque plein ou retiré : on garde la lecture, sans cache disque */ }
    }

    /** Supprime les dossiers des autres versions du même disque (préfixe commun, S5). */
    @Synchronized fun dropOtherVersions(prefix: String, keep: String) {
        for (d in root.listFiles().orEmpty()) {
            if (!d.isDirectory || d.name == keep || !d.name.startsWith(prefix)) continue
            d.listFiles().orEmpty().forEach { remove(it) }
            d.delete()
        }
    }

    private fun evict(incoming: Long) {
        val it = lru.entries.iterator()
        while (totalBytes + incoming > maxBytes && it.hasNext()) {
            val (f, len) = it.next()
            it.remove(); totalBytes -= len; f.delete()
        }
    }

    private fun remove(f: File) {
        lru.remove(f)?.let { totalBytes -= it }
        f.delete()
    }
}
