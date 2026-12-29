package io.github.manadthan.lmplight.core

/**
 * FEAT-030a2 — état du décodeur intégré (bibliothèque native de Light : FFmpeg réduit aux décodeurs `mpeg2video` et `ac3`).
 * [version] = `av_version_info()` (« 9.1 ») si la bibliothèque est chargée, sinon [error] dit pourquoi (S4).
 */
data class IntegratedDecoder(
    val version: String?,
    val error: String?,
    /** Décodeurs présents dans la bibliothèque (`av_codec_iterate`) : « mpeg2video,ac3 » attendus seuls (A4, FEAT-104). */
    val decoders: String? = null,
    val license: String? = null,
) {
    val available: Boolean get() = version != null && error == null
    /** FEAT-104 — décodeur AC-3 présent. */
    val hasAc3: Boolean get() = available && decoders.orEmpty().split(',').contains("ac3")

    companion object {
        const val NAME = "ffmpeg-mpeg2video"
        /** Licence de la configuration épinglée (sans GPL ni nonfree, light/ffmpeg/build.sh). */
        const val LICENSE = "LGPL 2.1"
        fun sources(version: String) = "https://ffmpeg.org/releases/ffmpeg-$version.tar.xz"
    }
}

/** FEAT-030a2 S2 — décodeur vidéo retenu pour un épisode. [log] : la mention `décodeur=…` du journal. */
sealed interface VideoDecoderChoice {
    val log: String
    /** `décodeur=` des lignes `Lecture bilan` (un seul mot). */
    val kind: String

    /** Chemin de FEAT-030a : MediaCodec (`MediaCodecVideoRenderer`, `SurfaceView`). */
    data class MediaCodec(val name: String) : VideoDecoderChoice {
        override val log get() = "décodeur=matériel $name"
        override val kind get() = "matériel"
    }

    /** Décodeur intégré (FFmpeg `mpeg2video`, rendu GL des images YUV). */
    data class Integrated(val version: String) : VideoDecoderChoice {
        override val log get() = "décodeur=intégré ${IntegratedDecoder.NAME} $version"
        override val kind get() = "intégré"
    }

    /** S4 : ni MediaCodec ni bibliothèque utilisable. */
    data class Unavailable(val cause: String) : VideoDecoderChoice {
        val message get() = "Décodeur intégré indisponible ($cause)"
        override val log get() = "décodeur=aucun — $message"
        override val kind get() = "aucun"
    }
}

/**
 * FEAT-030a2 A3 — règle du choix (Q3) : un décodeur `video/mpeg2` MediaCodec existe → lui (le premier dans l'ordre
 * de [DecoderRule.sorted] : matériel d'abord) ; sinon le décodeur intégré ; sinon le message S4. Pas de réglage.
 * FEAT-068 S7 — TV ([tv]) : le décodeur intégré d'abord, seul à donner proportions, désentrelacement et profils d'image.
 */
object VideoDecoderRule {
    fun choose(decoders: List<DecoderInfo>, integrated: IntegratedDecoder, tv: Boolean = false): VideoDecoderChoice {
        if (tv && integrated.available) return VideoDecoderChoice.Integrated(integrated.version!!)
        val mc = DecoderRule.sorted(decoders).firstOrNull { it.mime == "video/mpeg2" }
        return when {
            mc != null -> VideoDecoderChoice.MediaCodec(mc.name)
            integrated.available -> VideoDecoderChoice.Integrated(integrated.version!!)
            else -> VideoDecoderChoice.Unavailable(integrated.error ?: "bibliothèque absente")
        }
    }

    /** Lignes « décodeur intégré » de l'écran « Décodeurs » et de `info.txt` (S2, licence Q6). */
    fun render(decoders: List<DecoderInfo>, integrated: IntegratedDecoder, threads: Int, tv: Boolean = false): String = buildString {
        if (integrated.available) {
            val v = integrated.version!!
            append("décodeur intégré : ").append(IntegratedDecoder.NAME).append(' ').append(v)
                .append(" — disponible (liblmplight.so, ").append(threads).append(" threads")
            integrated.decoders?.let { append(", décodeurs : ").append(it) }
            append(")\n")
            append("licence : FFmpeg ").append(v).append(", ").append(IntegratedDecoder.LICENSE)
                .append(", sources : ").append(IntegratedDecoder.sources(v)).append('\n')
        } else {
            append("décodeur intégré : indisponible (").append(integrated.error ?: "bibliothèque absente").append(")\n")
        }
        val choice = choose(decoders, integrated, tv)
        append("vidéo MPEG-2 : ").append(
            when (choice) {
                is VideoDecoderChoice.MediaCodec -> "MediaCodec ${choice.name}"
                is VideoDecoderChoice.Integrated -> if (tv) "décodeur intégré (TV)" else "décodeur intégré (aucun décodeur video/mpeg2 MediaCodec)"
                is VideoDecoderChoice.Unavailable -> "aucun décodeur — ${choice.message}"
            }).append('\n')
    }
}

/** FEAT-104 — son AC-3 du DVD : décodeur MediaCodec de l'appareil s'il en a un, sinon le décodeur intégré. */
object Ac3Rule {
    fun render(decoders: List<DecoderInfo>, integrated: IntegratedDecoder): String {
        val mc = DecoderRule.sorted(decoders).firstOrNull { it.mime == "audio/ac3" }
        return "son AC-3 : " + when {
            mc != null -> "MediaCodec ${mc.name}"
            integrated.hasAc3 -> "décodeur intégré (aucun décodeur audio/ac3 MediaCodec)"
            else -> "aucun décodeur"
        } + "\n"
    }
}
