package dev.conor.scoreboard

import dev.conor.scoreboard.nfl.NflParse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NflParseTest {

    // Bucs 33, Ravens 32 on 2026-12-13: a missed PAT, a blocked PAT returned for 2, and a
    // walk-off touchdown with no try.
    @Test
    fun splitsTouchdownsFromTheirTries() {
        val scoring = NflParse.scoring(Fixtures.json("nfl_summary_401873116.json"))
        val lines = scoring.events.map { "${it.team.abbr} ${it.headline} ${it.away.abbr} ${it.awayScore}-${it.homeScore} ${it.home.abbr}" }
        assertEquals(
            listOf(
                "BAL Touchdown TB 0-6 BAL",          // PAT failed: no try screen
                "BAL Field goal TB 0-9 BAL",
                "TB Touchdown TB 6-9 BAL",
                "TB Extra point TB 7-9 BAL",
                "BAL Touchdown TB 7-15 BAL",
                "BAL Extra point TB 7-16 BAL",
                "TB Touchdown TB 13-16 BAL",
                "TB Extra point TB 14-16 BAL",
                "TB Touchdown TB 20-16 BAL",
                "TB Extra point TB 21-16 BAL",
                "BAL Touchdown TB 21-22 BAL",
                "BAL Extra point TB 21-23 BAL",
                "BAL Touchdown TB 21-29 BAL",
                "BAL Extra point TB 21-30 BAL",
                "TB Touchdown TB 27-30 BAL",
                "BAL Defensive two-point conversion TB 27-32 BAL",
                "TB Touchdown TB 33-32 BAL",         // game over, no try
            ),
            lines,
        )
        val henry = scoring.events[4]
        assertEquals("Derrick Henry 4 yd rush", henry.detail)
        assertEquals("Riley Patterson", scoring.events[5].detail)
        assertEquals("Riley Patterson, 23 yards", scoring.events[1].detail)
        assertEquals("Josh Cuevas 4 yd pass from Jacoby Brissett", scoring.events[0].detail)
        assertEquals("Zyon McCollum 67 yd fumble return", scoring.events[8].detail)
        assertEquals("Ted Hurst III 5 yd pass from Baker Mayfield", scoring.events[14].detail)
    }

    @Test
    fun keysAreStableAcrossReads() {
        val a = NflParse.scoring(Fixtures.json("nfl_summary_401873116.json")).events.map { it.key }
        val b = NflParse.scoring(Fixtures.json("nfl_summary_401873116.json")).events.map { it.key }
        assertEquals(a, b)
        assertEquals(a.size, a.toSet().size)
    }

    // Live: ESPN posts the touchdown first, then updates the same play when the kick is good.
    @Test
    fun tryArrivingLaterGetsItsOwnScreen() {
        val base = Fixtures.json("nfl_summary_401873116.json")
        val all = base.getJSONArray("scoringPlays")
        val henry = all.getJSONObject(3) // Henry TD, 7-16 after the kick; 7-9 before it

        fun summaryWith(last: JSONObject?): JSONObject {
            val plays = JSONArray()
            for (i in 0..2) plays.put(all.getJSONObject(i))
            if (last != null) plays.put(last)
            return JSONObject().put("header", base.getJSONObject("header")).put("scoringPlays", plays)
        }

        val tracker = ScoreTracker()
        tracker.newEvents("g", NflParse.scoring(summaryWith(null)).events) // app saw the game at 7-9

        val beforeKick = JSONObject(henry.toString()).put("text", "Derrick Henry 4 Yd Rush").put("homeScore", 15)
        val s1 = NflParse.scoring(summaryWith(beforeKick))
        assertTrue(s1.awaitingTry)
        val new1 = tracker.newEvents("g", s1.events)
        assertEquals(listOf("Touchdown"), new1.map { it.headline })
        assertEquals(15, new1.single().homeScore)

        val s2 = NflParse.scoring(summaryWith(henry))
        assertFalse(s2.awaitingTry)
        val new2 = tracker.newEvents("g", s2.events)
        assertEquals(listOf("Extra point"), new2.map { it.headline })
        assertEquals(16, new2.single().homeScore)
    }

    @Test
    fun parsesScheduleTimesWithoutSeconds() {
        assertEquals("2026-12-20T18:00:00Z", NflParse.time("2026-12-20T18:00Z").toString())
    }
}
