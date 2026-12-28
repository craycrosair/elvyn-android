package com.elvyn.app

/**
 * When the app asks for the fingerprint or screen lock again: at its start, and when the user comes back after more than
 * a minute. A shorter absence does not count, because the photo picker, the camera and permission questions leave the
 * app too. [elapsedMs] must go on while the phone sleeps and must not follow the clock that the user can set.
 */
class AppLock(private val elapsedMs: () -> Long) {
    private var leftAt: Long? = null

    fun left() {
        leftAt = elapsedMs()
    }

    /** Asked when the app comes back. True also when it was never left, which is its start. */
    fun isDue(): Boolean = leftAt?.let { elapsedMs() - it > GRACE_MS } ?: true

    companion object {
        const val GRACE_MS = 60_000L
    }
}
