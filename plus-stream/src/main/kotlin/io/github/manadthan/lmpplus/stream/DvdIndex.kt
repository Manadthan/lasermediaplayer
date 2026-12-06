package io.github.manadthan.lmpplus.stream

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** État CSS d'un ensemble de VOB, d'après un échantillon ([Css.status]). */
@Serializable
enum class CssStatus {
    @SerialName("clear") CLEAR,
    @SerialName("scrambled") SCRAMBLED,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
enum class FileKind {
    @SerialName("ifo") IFO,
    @SerialName("bup") BUP,
    @SerialName("menu-vob") MENU_VOB,
    @SerialName("title-vob") TITLE_VOB,
    @SerialName("other") OTHER,
}

@Serializable
data class SectorRange(val sector: Long, val count: Long)

@Serializable
data class IndexedFile(val name: String, val sector: Long, val length: Long, val kind: FileKind, val titleSet: Int)

/** Un titre du disque ; [chapters] = secteur absolu de début de chaque chapitre. */
@Serializable
data class IndexedTitle(val number: Int, val titleSet: Int, val vtsTitle: Int, val chapters: List<Long>)

/** Début d'un ensemble de VOB (VIDEO_TS.VOB, VTS_nn_0.VOB, VTS_nn_1.VOB) : la clé CSS que cherche libdvdcss. */
@Serializable
data class CssBlock(val sector: Long, val status: CssStatus)

/**
 * FEAT-004 — index d'un ISO de DVD-Video, format JSON versionné ([VERSION]).
 *
 * @param size taille de l'ISO (octets) ; avec [sourceVersion] (ETag S3, `md5Checksum`/`headRevisionId` Drive),
 *             détecte un ISO remplacé ([matches]).
 * @param discId identité du disque = `DVDDiscID` de libdvdread (MD5 des IFO), la même que `DiscInfo.discId` du
 *               disque physique aux IFO identiques.
 * @param volumeId étiquette ISO 9660 (secteur 16), [udfVolumeId] celle de l'UDF.
 * @param dvdcssDir dossier de cache de libdvdcss pour ce disque lu en flux ([DvdcssCache]).
 * @param head plages à lire d'abord pour afficher le menu (IFO, début des VOB) : FEAT-005 les précharge.
 */
@Serializable
data class DvdIndex(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val size: Long,
    val sourceVersion: String? = null,
    val discId: String,
    val volumeId: String,
    val udfVolumeId: String? = null,
    val dvdcssDir: String,
    val files: List<IndexedFile>,
    val titles: List<IndexedTitle>,
    val css: List<CssBlock>,
    val head: List<SectorRange>,
) {
    /** L'index vaut-il encore pour l'ISO de cette taille et de cette version (S4) ? */
    fun matches(size: Long, sourceVersion: String?): Boolean =
        size == this.size && (sourceVersion == null || this.sourceVersion == null || sourceVersion == this.sourceVersion)

    /**
     * FEAT-005 — le strict nécessaire au 1er menu, demandé avant tout le reste à l'ouverture : du début du disque à la
     * fin de VIDEO_TS.IFO (système de fichiers, IFO du VMG), chaque VTS_nn_0.IFO, et les [MENU_START] premiers secteurs
     * de chaque VOB de menu (la 1re image du menu).
     */
    fun menuCritical(): List<SectorRange> {
        val r = mutableListOf<SectorRange>()
        for (f in files) {
            val n = (f.length + SECTOR - 1) / SECTOR
            when {
                f.name == "VIDEO_TS.IFO" -> r += SectorRange(0, f.sector + n)
                f.kind == FileKind.IFO -> r += SectorRange(f.sector, n)
                f.kind == FileKind.MENU_VOB -> r += SectorRange(f.sector, minOf(n, MENU_START))
            }
        }
        return SectorReader.coalesce(r.filter { it.count > 0 }, 0)
    }

    /** FEAT-005 — blocs de [BLOCK] octets occupés par les VOB de titres (lecture continue après un saut). */
    fun titleBlocks(): List<LongRange> = files.filter { it.kind == FileKind.TITLE_VOB && it.length > 0 }
        .map { (it.sector * SECTOR) / BLOCK..(it.sector * SECTOR + it.length - 1) / BLOCK }

    /**
     * FEAT-005b — blocs à précharger pour qu'un saut de chapitre (ou le démarrage d'un titre) trouve ses premiers
     * octets en cache : le bloc de chaque début distinct de chapitre, titres dans l'ordre, plus le bloc suivant quand
     * il reste moins de [CHAPTER_MIN_AFTER] octets après le début ; au plus [maxBlocks] (S2 : 32 Mo).
     */
    fun chapterBlocks(maxBlocks: Int = CHAPTER_BUDGET_BLOCKS): List<Long> {
        val last = (size - 1) / BLOCK
        val out = LinkedHashSet<Long>()
        val starts = titles.sortedBy { it.number }.flatMap { it.chapters }.distinct()
        for (s in starts) {
            val pos = s * SECTOR
            if (pos >= size) continue
            out += pos / BLOCK
            if (BLOCK - pos % BLOCK < CHAPTER_MIN_AFTER && pos / BLOCK < last) out += pos / BLOCK + 1
        }
        return out.take(maxBlocks)
    }

    /** Tous les ensembles de VOB sont-ils déchiffrés ? */
    val decrypted: Boolean get() = css.isNotEmpty() && css.all { it.status == CssStatus.CLEAR }

    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        const val FORMAT = "dbz-dvd-index"
        const val VERSION = 1
        /** Secteurs du début d'un VOB de menu jugés nécessaires à sa 1re image (256 Kio). */
        const val MENU_START = 128L
        /** FEAT-005b S2 : budget du préchargement des débuts de chapitres (blocs de 1 Mio). */
        const val CHAPTER_BUDGET_BLOCKS = 32
        /** Octets voulus après un début de chapitre (1re image du chapitre) avant d'ajouter le bloc suivant. */
        const val CHAPTER_MIN_AFTER = 256 * 1024
        private val json = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

        /** Relit un index ; refuse un autre format ou une autre version ([IndexFormatException]). */
        fun fromJson(text: String): DvdIndex {
            val obj = try { json.parseToJsonElement(text).jsonObject } catch (e: Exception) {
                throw IndexFormatException("index illisible : ${e.message}")
            }
            val format = obj["format"]?.jsonPrimitive?.content
            val version = obj["version"]?.jsonPrimitive?.intOrNull
            if (format != FORMAT) throw IndexFormatException("format inconnu : $format")
            if (version != VERSION) throw IndexFormatException("version $version non prise en charge (attendue $VERSION)")
            return try { json.decodeFromJsonElement(serializer(), obj) } catch (e: Exception) {
                throw IndexFormatException("index incomplet : ${e.message}")
            }
        }
    }
}

class IndexFormatException(message: String) : Exception(message)

/** L'image n'est pas un DVD-Video lisible (S6). */
class NotDvdVideoException(message: String) : Exception(message)
