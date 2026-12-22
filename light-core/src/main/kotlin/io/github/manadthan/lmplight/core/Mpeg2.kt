package io.github.manadthan.lmplight.core

/** FEAT-030a — en-tête de séquence MPEG-2 : de quoi décrire le flux à MediaCodec (`csd-0` = [csd]). */
data class SequenceInfo(
    val width: Int,
    val height: Int,
    val aspectCode: Int,
    val frameRateCode: Int,
    val progressiveSequence: Boolean,
    val csd: ByteArray,
) {
    /** Durée d'une image en 90 kHz (3003 à 29,97 i/s, 3600 à 25, 3753,75 à 23,976). */
    val framePeriod: Double get() = FRAME_PERIODS.getOrElse(frameRateCode) { 3003.0 }

    /** Rapport largeur / hauteur d'affichage (4:3, 16:9…), ou null s'il est « carré » ou inconnu. */
    val displayAspect: Double? get() = when (aspectCode) { 2 -> 4.0 / 3; 3 -> 16.0 / 9; 4 -> 2.21; else -> null }

    override fun equals(other: Any?) = other is SequenceInfo && width == other.width && height == other.height &&
        aspectCode == other.aspectCode && frameRateCode == other.frameRateCode && csd.contentEquals(other.csd)
    override fun hashCode() = (width * 31 + height) * 31 + csd.contentHashCode()

    companion object {
        private val FRAME_PERIODS = doubleArrayOf(3003.0, 3753.75, 3750.0, 3600.0, 3003.0, 3000.0, 1800.0, 1501.5, 1500.0)
    }
}

/**
 * Une image (unité d'accès) MPEG-2 dans l'ordre de décodage : ses octets (en-têtes de séquence / GOP compris), son
 * PTS recalé sur l'épisode (90 kHz) et les drapeaux de l'extension de codage d'image.
 */
class VideoFrame(
    val data: ByteArray,
    val pts: Long,
    /** Pas de PTS dans le flux pour cette image : déduit de la précédente. */
    val ptsInferred: Boolean,
    /** 1 = I, 2 = P, 3 = B. */
    val type: Int,
    val temporalReference: Int,
    /** 3 = image, 1 / 2 = champ (haut / bas). */
    val pictureStructure: Int,
    val progressiveFrame: Boolean,
    /** Trame haute affichée la première. Deux images de champ : la 1re est la haute (le drapeau du flux y vaut toujours 0). */
    val topFieldFirst: Boolean,
    val repeatFirstField: Boolean,
    /** Index de la cellule de l'épisode d'où vient l'image. */
    val cell: Int,
    /** Durée d'affichage en 90 kHz (2 ou 3 trames selon RFF). */
    val duration: Double,
) {
    val key: Boolean get() = type == 1
}

interface VideoSink {
    fun onSequence(info: SequenceInfo) {}
    fun onFrame(frame: VideoFrame)
}

/**
 * FEAT-030a — découpe un flux élémentaire MPEG-2 vidéo en images (une image = de l'en-tête de séquence / GOP / image
 * jusqu'au suivant) et lit les drapeaux `progressive_frame`, `top_field_first`, `repeat_first_field`. Le PTS d'un
 * paquet PES va à la 1re image (unité d'accès) qui **commence** dans ce paquet (ISO 13818-1) ; sur DVD seule l'image I d'un GOP en a
 * un : les autres sont placées dans l'ordre d'affichage du GOP (`temporal_reference`, 2 ou 3 trames selon RFF). Les
 * images sont donc rendues GOP par GOP. Deux champs d'une même image forment une seule unité.
 */
class Mpeg2EsParser(private val sink: VideoSink) {
    private var buf = ByteArray(512 * 1024)
    private var len = 0
    /** Position absolue (octets du flux élémentaire) de buf[0]. */
    private var base = 0L
    private var scan = 0

    /** Début de chaque paquet PES (position absolue), son PTS (-1 sans) et s'il a déjà servi. */
    private class PesStart(val at: Long, val pts: Long, val cell: Int) { var used = false }
    private val pes = ArrayDeque<PesStart>()

    private var synced = false
    private var seqAt = -1
    private var seq: SequenceInfo? = null
    private var progressiveSequence = false
    private var seqW = 0; private var seqH = 0; private var seqAspect = 0; private var seqFrc = 0

    // image en cours
    private var picAt = -1
    private var picPts = -1L
    private var picCell = 0
    private var picType = 0
    private var picTr = 0
    private var picStruct = 3
    private var picFields = 0
    private var picTff = false
    private var picRff = false
    private var picProg = false

    private var gopAfterSeq = false

