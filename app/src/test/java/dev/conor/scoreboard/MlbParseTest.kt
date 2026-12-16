package dev.conor.scoreboard

import dev.conor.scoreboard.mlb.MlbParse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MlbParseTest {

    // Orioles 4, Blue Jays 2 on 2026-09-23.
    @Test
    fun scoringPlaysFromAFinishedGame() {
        val s = MlbParse.scoring(Fixtures.json("mlb_feed_824784.json"))
        assertFalse(s.pending)
        val lines = s.events.map { "${it.team.nickname}: ${it.headline} ${it.awayScore}-${it.homeScore}" }
        assertEquals(
            listOf(
                "Orioles: 2-run single 0-2",
                "Orioles: RBI double 0-3",
                "Orioles: Solo home run 0-4",
                "Blue Jays: 2-run home run 2-4",
            ),
            lines,
        )
        assertTrue(s.events[2].detail.startsWith("Christian Encarnacion-Strand homers"))
    }

    @Test
    fun runsInTheMiddleOfAnAtBatGetTheirOwnScreen() {
        val wp = MlbParse.scoring(Fixtures.json("mlb_feed_824799.json")).events.filter { it.headline == "Wild pitch" }
        assertTrue(wp.isNotEmpty())
        assertTrue(wp[0].detail.startsWith("Wild pitch by pitcher Shane Baz"))

        val steal = MlbParse.scoring(Fixtures.json("mlb_feed_824801.json")).events.filter { it.headline == "Steal of home" }
        assertEquals("Jackson Holliday steals (7) home. Gunnar Henderson steals (10) 2nd base.", steal.single().detail)
    }

    @Test
    fun runningScoreMatchesTheFinal() {
        for (name in listOf("mlb_feed_824784.json", "mlb_feed_824799.json", "mlb_feed_824801.json", "mlb_feed_822941.json")) {
            val feed = Fixtures.json(name)
            val last = MlbParse.scoring(feed).events.last()
            val live = MlbParse.live(feed)
            assertEquals(name, "${live.awayScore}-${live.homeScore}", "${last.awayScore}-${last.homeScore}")
        }
    }

    @Test
    fun liveStateMidGame() {
        val live = MlbParse.live(Fixtures.json("mlb_feed_824784_mid.json"))
        assertEquals("▲ 5", live.inningText)
        assertEquals(1, live.outs)
        assertEquals(0, live.awayScore)
        assertEquals(4, live.homeScore)
        assertEquals("Orioles", live.home.nickname)
    }

    // A single where the batter was then thrown out: MLB labels the scoring runner "Runner Out".
    @Test
    fun headlineComesFromTheAtBatNotTheRunner() {
        val lines = MlbParse.scoring(Fixtures.json("mlb_feed_824801.json")).events.map { "${it.headline} ${it.awayScore}-${it.homeScore}" }
        assertEquals(
            listOf("Steal of home 0-1", "RBI single 1-1", "Sacrifice fly 2-1", "Solo home run 3-1",
                "Solo home run 3-2", "Solo home run 3-3", "RBI single 4-3", "Wild pitch 5-3"),
            lines,
        )
    }

    @Test
    fun reviewPreambleIsDropped() {
        assertEquals(
            "Jake McCarthy triples (8).",
            MlbParse.withoutReview("Orioles challenged (tag play), call on the field was overturned: Jake McCarthy triples (8)."),
        )
        assertEquals(
            "Lawrence Butler singles.",
            MlbParse.withoutReview("Athletics challenged (tag play), call on the field was upheld: Athletics challenged (home-plate collision), call on the field was upheld: Lawrence Butler singles."),
        )
        assertEquals("Ben Rice homers (34).", MlbParse.withoutReview("Ben Rice homers (34)."))
    }

    @Test
    fun headlines() {
        assertEquals("Grand slam", MlbParse.headline("home_run", "Home Run", 4))
        assertEquals("3-run home run", MlbParse.headline("home_run", "Home Run", 3))
        assertEquals("RBI single", MlbParse.headline("single", "Single", 1))
        assertEquals("Bases-loaded walk", MlbParse.headline("walk", "Walk", 1))
        assertEquals("Run scores", MlbParse.headline("other_out", "Runner Out", 1))
        assertEquals("2 runs score", MlbParse.headline("other_out", "Runner Out", 2))
        assertEquals("Error, 2 runs score", MlbParse.headline("field_error", "Field Error", 2))
    }
}
