package io.github.manadthan.lmplight

import android.opengl.GLES30
import io.github.manadthan.lmplight.core.Anime4kLevel
import io.github.manadthan.lmplight.core.Anime4kNet

/**
 * FEAT-102 — réseaux d'Anime4K, à appeler sur le fil GL. [prepare] compile un programme par appel, pour ne pas figer la lecture ;
 * [draw] n'est permis qu'une fois le niveau prêt. Textures RGBA16F à la définition du DVD, rendues par [release].
 */
class Anime4kChain(private val load: (String) -> String, private val link: (String) -> Int, private val quad: () -> Unit) {
    private class Pass(val program: Int, val inputs: List<Pair<Int, Int>>, val size: Int, val matrix: Int)
    class Refused(message: String) : Exception(message)

    private val programs = HashMap<Pair<Anime4kNet, Int>, Pass>()
    private val textures = ArrayList<Int>()
    private val buffers = ArrayList<Int>()
    /** Image nettoyée, à la définition du DVD : sortie du premier réseau. */
    private var restored = 0
    private var restoredBuffer = 0
    private var width = 0
    private var height = 0

    /** Contexte GL neuf : tout a disparu avec le précédent. */
    fun forget() { programs.clear(); textures.clear(); buffers.clear(); restored = 0; restoredBuffer = 0; width = 0; height = 0 }

    fun release() {
        if (restored != 0) { textures += restored; buffers += restoredBuffer }
        GLES30.glDeleteFramebuffers(buffers.size, buffers.toIntArray(), 0)
        GLES30.glDeleteTextures(textures.size, textures.toIntArray(), 0)
        textures.clear(); buffers.clear(); restored = 0; restoredBuffer = 0; width = 0; height = 0
    }

    /** Avance d'un programme vers [level] ; vrai quand il est prêt. Lève [Refused] si l'appareil refuse un shader ou une texture. */
    fun prepare(level: Anime4kLevel, from: Int, w: Int, h: Int, twice: Int): Boolean {
        hold(level, w, h)
        for (net in level.nets) for (i in 0 until net.passes) {
            if (net to i in programs) continue
            val text = load(net.path(i))
            val p = link(text)
            if (p == 0) throw Refused("shader ${net.folder}/$i")
            programs[net to i] = Pass(p, net.inputs(text).map { (name, rank) -> GLES30.glGetUniformLocation(p, name) to rank },
                GLES30.glGetUniformLocation(p, "uSourceSize"), GLES30.glGetUniformLocation(p, "uTexMatrix"))
            // Un premier dessin tout de suite : des pilotes ne finissent de compiler qu'à ce moment
            run(net, i, from, if (net == level.nets[0]) restoredBuffer else twice, net != level.nets[0])
            return false
        }
        return true
    }

    /** Dessine [from] ; rend la texture à montrer : l'image nettoyée, ou celle de [twice] ([twiceTex]) au double de la définition. */
    fun draw(level: Anime4kLevel, from: Int, twice: Int, twiceTex: Int): Int {
        var main = from
        level.nets.forEachIndexed { k, net ->
            for (i in 0 until net.passes) run(net, i, main, if (k == 0) restoredBuffer else twice, k > 0)
            main = if (k == 0) restored else twiceTex
        }
        return main
    }

    private fun run(net: Anime4kNet, i: Int, main: Int, out: Int, doubled: Boolean) {
        val pass = programs.getValue(net to i)
        val last = i == net.passes - 1
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, if (last) out else buffers[i])
        GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, COLOR, 0)
        val scale = if (last && doubled) 2 else 1
        GLES30.glViewport(0, 0, width * scale, height * scale)
        GLES30.glUseProgram(pass.program)
        GLES30.glUniformMatrix4fv(pass.matrix, 1, false, IDENTITY, 0)
        GLES30.glUniform2f(pass.size, width.toFloat(), height.toFloat())
        pass.inputs.forEachIndexed { unit, (location, rank) ->
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (rank == Anime4kNet.MAIN) main else textures[rank])
            GLES30.glUniform1i(location, unit)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        quad()
    }

    private fun hold(level: Anime4kLevel, w: Int, h: Int) {
        if (width != w || height != h) release()
        width = w; height = h
        if (restored != 0 && textures.size == level.layers) return
        repeat(8) { GLES30.glGetError() }                                // erreurs d'avant : pas les nôtres
        var ok = true
        fun texture(format: Int): Pair<Int, Int> {
            val t = IntArray(1); val b = IntArray(1)
            GLES30.glGenTextures(1, t, 0); GLES30.glGenFramebuffers(1, b, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, w, h)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, b[0])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, t[0], 0)
            ok = ok && GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
            return t[0] to b[0]
        }
        if (restored == 0) texture(GLES30.GL_RGBA8).let { restored = it.first; restoredBuffer = it.second }
        while (textures.size < level.layers) texture(GLES30.GL_RGBA16F).let { textures += it.first; buffers += it.second }
        while (textures.size > level.layers) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(buffers.removeAt(buffers.size - 1)), 0)
            GLES30.glDeleteTextures(1, intArrayOf(textures.removeAt(textures.size - 1)), 0)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        val error = GLES30.glGetError()
        if (ok && error == GLES30.GL_NO_ERROR) return
        release()
        throw Refused("texture à virgule, erreur GL $error")
    }

    private companion object {
        val COLOR = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0)
        val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
    }
}
