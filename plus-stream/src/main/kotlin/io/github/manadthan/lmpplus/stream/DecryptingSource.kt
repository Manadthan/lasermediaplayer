package io.github.manadthan.lmpplus.stream


/**
 * FEAT-007a — vue déchiffrée d'un disque chiffré CSS : chaque secteur brouillé d'un VOB est déchiffré avec la clé de
 * son ensemble de VOB ([TitleKeys]), comme le fait libdvdread + libdvdcss pour la lecture ; le reste (systèmes de
 * fichiers, IFO, BUP, secteurs hors VOB) passe tel quel. L'indexeur ([DvdIndexer]) et la copie ([DiscCopier]) lisent
 * le disque à travers cette vue : l'ISO produit et son index sont ceux d'un disque déchiffré.
 *
 * [raw] : le disque secteur par secteur (lecteur, ou image brute dans les tests) ; une IOException de [raw] remonte.
 */
class DecryptingSource(private val raw: ByteSource, private val keys: TitleKeys) : ByteSource {
    override val size: Long get() = raw.size

    /** Un ensemble de VOB : ses secteurs et le secteur de début qui porte sa clé. */
    class VobSet(val name: String, val keyStart: Long, val sectors: LongRange)

    /** Ensembles de VOB du disque, d'après son système de fichiers (lu en clair : jamais brouillé). */
    val vobSets: List<VobSet> = run {
        val r = SectorReader(raw)
        val entries = Udf.videoTs(r) ?: Iso9660.videoTs(r)
            ?: throw NotDvdVideoException("ni UDF ni ISO 9660 avec un dossier VIDEO_TS")
        vobSetsOf(entries)
    }

    /** Secteurs brouillés déchiffrés depuis la création. */
    @Volatile var decryptedSectors: Long = 0L
        private set

    override fun read(position: Long, length: Int): ByteArray {
        require(position % SECTOR == 0L) { "lecture non alignée sur un secteur : $position" }
        val data = raw.read(position, length)
        decryptInPlace(position / SECTOR, data)
        return data
    }

    /** Déchiffre sur place les secteurs complets de [data], dont le premier est [firstSector]. */
    fun decryptInPlace(firstSector: Long, data: ByteArray) {
        var o = 0
        var s = firstSector
        var set: VobSet? = null
        while (o + SECTOR <= data.size) {
            if (CssDescrambler.isScrambled(data, o)) {
                if (set == null || s !in set.sectors) set = setOf(s)
                if (set != null) {
                    val key = keys.forSet(set.keyStart)
                    if (key == null || key.all { it.toInt() == 0 }) throw MissingTitleKeyException(set.name)
                    CssDescrambler.descramble(key, data, o)
                    decryptedSectors++
                }
            }
            o += SECTOR; s++
        }
    }

    private fun setOf(sector: Long): VobSet? = vobSets.firstOrNull { sector in it.sectors }

    override fun close() = raw.close()

    companion object {
        private val TITLE_VOB = Regex("""VTS_(\d\d)_([1-9])\.VOB""")

        /** VIDEO_TS.VOB et VTS_nn_0.VOB : un ensemble chacun ; VTS_nn_1..9.VOB : un ensemble, clé au début de _1. */
        fun vobSetsOf(entries: List<FsEntry>): List<VobSet> {
            val out = mutableListOf<VobSet>()
            fun span(e: FsEntry) = e.sector until e.sector + (e.length + SECTOR - 1) / SECTOR
            for (e in entries) {
                if (e.length <= 0) continue
                if (e.name == "VIDEO_TS.VOB" || Regex("""VTS_\d\d_0\.VOB""").matches(e.name)) out += VobSet(e.name, e.sector, span(e))
            }
            entries.mapNotNull { e -> TITLE_VOB.matchEntire(e.name)?.let { it.groupValues[1] to e } }
                .filter { it.second.length > 0 }
                .groupBy({ it.first }, { it.second })
                .forEach { (_, vobs) ->
                    val sorted = vobs.sortedBy { it.name }
                    val first = sorted.first()
                    val end = sorted.maxOf { it.sector + (it.length + SECTOR - 1) / SECTOR }
                    out += VobSet(first.name, first.sector, first.sector until end)
                }
            return out.sortedBy { it.keyStart }
        }
    }
}

/** Un ensemble de VOB brouillé sans clé de titre (ou avec une clé nulle) : rien n'est produit comme « déchiffré ». */
class MissingTitleKeyException(val vob: String) : RuntimeException("clé CSS introuvable pour $vob")