    var frames = 0L; private set
    /** Images sans PTS dans le flux, placées d'après leur GOP (normal sur DVD : un PTS par GOP). */
    var inferredPts = 0L; private set
    /** Images d'un GOP sans aucun PTS, placées à la suite du GOP précédent. */
    var unanchored = 0L; private set

    /** Octets du paquet PES vidéo [data][off, off+n), de PTS [pts] (déjà recalé) ou null. */
    fun feed(data: ByteArray, off: Int, n: Int, pts: Long?, cell: Int) {
        pes.addLast(PesStart(base + len, pts ?: -1, cell))
        ensure(len + n)
        System.arraycopy(data, off, buf, len, n)
        len += n
        parse()
    }

    /** Fin du flux : la dernière image est rendue. */
    fun flush() {
        if (picAt >= 0) emit(len)
        flushGroup()
    }

    /** Après un saut : tout est oublié jusqu'au prochain en-tête de séquence. */
    fun resync() {
        len = 0; scan = 0; base = 0; pes.clear()
        synced = false; seqAt = -1; picAt = -1
        group.clear(); groupEnd = Double.NaN
    }

    private fun ensure(n: Int) {
        if (n > buf.size) buf = buf.copyOf(maxOf(n, buf.size * 2))
    }

    private fun parse() {
        while (true) {
            var p = scan
            while (p + 3 < len && !(buf[p].toInt() == 0 && buf[p + 1].toInt() == 0 && buf[p + 2].toInt() == 1)) p++
            if (p + 3 >= len) { scan = maxOf(scan, len - 3).coerceAtLeast(0); trimUnsynced(); return }
            val code = buf[p + 3].toInt() and 0xFF
            val need = when (code) { 0x00 -> 6; 0xB3 -> 8; 0xB5 -> 9; else -> 4 }
            if (p + need > len) { scan = p; return }
            p = handle(p, code)
            scan = p + 4
        }
    }

    /** Hors synchro, rien avant le dernier code examiné n'est utile. */
    private fun trimUnsynced() {
        if (!synced && scan > 0) shift(scan)
    }

    private fun shift(n: Int) {
        System.arraycopy(buf, n, buf, 0, len - n)
        len -= n; base += n; scan -= n
        if (seqAt >= 0) seqAt -= n
        if (picAt >= 0) picAt -= n
        while (pes.size > 1 && pes[1].at <= base) pes.removeFirst()
    }

    /** Traite le code de début en [p] ; renvoie sa position (décalée si une image a été rendue avant lui). */
    private fun handle(p0: Int, code: Int): Int {
        var p = p0
        if (!synced) {
            if (code != 0xB3) return p
            shift(p); p = 0; synced = true
        }
        // nouvelle unité d'accès ? (sauf 2e champ d'une image en champs)
        val secondField = code == 0x00 && picAt >= 0 && picStruct != 3 && picFields == 1
        if (picAt >= 0 && (code == 0xB3 || code == 0xB8 || code == 0x00) && !secondField) {
            emit(p)
            shift(p); p = 0
        }
        if (code == 0xB3 || (code == 0xB8 && !gopAfterSeq)) flushGroup()   // un nouveau GOP commence
        gopAfterSeq = code == 0xB3 || (gopAfterSeq && code == 0xB5)
        when (code) {
            0xB3 -> {
                seqAt = p
                seqW = (u(p + 4) shl 4) or (u(p + 5) shr 4)
                seqH = ((u(p + 5) and 0xF) shl 8) or u(p + 6)
                seqAspect = u(p + 7) shr 4
                seqFrc = u(p + 7) and 0xF
            }
            0xB5 -> when (u(p + 4) shr 4) {
                1 -> progressiveSequence = u(p + 5) shr 3 and 1 == 1
                8 -> if (picAt >= 0) {
                    if (picFields <= 1) {
                        picStruct = u(p + 6) and 3
                        picTff = u(p + 7) shr 7 and 1 == 1
                        picRff = u(p + 7) shr 1 and 1 == 1
                        picProg = u(p + 8) shr 7 and 1 == 1
                    }
                }
            }
            0xB8 -> captureSequence(p)
            0x00 -> {
                captureSequence(p)
                if (secondField) { picFields = 2; return p }
                if (seq == null) { synced = false; return p }   // image sans séquence connue : attendre la suivante
                if (picAt < 0) picAt = 0
                picTr = (u(p + 4) shl 2) or (u(p + 5) shr 6)
                picType = u(p + 5) shr 3 and 7
                picStruct = 3; picFields = 1; picTff = false; picRff = false; picProg = false
                // l'unité d'accès commence en buf[0] (en-tête de séquence, GOP ou image) : le PTS est celui du paquet
                // PES où elle commence, s'il n'a pas déjà servi (ISO 13818-1 § 2.4.3.7)
                val owner = pes.lastOrNull { it.at <= base }
                picCell = owner?.cell ?: 0
                picPts = if (owner != null && owner.pts >= 0 && !owner.used) { owner.used = true; owner.pts } else -1
            }
        }
        return p
    }

