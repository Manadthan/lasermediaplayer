package io.github.manadthan.lmpplus.video

/**
 * Détection de capacité GPU à partir de la chaîne OpenGL `GL_RENDERER`
 * pour choisir automatiquement entre Anime4K CNN ×2 (RP6 / Adreno 740)
 * et Anime4K léger ×2 (Galaxy Tab S3 / Adreno 530).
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

    /** Résout [UpscaleMode.ANIME4K_AUTO] vers [UpscaleMode.ANIME4K_CNN] ou [UpscaleMode.ANIME4K_FAST]. */
    fun resolveUpscaleMode(requested: UpscaleMode, cnnSupported: Boolean): UpscaleMode = when (requested) {
        UpscaleMode.ANIME4K_AUTO -> if (cnnSupported) UpscaleMode.ANIME4K_CNN else UpscaleMode.ANIME4K_FAST
        else -> requested
    }
}
