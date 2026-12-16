package dev.conor.scoreboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class NotLiveCardsTest {
    private val zone = ZoneId.of("America/New_York")
    private val our = BoardModel.ORIOLES
    private val them = TeamRef(League.MLB, "Toronto Blue Jays", "TOR", "Blue Jays")

    private fun game(id: String, start: String, season: Int, state: GameState, phase: Phase = Phase.REGULAR) =
        ScheduledGame(id, Instant.parse(start), true, season, phase, state, them, our,
            if (state == GameState.FINAL) 2 else null, if (state == GameState.FINAL) 4 else null)

    private fun describe(n: NotLive) = n.cards.map {
        when (it) {
            is FinalCard -> "FINAL ${it.result}"
            is UpcomingCard -> "NEXT ${it.start}" + (it.overrideLabel?.let { l -> " $l" } ?: "") + (if (it.preseason) " pre" else "")
            is SeasonStartCard -> "SEASON STARTS " + Format.dayDate(it.start, zone)
            is MessageCard -> it.lines.joinToString(" ")
        }
    }

    private val now = Instant.parse("2026-12-14T23:00:00Z")

    @Test
    fun lastFinalAndNextGame() {
        val games = listOf(game("1", "2026-12-10T23:00:00Z", 2026, GameState.FINAL), game("2", "2026-12-20T18:00:00Z", 2026, GameState.UPCOMING))
        assertEquals(listOf("FINAL W", "NEXT 2026-12-20T18:00:00Z"), describe(NotLiveCards.build(our, games, now, zone) { error("not asked") }))
    }

    @Test
    fun nextSeasonScheduleOut() {
        val games = listOf(game("1", "2026-09-26T23:00:00Z", 2026, GameState.FINAL), game("2", "2027-02-19T18:05:00Z", 2027, GameState.UPCOMING, Phase.PRESEASON))
        assertEquals(listOf("FINAL W", "SEASON STARTS FRI FEB 19"), describe(NotLiveCards.build(our, games, now, zone) { error("not asked") }))
    }

    @Test
    fun firstGameOfTheSeasonShowsOnlyTheNextGame() {
        val games = listOf(game("1", "2026-09-26T23:00:00Z", 2026, GameState.FINAL), game("2", "2027-02-19T18:05:00Z", 2027, GameState.UPCOMING, Phase.PRESEASON))
        val gameDay = Instant.parse("2027-02-19T14:00:00Z")
        assertEquals(listOf("NEXT 2027-02-19T18:05:00Z pre"), describe(NotLiveCards.build(our, games, gameDay, zone) { false }))
    }

    @Test
    fun seasonOverOrWaiting() {
        val games = listOf(game("1", "2026-09-26T23:00:00Z", 2026, GameState.FINAL))
        assertEquals(listOf("FINAL W", "END OF SEASON"), describe(NotLiveCards.build(our, games, now, zone) { true }))
        assertEquals(listOf("FINAL W", "NEXT GAME TBD"), describe(NotLiveCards.build(our, games, now, zone) { false }))
    }

    @Test
    fun postponedTodayIsShown() {
        val games = listOf(
            game("1", "2026-12-10T23:00:00Z", 2026, GameState.FINAL),
            game("2", "2026-12-14T23:05:00Z", 2026, GameState.POSTPONED),
            game("3", "2026-12-15T23:05:00Z", 2026, GameState.UPCOMING),
        )
        val d = describe(NotLiveCards.build(our, games, now, zone) { false })
        assertEquals(3, d.size)
        assertTrue(d[1].endsWith("POSTPONED"))
    }

    @Test
    fun labels() {
        val evening = Instant.parse("2026-12-14T23:05:00Z") // 6:05 PM Eastern
        val afternoon = Instant.parse("2026-12-14T18:05:00Z") // 1:05 PM
        assertEquals("TONIGHT", Format.upcomingLabel(evening, now, zone))
        assertEquals("TODAY", Format.upcomingLabel(afternoon, Instant.parse("2026-12-14T15:00:00Z"), zone))
        assertEquals("NEXT", Format.upcomingLabel(Instant.parse("2026-12-20T18:00:00Z"), now, zone))
    }
}
