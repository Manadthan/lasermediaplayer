package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.FsEntry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * FEAT-040 — instantané disque mis en cache sur disque (`files`, étiquettes, `discId`, octets bruts des IFO déjà lus)
 * indexé par `(isoKey, etag, size)`. Garantit une parité exacte avec `LightDisc.open` en 0 requête réseau.
 */
data class CachedDisc(
    val isoKey: String,
    val etag: String,
    val size: Long,
    val files: Map<String, FsEntry>,
    val isoLabel: String?,
    val udfLabel: String?,
    val discId: String,
    val ifos: Map<String, ByteArray>,
)

/** FEAT-040 — instantané chronologie NAV (`TimedCell`) et en-tête de séquence MPEG-2 d'un épisode. */
data class CachedEpisodeIndex(
    val timeline: EpisodeTimeline,
    val sequence: SequenceInfo?,
)

/**
 * FEAT-040 S1 / S2 / S4 / S5 — cache disque persistant IFO/NAV, versionné (`SCHEMA = 1`) avec contrôle d'intégrité
 * CRC32, invalidation sur changement de `(etag, size)` et purge LRU bornée à [maxBytes] (10 Mo par défaut).
 */
class DiscIndexCache(
    val dir: File,
    val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    fun loadDisc(isoKey: String, etag: String, size: Long): CachedDisc? {
        val f = discFile(isoKey)
        val payload = readVerified(f) ?: return null
        return runCatching {
            val d = DataInputStream(ByteArrayInputStream(payload))
            val key = d.readUTF()
            val et = d.readUTF()
            val sz = d.readLong()
            if (key != isoKey || et != etag || sz != size) {
                f.delete()
                return null
            }
            val isoLabel = if (d.readBoolean()) d.readUTF() else null
            val udfLabel = if (d.readBoolean()) d.readUTF() else null
            val discId = d.readUTF()
            val fileCount = d.readInt()
            val files = LinkedHashMap<String, FsEntry>(fileCount)
            repeat(fileCount) {
                val name = d.readUTF()
                val sector = d.readLong()
                val len = d.readLong()
                files[name] = FsEntry(name, sector, len)
            }
            val ifoCount = d.readInt()
            val ifos = LinkedHashMap<String, ByteArray>(ifoCount)
            repeat(ifoCount) {
                val name = d.readUTF()
                val len = d.readInt()
                val bytes = ByteArray(len)
                d.readFully(bytes)
                ifos[name] = bytes
            }
            f.setLastModified(System.currentTimeMillis())
            CachedDisc(key, et, sz, files, isoLabel, udfLabel, discId, ifos)
        }.onFailure { f.delete() }.getOrNull()
    }

    fun saveDisc(disc: CachedDisc) {
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.writeUTF(disc.isoKey)
        d.writeUTF(disc.etag)
        d.writeLong(disc.size)
        d.writeBoolean(disc.isoLabel != null); if (disc.isoLabel != null) d.writeUTF(disc.isoLabel)
        d.writeBoolean(disc.udfLabel != null); if (disc.udfLabel != null) d.writeUTF(disc.udfLabel)
        d.writeUTF(disc.discId)
        d.writeInt(disc.files.size)
        for (e in disc.files.values) {
            d.writeUTF(e.name); d.writeLong(e.sector); d.writeLong(e.length)
        }
        d.writeInt(disc.ifos.size)
        for ((name, bytes) in disc.ifos) {
            d.writeUTF(name); d.writeInt(bytes.size); d.write(bytes)
        }
        d.flush()
        writeVerified(discFile(disc.isoKey), out.toByteArray())
        evictIfNeeded()
    }

    fun loadTimeline(isoKey: String, etag: String, size: Long, ref: EpisodeRef): CachedEpisodeIndex? {
        val f = episodeFile(isoKey, ref)
        val payload = readVerified(f) ?: return null
        return runCatching {
            val d = DataInputStream(ByteArrayInputStream(payload))
            val key = d.readUTF()
            val et = d.readUTF()
            val sz = d.readLong()
            if (key != isoKey || et != etag || sz != size) {
                f.delete()
                return null
            }
            val count = d.readInt()
            val cells = ArrayList<TimedCell>(count)
            repeat(count) {
                val cell = Cell(d.readLong(), d.readLong(), d.readLong())
                cells += TimedCell(cell, d.readLong(), d.readLong(), d.readLong(), d.readLong())
            }
            val seq = if (d.readBoolean()) {
                val w = d.readInt()
                val h = d.readInt()
                val aspect = d.readInt()
                val fps = d.readInt()
                val prog = d.readBoolean()
                val csdLen = d.readInt()
                val csd = ByteArray(csdLen)
                d.readFully(csd)
                SequenceInfo(w, h, aspect, fps, prog, csd)
            } else null
            f.setLastModified(System.currentTimeMillis())
            CachedEpisodeIndex(EpisodeTimeline(cells), seq)
        }.onFailure { f.delete() }.getOrNull()
    }

    fun saveTimeline(isoKey: String, etag: String, size: Long, ref: EpisodeRef, timeline: EpisodeTimeline, sequence: SequenceInfo?) {
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.writeUTF(isoKey)
        d.writeUTF(etag)
        d.writeLong(size)
        d.writeInt(timeline.cells.size)
        for (tc in timeline.cells) {
            d.writeLong(tc.cell.firstSector)
            d.writeLong(tc.cell.lastVobuStart)
            d.writeLong(tc.cell.lastSector)
            d.writeLong(tc.sPtm)
            d.writeLong(tc.ePtm)
            d.writeLong(tc.outStart)
            d.writeLong(tc.virtualStart)
        }
        d.writeBoolean(sequence != null)
        if (sequence != null) {
            d.writeInt(sequence.width)
            d.writeInt(sequence.height)
            d.writeInt(sequence.aspectCode)
            d.writeInt(sequence.frameRateCode)
            d.writeBoolean(sequence.progressiveSequence)
            d.writeInt(sequence.csd.size)
            d.write(sequence.csd)
        }
        d.flush()
        writeVerified(episodeFile(isoKey, ref), out.toByteArray())
        evictIfNeeded()
    }

    fun totalBytes(): Long = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".idx") }?.sumOf { it.length() } ?: 0L

    fun clear(): Int {
        val files = dir.listFiles()?.filter { it.isFile && (it.name.endsWith(".idx") || it.name.endsWith(".tmp")) }.orEmpty()
        var n = 0
        for (f in files) if (f.delete()) n++
        return n
    }

    private fun discFile(isoKey: String) = File(dir, "disc-${hashKey(isoKey)}.idx")

    private fun episodeFile(isoKey: String, ref: EpisodeRef): File {
        val chPart = ref.chapters?.let { "${it.first}-${it.last}" } ?: "all"
        return File(dir, "ep-${hashKey(isoKey)}-t${ref.title}-c$chPart.idx")
    }

    private fun hashKey(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }

    private fun writeVerified(target: File, payload: ByteArray) {
        dir.mkdirs()
        val crc = CRC32().apply { update(payload) }.value
        val tmp = File(dir, "${target.name}.tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.write(MAGIC)
            out.writeInt(SCHEMA_VERSION)
            out.writeInt(payload.size)
            out.writeLong(crc)
            out.write(payload)
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun readVerified(file: File): ByteArray? {
        if (!file.isFile) return null
        return runCatching {
            DataInputStream(file.inputStream().buffered()).use { inp ->
                val magic = ByteArray(MAGIC.size)
                inp.readFully(magic)
                if (!magic.contentEquals(MAGIC)) return@runCatching null
                val ver = inp.readInt()
                if (ver != SCHEMA_VERSION) return@runCatching null
                val len = inp.readInt()
                if (len < 0 || len > maxBytes.coerceAtLeast(16L shl 20)) return@runCatching null
                val expectedCrc = inp.readLong()
                val payload = ByteArray(len)
                inp.readFully(payload)
                val actualCrc = CRC32().apply { update(payload) }.value
                if (actualCrc != expectedCrc) return@runCatching null
                payload
            }
        }.getOrNull().also { if (it == null) file.delete() }
    }

    private fun evictIfNeeded() {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".idx") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val DEFAULT_MAX_BYTES = 10L shl 20
        private val MAGIC = "LMPIDX".toByteArray(Charsets.US_ASCII)
    }
}
