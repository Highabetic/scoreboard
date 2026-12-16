package dev.conor.scoreboard

import android.os.SystemClock

// Everything the screen shows. The two feeds write to it from background threads;
// the screen reads it every time it redraws.
class BoardModel {
    enum class Slot { TOP, BOTTOM }

    @Volatile var top: HalfState = Notice(RAVENS, "LOADING")
        private set
    @Volatile var bottom: HalfState = Notice(ORIOLES, "LOADING")
        private set

    // While this is set, the Wi-Fi setup screen covers everything.
    @Volatile var setup: SetupScreen? = null

    // While this is set, the "too hot" message covers everything, even Wi-Fi setup.
    @Volatile var tooHot = false

    private val queue = ArrayDeque<ScoringEvent>()
    private var current: ScoringEvent? = null
    private var currentUntil = 0L

    @Synchronized
    fun update(slot: Slot, half: HalfState, celebrations: List<ScoringEvent>) {
        when (slot) {
            Slot.TOP -> top = half
            Slot.BOTTOM -> bottom = half
        }
        queue.addAll(celebrations)
    }

    // The celebration to show right now, if any. Each one stays up for 10 seconds,
    // then the next one in line takes over. None are skipped.
    @Synchronized
    fun celebration(): ScoringEvent? {
        val now = SystemClock.elapsedRealtime()
        if (current != null && now >= currentUntil) current = null
        if (current == null && queue.isNotEmpty()) {
            current = queue.removeFirst()
            currentUntil = now + CELEBRATION_MS
        }
        return current
    }

    companion object {
        const val CELEBRATION_MS = 10_000L
        val RAVENS = TeamRef(League.NFL, "Baltimore Ravens", "BAL", "Ravens")
        val ORIOLES = TeamRef(League.MLB, "Baltimore Orioles", "BAL", "Orioles")
    }
}