    private fun captureSequence(p: Int) {
        if (seqAt < 0) return
        val info = SequenceInfo(seqW, seqH, seqAspect, seqFrc, progressiveSequence, buf.copyOfRange(seqAt, p))
        seqAt = -1
        if (info != seq) { seq = info; sink.onSequence(info) }
    }

    /** Images du GOP en cours (ordre de décodage), en attente de leurs PTS. */
    private class Pending(val data: ByteArray, val pts: Long, val type: Int, val tr: Int, val struct: Int, val prog: Boolean,
                          val tff: Boolean, val rff: Boolean, val cell: Int, val duration: Double)
    private val group = ArrayList<Pending>()
    /** Fin d'affichage du GOP précédent (repli d'un GOP sans aucun PTS). */
    private var groupEnd = Double.NaN

    private fun emit(end: Int) {
        val s = seq ?: return
        val fields = if (picStruct != 3) 2 else if (picRff) 3 else 2
        val topFirst = if (picStruct == 3) picTff else picStruct == 1
        group += Pending(buf.copyOfRange(0, end), picPts, picType, picTr, picStruct, picProg, topFirst, picRff, picCell,
            fields * s.framePeriod / 2)
        picAt = -1
    }

    /**
     * Le GOP est complet : chaque image est placée dans l'ordre d'affichage (`temporal_reference`, durées selon RFF)
     * à partir de l'image dont le PTS est connu (en général l'image I), puis rendue dans l'ordre de décodage.
     */
    private fun flushGroup() {
        if (group.isEmpty()) return
        val display = group.indices.sortedBy { group[it].tr }
        val pos = DoubleArray(group.size)
        var t = 0.0
        for (i in display) { pos[i] = t; t += group[i].duration }
        val anchor = group.indices.firstOrNull { group[it].pts >= 0 }
        val start = when {
            anchor != null -> group[anchor].pts - pos[anchor]
            !groupEnd.isNaN() -> groupEnd
            else -> 0.0
        }
        if (anchor == null) unanchored += group.size
        for ((i, f) in group.withIndex()) {
            val pts = if (f.pts >= 0) f.pts else Math.round(start + pos[i])
            if (f.pts < 0) inferredPts++
            frames++
            sink.onFrame(VideoFrame(f.data, pts, f.pts < 0, f.type, f.tr, f.struct, f.prog, f.tff, f.rff, f.cell, f.duration))
        }
        groupEnd = start + t
        group.clear()
    }

    private fun u(i: Int) = buf[i].toInt() and 0xFF
}

/** FEAT-035 — sortie des paquets audio multiplexés dans le VOB (AC-3, MP2, LPCM) avec PTS 90 kHz recalé par cellule. */
fun interface AudioSink {
    fun onAudio(streamId: Int, codec: DvdAudioCodec, pts90k: Long, data: ByteArray, offset: Int, length: Int)
}

/** FEAT-037 — sortie des paquets SPU (VOBSUB `0xBD`, sous-flux `0x20..0x3F`) avec PTS 90 kHz recalé par cellule. */
fun interface SpuSink {
    fun onSpu(streamId: Int, pts90k: Long, data: ByteArray, offset: Int, length: Int)
}

/**
 * FEAT-030a / FEAT-035 / FEAT-037 — démuxeur des secteurs d'un épisode ou titre (flux virtuel de [EpisodeTimeline]) :
 * packs de 2048 octets, paquets PES vidéo `0xE0`, pistes audio DVD (`audioSink`) et sous-titres VOBSUB (`spuSink`,
 * `0xBD/0x20..0x3F`), PTS recalés par cellule. Après [resync] (saut), repart au pack NAV suivant.
 */
