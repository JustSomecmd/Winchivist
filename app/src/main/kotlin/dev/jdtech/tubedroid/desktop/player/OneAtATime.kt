package dev.jdtech.tubedroid.desktop.player

/**
 * One thing plays at a time. Whatever starts, a video in any tab or the audio player, pauses what
 * played before it, with [pause]. Everything that plays says so as often as it notices it does, so
 * it doesn't matter how it came to play: its own button, a key of mpv's, the keyboard's Play key.
 */
internal class OneAtATime<T : Any>(private val pause: (T) -> Unit) {
    private val known = LinkedHashSet<T>()
    private var playing: T? = null

    /** [one] plays. The first time after another did, the others are paused. */
    @Synchronized
    fun plays(one: T) {
        known.add(one)
        if (playing === one) return
        playing = one
        known.filter { it !== one }.forEach(pause)
    }

    /** [one] is closed, and has nothing left to pause. */
    @Synchronized
    fun gone(one: T) {
        known.remove(one)
        if (playing === one) playing = null
    }
}

/** The players of the window: every tab's video player and the audio player. */
internal val playsAlone = OneAtATime<PlayerSession> { it.pause() }
