package io.github.manadthan.lmplight.core

import java.util.Locale

/** FEAT-030a S2 — un décodeur MediaCodec de l'appareil (lu par l'appli, décrit ici pour être testé sur JVM). */
data class DecoderInfo(
    val name: String,
    val mime: String,
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    /** `MediaCodecInfo.isHardwareAccelerated` (Android 10+), null avant : la règle [DecoderRule] décide. */
    val hardwareFlag: Boolean? = null,
    val maxChannels: Int? = null,
) {
    val hardware: Boolean get() = hardwareFlag ?: !DecoderRule.isSoftware(name)
}

/**
 * FEAT-030a A3 — matériel ou logiciel d'après le nom (Android 9 n'a pas `isHardwareAccelerated`) : `OMX.google.*`,
 * `c2.android.*` et les noms à composant `sw` (`*.sw.*`, `*.sw`) sont logiciels ; les autres « matériel probable ».
 */
object DecoderRule {
    /** Types suivis par Light : vidéo du DVD, son du DVD (FEAT-030 Q5), pistes FLAC externes. */
    val MIMES = listOf("video/mpeg2", "audio/ac3", "audio/flac")

    private val SW_PART = Regex("""(^|\.)sw(\.|$)""", RegexOption.IGNORE_CASE)

    fun isSoftware(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") || SW_PART.containsMatchIn(n)
    }

    fun kind(d: DecoderInfo): String = when {
        d.hardwareFlag == true -> "matériel"
        d.hardwareFlag == false -> "logiciel"
        d.hardware -> "matériel probable"
        else -> "logiciel"
    }

    /** Ordre d'affichage : par type ([MIMES]), puis matériel d'abord, puis par nom. */
    fun sorted(list: List<DecoderInfo>): List<DecoderInfo> = list.sortedWith(
        compareBy<DecoderInfo>({ MIMES.indexOf(it.mime).let { i -> if (i < 0) MIMES.size else i } }, { it.mime },
            { if (it.hardware) 0 else 1 }, { it.name.lowercase(Locale.ROOT) }))

    /** Texte de l'écran « Décodeurs » et de `info.txt` : un bloc par type, « aucun » s'il n'y en a pas. */
    fun render(list: List<DecoderInfo>): String = buildString {
        val all = sorted(list)
        for (mime in MIMES + all.map { it.mime }.filter { it !in MIMES }.distinct()) {
            val ds = all.filter { it.mime == mime }
            append(mime).append(" :\n")
            if (ds.isEmpty()) append("  aucun décodeur\n")
            for (d in ds) {
                append("  ").append(d.name).append(" — ").append(kind(d))
                if (d.maxWidth != null && d.maxHeight != null) append(" — max ").append(d.maxWidth).append('×').append(d.maxHeight)
                if (d.maxChannels != null) append(" — ").append(d.maxChannels).append(" canaux max")
                append('\n')
            }
        }
    }

    /** S3 : un décodeur `video/mpeg2` existe-t-il ? */
    fun hasMpeg2(list: List<DecoderInfo>) = list.any { it.mime == "video/mpeg2" }
}
