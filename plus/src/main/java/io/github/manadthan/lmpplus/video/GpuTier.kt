package io.github.manadthan.lmpplus.video

/**
 * Détection de capacité GPU à partir de la chaîne OpenGL `GL_RENDERER` pour choisir la chaîne Anime4K du mode Auto :
 * Restore CNN + CNN ×2 (FEAT-022) sur tout GPU qui peut l'essayer (Adreno 5xx+, Mali-G récents…), Anime4K léger ×2
 * sinon. La cadence réelle est ensuite surveillée par [Anime4kGovernor] (repli CNN ×2 puis léger).
 *
 * Pur Kotlin (sans dépendance Android) pour être testable sur JVM.
 */
object GpuTier {

    private val ADRENO_REGEX = Regex("""adreno\D*(\d{3,4})""", RegexOption.IGNORE_CASE)
    private val MALI_G_REGEX = Regex("""mali-g(\d{2,3})""", RegexOption.IGNORE_CASE)

    /**
     * Retourne `true` si le GPU est suffisamment puissant pour exécuter le réseau
     * Anime4K v3.2 CNN ×2 (M) (9 passes FBO RGBA16F) en temps réel sans perte de fluidité.
     */
    fun supportsAnime4kCnn(glRenderer: String?): Boolean {
        val r = glRenderer?.trim().orEmpty()
        if (r.isEmpty()) return false

        // Qualcomm Adreno : 7xx+ (ex. Adreno 740 sur Retroid Pocket 6) OK ; 5xx/6xx (ex. Adreno 530 Tab S3) -> léger
        ADRENO_REGEX.find(r)?.let { m ->
            val model = m.groupValues[1].toIntOrNull() ?: return false
            return model >= 700
        }

        // ARM Immortalis (haut de gamme récent)
        if (r.contains("immortalis", ignoreCase = true)) return true

        // ARM Mali-G : G710 / G715 / G720 / G615+ (3 chiffres >= 615) OK ; anciens Mali-G7x / G5x -> léger
        MALI_G_REGEX.find(r)?.let { m ->
            val model = m.groupValues[1].toIntOrNull() ?: return false
            return model >= 615
        }

        // Samsung Xclipse (RDNA), NVIDIA Tegra/GeForce, AMD Radeon, Apple GPU
        if (r.contains("xclipse", ignoreCase = true) ||
            r.contains("nvidia", ignoreCase = true) ||
            r.contains("radeon", ignoreCase = true) ||
            r.contains("apple", ignoreCase = true)
        ) {
            return true
        }

        // Par défaut (PowerVR, Mali-T, SwiftShader, llvmpipe, inconnu) : mode léger sûr
        return false
    }

    /**
     * FEAT-022 : vrai si le GPU peut **essayer** la chaîne Restore CNN + CNN ×2 (FBO RGBA16F, ~1,6 GFLOP par image
     * 720×480) : tous les GPU du CNN, plus Adreno 5xx/6xx (ex. Adreno 530 de la Galaxy Tab S3). La cadence est vérifiée
     * à l'exécution par [Anime4kGovernor], qui redescend vers CNN ×2 puis léger si le GPU ne suit pas.
     */
    fun supportsAnime4kRestore(glRenderer: String?): Boolean {
        if (supportsAnime4kCnn(glRenderer)) return true
        val r = glRenderer?.trim().orEmpty()
        ADRENO_REGEX.find(r)?.let { m -> return (m.groupValues[1].toIntOrNull() ?: 0) >= 500 }
        return false
    }

    /** Chaîne Anime4K de départ pour un mode d'upscaling (null si le mode n'est pas Anime4K). */
    fun initialChain(requested: UpscaleMode, glRenderer: String?): Anime4kChain? = when (requested) {
        // FEAT-025 : Restore+CNN ×2 seulement si le GPU tient le CNN ; Adreno 5xx/6xx (Tab S3 : Restore seul 36-45 ms,
        // mesuré) et GPU inconnus partent du léger
        UpscaleMode.ANIME4K_AUTO -> when {
            supportsAnime4kCnn(glRenderer) -> Anime4kChain.RESTORE_CNN
            else -> Anime4kChain.LIGHT
        }
        UpscaleMode.ANIME4K_RESTORE_CNN -> Anime4kChain.RESTORE_CNN
        UpscaleMode.ANIME4K_CNN -> Anime4kChain.CNN
        UpscaleMode.ANIME4K_FAST -> Anime4kChain.LIGHT
        else -> null
    }
}
