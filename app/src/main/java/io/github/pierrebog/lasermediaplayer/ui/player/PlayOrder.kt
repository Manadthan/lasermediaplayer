package io.github.pierrebog.lasermediaplayer.ui.player

import kotlin.random.Random

/**
 * The order the audio screen's tracks play in: the disc's, or drawn at
 * random (shuffle), each track once per round. With [repeat], the list
 * starts again at its end - a new draw when shuffled; without, it ends
 * there. Tracks are numbered from 0, as the playlist numbers them.
 *
 * The round is the order of the tracks: the disc's (0, 1, 2...), or a draw
 * beginning with the track it was drawn from. "Previous" goes back through
 * it, "next" on; a track picked in the list starts a new round from it.
 */
class PlayOrder(private val random: Random = Random.Default) {

    var shuffle = false
        private set

    var repeat = false

    private var size = 0
    private var round = IntArray(0)
    /* The round after this one, drawn as soon as it is asked for - the
     * screen asks whether there is a next track - and kept until reached. */
    private var nextRound: IntArray? = null

    /** A playlist of [size] tracks, [current] playing (-1: none yet). False
     * if it was already that long: nothing changes. */
    fun resize(size: Int, current: Int): Boolean {
        if (size == this.size) return false
        this.size = size
        startFrom(current)
        return true
    }

    /** Shuffle on or off, from [current]: the tracks after it drawn again,
     * or in the disc's order. */
    fun setShuffle(on: Boolean, current: Int) {
        shuffle = on
        startFrom(current)
    }

    /** A new round, from [index]: the track picked in the list, or the first
     * one played. Any track before it in the disc's order plays in the next
     * round only. */
    fun startFrom(index: Int) {
        nextRound = null
        round = if (!shuffle) IntArray(size) { it }
                else {
                    val others = (0 until size).filter { it != index }.shuffled(random)
                    (if (index in 0 until size) listOf(index) + others else others).toIntArray()
                }
    }

    /** The track after [current], or null at the end of the list without
     * [repeat]. */
    fun next(current: Int): Int? {
        if (size == 0) return null
        val pos = round.indexOf(current)
        if (pos < 0) return round.firstOrNull()
        if (pos + 1 < size) return round[pos + 1]
        return if (repeat) upcoming().first() else null
    }

    /** The track before [current] in the round, or null at its start. */
    fun previous(current: Int): Int? {
        val pos = round.indexOf(current)
        return if (pos > 0) round[pos - 1] else null
    }

    /** [current] gave way to [next] (its next()): past the round's end, the
     * next round begins. */
    fun advance(current: Int) {
        if (round.indexOf(current) + 1 >= size && repeat) {
            round = upcoming()
            nextRound = null
        }
    }

    /* The next round: the disc's order again, or a new draw - not starting
     * with the track that ends this one, unless it is the only one. */
    private fun upcoming(): IntArray = nextRound ?: run {
        val draw = if (!shuffle) IntArray(size) { it }
                   else (0 until size).shuffled(random).toIntArray().also { d ->
                       if (d.size > 1 && d[0] == round.lastOrNull()) {
                           d[0] = d[1].also { d[1] = d[0] }
                       }
                   }
        nextRound = draw
        draw
    }
}