class VobDemuxer(
    private val timeline: EpisodeTimeline,
    sink: VideoSink,
    private val audioSink: AudioSink? = null,
    private val spuSink: SpuSink? = null,
) {
    private val es = Mpeg2EsParser(sink)
    private var waitNav = false
    private val lastAudioPts = HashMap<Int, Long>()
    private val lastSpuPts = HashMap<Int, Long>()

    var packs = 0L; private set
    var badPacks = 0L; private set
    var scrambledPackets = 0L; private set
    var videoBytes = 0L; private set
    var audioBytes = 0L; private set
    val frames get() = es.frames
    val inferredPts get() = es.inferredPts
    val unanchored get() = es.unanchored

    /** Le secteur virtuel [v], lu dans [b] à partir de [off]. */
    fun feed(v: Long, b: ByteArray, off: Int = 0) {
        packs++
        if (!Nav.startCode(b, off, 0xBA) || b.u8(off + 4) and 0xC0 != 0x40) { badPacks++; return }
        val end = off + SECTOR
        var o = off + 14 + (b.u8(off + 13) and 7)
        if (waitNav) {
            if (!Nav.startCode(b, o, 0xBB)) return
            waitNav = false
        }
        val ci = timeline.cellAt(v)
        val offset = timeline.cells[ci].offset
        if (Nav.startCode(b, o, 0xBB)) timeline.learn(v, b, off)              // FEAT-050 : repère exact pour les sauts
        while (o + 6 <= end && b[o].toInt() == 0 && b[o + 1].toInt() == 0 && b[o + 2].toInt() == 1) {
            val id = b.u8(o + 3)
            val plen = b.be16(o + 4)
            val next = o + 6 + plen
            if (next > end) break
            if (id == 0xE0) {
                if (b.u8(o + 6) and 0x30 != 0) scrambledPackets++
                val flags = b.u8(o + 7)
                val hlen = b.u8(o + 8)
                val payload = o + 9 + hlen
                val pts = if (flags and 0x80 != 0) readPts(b, o + 9) + offset else null
                if (payload < next) {
                    videoBytes += next - payload
                    es.feed(b, payload, next - payload, pts, ci)
                }
            } else if ((audioSink != null || spuSink != null) && (id == 0xBD || id in 0xC0..0xC7)) {
                val flags = b.u8(o + 7)
                val hlen = b.u8(o + 8)
                val payload = o + 9 + hlen
                val rawPts = if (flags and 0x80 != 0 && o + 14 <= next) readPts(b, o + 9) + offset else null
                if (id == 0xBD && payload < next) {
                    val sub = b.u8(payload)
                    if (spuSink != null && sub in 0x20..0x3F && payload + 1 < next) {
                        val pts = rawPts ?: lastSpuPts[sub] ?: offset
                        lastSpuPts[sub] = pts
                        spuSink.onSpu(sub, pts, b, payload + 1, next - (payload + 1))
                    } else if (audioSink != null) {
                        val (codec, skip) = when (sub) {
                            in 0x80..0x87 -> DvdAudioCodec.AC3 to 4
                            in 0xA0..0xA7 -> DvdAudioCodec.LPCM to 7
                            else -> null to 0
                        }
                        if (codec != null && payload + skip < next) {
                            val pts = rawPts ?: lastAudioPts[sub] ?: offset
                            lastAudioPts[sub] = pts
                            val len = next - (payload + skip)
                            audioBytes += len
                            audioSink.onAudio(sub, codec, pts, b, payload + skip, len)
                        }
                    }
                } else if (audioSink != null && id in 0xC0..0xC7 && payload < next) {
                    val pts = rawPts ?: lastAudioPts[id] ?: offset
                    lastAudioPts[id] = pts
                    val len = next - payload
                    audioBytes += len
                    audioSink.onAudio(id, DvdAudioCodec.MP2, pts, b, payload, len)
                }
            }
            o = next
        }
    }

    fun flush() = es.flush()

    fun resync() { es.resync(); lastAudioPts.clear(); lastSpuPts.clear(); waitNav = true }

    companion object {
        fun readPts(b: ByteArray, o: Int): Long =
            ((b.u8(o).toLong() shr 1) and 7 shl 30) or (b.u8(o + 1).toLong() shl 22) or
                ((b.u8(o + 2).toLong() shr 1) shl 15) or (b.u8(o + 3).toLong() shl 7) or (b.u8(o + 4).toLong() shr 1)
    }
}

/**
 * FEAT-030a — lit un épisode entier depuis [source] (ISO) et le démuxe : la suite des cellules, par lectures de
 * [chunkSectors] secteurs au plus, sans déborder des cellules. Sert aux tests JVM et à l'outil du labo.
 */
fun demuxEpisode(source: io.github.manadthan.lmpplus.stream.ByteSource, timeline: EpisodeTimeline, sink: VideoSink,
                 chunkSectors: Int = 512): VobDemuxer {
    val d = VobDemuxer(timeline, sink)
    var v = 0L
    for ((start, count) in timeline.runsFrom(0)) {
        var done = 0L
        while (done < count) {
            val n = minOf(chunkSectors.toLong(), count - done).toInt()
            val b = source.read((start + done) * SECTOR, n * SECTOR)
            if (b.size != n * SECTOR) throw java.io.IOException("lecture courte au secteur ${start + done}")
            for (i in 0 until n) d.feed(v + i, b, i * SECTOR)
            v += n; done += n
        }
    }
    d.flush()
    return d
}
