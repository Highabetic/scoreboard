package dev.conor.scoreboard

import org.junit.Assert.assertEquals
import org.junit.Test

class ScoreTrackerTest {
    private val team = BoardModel.RAVENS
    private fun e(key: String) = ScoringEvent(key, team, "Touchdown", "", team, team, 0, 0)

    @Test
    fun scoresAlreadyOnTheBoardWhenTheAppStartsAreNotCelebrated() {
        val t = ScoreTracker()
        assertEquals(emptyList<ScoringEvent>(), t.newEvents("g1", listOf(e("a"), e("b"))))
        assertEquals(listOf("c"), t.newEvents("g1", listOf(e("a"), e("b"), e("c"))).map { it.key })
        assertEquals(emptyList<String>(), t.newEvents("g1", listOf(e("a"), e("b"), e("c"))).map { it.key })
    }

    @Test
    fun removedScoreIsNotCelebratedAndNewOneIs() {
        val t = ScoreTracker()
        t.newEvents("g1", emptyList())
        assertEquals(listOf("a"), t.newEvents("g1", listOf(e("a"))).map { it.key })
        // "a" overturned and replaced
        assertEquals(listOf("b"), t.newEvents("g1", listOf(e("b"))).map { it.key })
    }
}
