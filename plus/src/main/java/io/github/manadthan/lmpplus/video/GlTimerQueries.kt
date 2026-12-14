package io.github.manadthan.lmpplus.video

import android.opengl.GLES30

/**
 * FEAT-028 : requêtes de temps GPU de `GL_EXT_disjoint_timer_query` sur OpenGL ES 3.0 (les constantes de l'extension
 * sont absentes de [GLES30]). À utiliser sur le thread GL, contexte courant.
 */
class GlTimerQueries : TimerQueries {
    private val tmp = IntArray(1)

    override fun generate(count: Int): IntArray = IntArray(count).also { GLES30.glGenQueries(count, it, 0) }
    override fun begin(id: Int) = GLES30.glBeginQuery(GL_TIME_ELAPSED_EXT, id)
    override fun end() = GLES30.glEndQuery(GL_TIME_ELAPSED_EXT)

    override fun available(id: Int): Boolean {
        tmp[0] = 0
        GLES30.glGetQueryObjectuiv(id, GLES30.GL_QUERY_RESULT_AVAILABLE, tmp, 0)
        return tmp[0] != 0
    }

    /** Résultat 32 bits non signé (ns) : suffisant jusqu'à 4,29 s par passe. */
    override fun resultNs(id: Int): Long {
        GLES30.glGetQueryObjectuiv(id, GLES30.GL_QUERY_RESULT, tmp, 0)
        return tmp[0].toLong() and 0xFFFF_FFFFL
    }

    override fun disjoint(): Boolean {
        tmp[0] = 0
        GLES30.glGetIntegerv(GL_GPU_DISJOINT_EXT, tmp, 0)
        return tmp[0] != 0
    }

    override fun delete(ids: IntArray) = GLES30.glDeleteQueries(ids.size, ids, 0)

    companion object {
        const val EXTENSION = "GL_EXT_disjoint_timer_query"
        const val GL_TIME_ELAPSED_EXT = 0x88BF
        const val GL_GPU_DISJOINT_EXT = 0x8FBB

        fun supported(extensions: String?): Boolean =
            extensions?.split(' ')?.any { it == EXTENSION } == true
    }
}
