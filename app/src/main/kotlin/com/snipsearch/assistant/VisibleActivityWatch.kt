package com.snipsearch.assistant

/** RAM-only activity identities; no hierarchy, text, package polling, or extra permissions. */
internal class VisibleActivityWatch<T : Any> {
    private val visible = mutableSetOf<T>()
    private var active = false
    private var armed = false
    private var paused = false

    fun start() { stop(); active = true }
    fun stop() { active = false; armed = false; paused = false; visible.clear() }

    /**
     * Ignores activities that come and go meanwhile, such as the shade watcher. The watcher itself
     * reports an app opened from the shade. [resume] keeps the baseline and the armed state.
     */
    fun pause() { paused = true }
    fun resume() { paused = false }

    // Initial visible-activity callbacks form the baseline before the user touches the overlay.
    fun onUserInteraction() { if (active && visible.isNotEmpty()) armed = true }

    fun onVisible(id: T): Boolean {
        if (!active || paused) return false
        if (armed && id !in visible) return yieldOnce()
        visible += id
        return false
    }

    fun onInvisible(id: T): Boolean {
        if (!active || paused) return false
        val removed = visible.remove(id)
        return if (armed && removed) yieldOnce() else false
    }

    private fun yieldOnce(): Boolean { stop(); return true }
}
