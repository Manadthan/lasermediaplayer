package io.github.manadthan.lmplight.core

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.BitSet

/** FEAT-030c — blocs reçus d'un flux (index de bloc → octets). */
interface BlockStorage : Closeable {
    fun has(block: Long): Boolean
    fun put(block: Long, data: ByteArray)
    /** Copie [length] octets du bloc [block] depuis [offset] ; le bloc doit être présent. */
    fun read(block: Long, offset: Int, out: ByteArray, at: Int, length: Int)
    fun remove(block: Long)
    /** Blocs présents (ordre croissant). */
    fun blocks(): List<Long>
    /** Octets en mémoire vive (0 pour le disque). */
    val memoryBytes: Long
    /** Le stockage peut-il évincer (mémoire) ou garde-t-il tout (disque) ? */
    val evictable: Boolean
    override fun close() {}
}

/** FEAT-030c — blocs en mémoire vive (vidéo : rien de l'ISO sur disque, Q4). */
class RamStorage : BlockStorage {
    private val map = java.util.TreeMap<Long, ByteArray>()
    override var memoryBytes = 0L; private set
    override val evictable get() = true
    override fun has(block: Long) = map.containsKey(block)
    override fun put(block: Long, data: ByteArray) {
        map.put(block, data)?.let { memoryBytes -= it.size }
        memoryBytes += data.size
    }
    override fun read(block: Long, offset: Int, out: ByteArray, at: Int, length: Int) =
        System.arraycopy(map.getValue(block), offset, out, at, length)
    override fun remove(block: Long) { map.remove(block)?.let { memoryBytes -= it.size } }
    override fun blocks(): List<Long> = map.keys.toList()
    override fun close() { map.clear(); memoryBytes = 0 }
}

/**
 * FEAT-030c Q4 — un FLAC dans le cache disque : fichier creux `<clé>.part` + carte des blocs reçus (`<clé>.map`) ;
 * complet → renommé `<clé>.flac` et relu sans réseau aux lectures suivantes. Clé = empreinte de l'ID Drive et de la
 * taille (aucun nom de fichier de l'utilisateur sur disque ni au journal).
 */
class DiskStorage internal constructor(private val cache: FlacDiskCache, val key: String, val size: Long, private val block: Int) : BlockStorage {
    private val blockCount = ((size + block - 1) / block).toInt()
    private val done = File(cache.dir, "$key.flac")
    private val part = File(cache.dir, "$key.part")
    private val mapFile = File(cache.dir, "$key.map")
    private val present = BitSet(blockCount)
    private val fallback = HashMap<Long, ByteArray>()
    private var raf: RandomAccessFile
    private var complete: Boolean
    override val memoryBytes: Long get() = fallback.values.sumOf { it.size.toLong() }
    override val evictable get() = false

    init {
        complete = done.isFile && done.length() == size
        if (complete) {
            present.set(0, blockCount)
            raf = RandomAccessFile(done, "r")
            done.setLastModified(cache.clock())
        } else {
            if (part.isFile && mapFile.isFile && part.length() == size) {
                runCatching { BitSet.valueOf(mapFile.readBytes()) }.getOrNull()?.let { present.or(it) }
            } else { part.delete(); mapFile.delete() }
            raf = RandomAccessFile(part, "rw").apply { setLength(size) }
        }
    }

    /** Lu entièrement depuis le cache (aucune requête). */
    val wasComplete: Boolean = complete

    @Synchronized override fun has(block: Long) =
        block in 0 until blockCount && (present.get(block.toInt()) || fallback.containsKey(block))

    @Synchronized override fun put(block: Long, data: ByteArray) {
        if (complete || has(block)) return
        try {
            raf.seek(block * this.block); raf.write(data)
            present.set(block.toInt())
            if (present.cardinality() == blockCount) finish()
        } catch (_: java.io.IOException) {
            // Repli mémoire si le disque est plein ou indisponible en cours de lecture
            fallback[block] = data.copyOf()
        }
    }

    @Synchronized override fun read(block: Long, offset: Int, out: ByteArray, at: Int, length: Int) {
        fallback[block]?.let {
            System.arraycopy(it, offset, out, at, length)
            return
        }
        raf.seek(block * this.block + offset); raf.readFully(out, at, length)
    }

    override fun remove(block: Long) {}
    @Synchronized override fun blocks(): List<Long> = (0 until blockCount).filter { present.get(it) || fallback.containsKey(it.toLong()) }.map { it.toLong() }

    private fun finish() {
        runCatching { raf.fd.sync() }
        raf.close()
        mapFile.delete()
        if (!part.renameTo(done)) {
            // Garder part exploitable si le renommage échoue : rouvrir raf au lieu de laisser un descripteur fermé
            raf = RandomAccessFile(part, "rw")
            return
        }
        complete = true
        fallback.clear()
        raf = RandomAccessFile(done, "r")
        cache.trim(keep = key)
    }

    @Synchronized override fun close() {
        if (!complete) {
            runCatching { raf.fd.sync() }
            runCatching { raf.close() }
            runCatching {
                val tmp = File(cache.dir, "$key.map.tmp")
                tmp.writeBytes(present.toByteArray())
                if (mapFile.exists()) mapFile.delete()
                if (!tmp.renameTo(mapFile)) tmp.delete()
            }
        } else {
            runCatching { raf.close() }
        }
        fallback.clear()
        cache.trim(keep = key)
    }
}

/**
 * FEAT-030c Q4 — cache disque des FLAC : [maxBytes] (300 Mo) au plus, plus ancien évincé d'abord (LRU sur la date de
 * dernière ouverture). Seul écrit sur le stockage de la tablette (S4).
 */
class FlacDiskCache(val dir: File, private val maxBytes: Long = FluxPolicy.FLAC_DISK_BYTES, internal val clock: () -> Long = System::currentTimeMillis) {
    init { dir.mkdirs() }

    fun open(fileId: String, size: Long, block: Int = FluxPolicy.BLOCK): DiskStorage {
        val key = MessageDigest.getInstance("SHA-256").digest("$fileId:$size".toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
        File(dir, "$key.part").takeIf { it.isFile }?.setLastModified(clock())
        trim(keep = key, reserve = size)
        return DiskStorage(this, key, size, block)
    }

    /** Octets occupés par le cache. */
    fun usedBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    /** Évince les FLAC les plus anciens (sauf [keep]) jusqu'à tenir dans la borne avec [reserve] octets de plus. */
    @Synchronized fun trim(keep: String, reserve: Long = 0) {
        val files = dir.listFiles()?.filter { it.name.endsWith(".flac") || it.name.endsWith(".part") } ?: return
        var used = (dir.listFiles()?.sumOf { it.length() } ?: 0L) + if (files.any { it.name.startsWith(keep) }) 0 else reserve
        for (f in files.filter { !it.name.startsWith(keep) }.sortedBy { it.lastModified() }) {
            if (used <= maxBytes) break
            used -= f.length()
            f.delete()
            File(dir, f.name.substringBeforeLast('.') + ".map").delete()
        }
    }
}
