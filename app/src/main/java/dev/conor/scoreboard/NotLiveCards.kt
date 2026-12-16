package dev.conor.scoreboard

import java.time.Instant
import java.time.ZoneId

// Builds the "not live" cards for one team from its schedule, following the spec:
// last final + next game, or NEXT GAME TBD / END OF SEASON / SEASON STARTS [date].
object NotLiveCards {

    // seasonOver is only called when there's no next game, since it may need another download.
    fun build(
        our: TeamRef,
        games: List<ScheduledGame>,
        now: Instant,
        zone: ZoneId,
        seasonOver: () -> Boolean,
    ): NotLive {
        val today = now.atZone(zone).toLocalDate()
        val last = games.filter { it.state == GameState.FINAL }.maxByOrNull { it.start }
        val next = games.filter { it.state == GameState.UPCOMING }.minByOrNull { it.start }
        val postponedToday = games.filter {
            it.state == GameState.POSTPONED && it.start.atZone(zone).toLocalDate() == today
        }

        val cards = mutableListOf<Card>()

        if (last != null && next != null && next.season != last.season) {
            // Off-season, and next season's schedule is out.
            if (next.start.atZone(zone).toLocalDate() == today) {
                cards += upcoming(next)
            } else {
                cards += finalCard(our, last)
                cards += MessageCard(our, listOf("SEASON STARTS", Format.shortDate(next.start, zone)))
            }
            return NotLive(cards)
        }

        if (last != null) cards += finalCard(our, last)
        for (g in postponedToday) cards += upcoming(g).copy(overrideLabel = g.stateLabel ?: "POSTPONED")
        when {
            next != null -> cards += upcoming(next).copy(overrideLabel = next.stateLabel)
            last != null && seasonOver() -> cards += MessageCard(our, listOf("END OF SEASON"))
            else -> cards += MessageCard(our, listOf("NEXT GAME", "TBD"))
        }
        return NotLive(cards)
    }

    private fun upcoming(g: ScheduledGame) = UpcomingCard(
        away = g.away,
        home = g.home,
        start = g.start,
        timeKnown = g.timeKnown,
        preseason = g.phase == Phase.PRESEASON,
    )

    private fun finalCard(our: TeamRef, g: ScheduledGame): FinalCard {
        val a = g.awayScore ?: 0
        val h = g.homeScore ?: 0
        val ours = if (g.away.fullName == our.fullName) a else h
        val theirs = if (g.away.fullName == our.fullName) h else a
        val result = when {
            ours > theirs -> 'W'
            ours < theirs -> 'L'
            else -> 'T'
        }
        return FinalCard(g.away, g.home, a, h, g.finalText, result, g.start)
    }
}
