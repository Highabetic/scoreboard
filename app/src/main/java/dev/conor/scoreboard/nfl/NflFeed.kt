package dev.conor.scoreboard.nfl

import dev.conor.scoreboard.BoardModel
import dev.conor.scoreboard.FinalCard
import dev.conor.scoreboard.FootballLive
import dev.conor.scoreboard.Format
import dev.conor.scoreboard.NotLive
import dev.conor.scoreboard.GameState
import dev.conor.scoreboard.Http
import dev.conor.scoreboard.NotLiveCards
import dev.conor.scoreboard.Phase
import dev.conor.scoreboard.ScheduledGame
import dev.conor.scoreboard.ScoreTracker
import dev.conor.scoreboard.ScoringEvent
import dev.conor.scoreboard.TeamFeed
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

// Ravens, top half. Data from ESPN's unofficial API.
//
// - Full schedule: once an hour.
// - From 30 minutes before kickoff: the single-game endpoint (small) every 30 seconds,
//   then every 10 seconds once the game is on.
// - Scoring plays (big): only when the score changes, a try is pending, or once a minute.
//
// Replay mode (for testing): ESPN has no way to rewind a game, so this plays a finished
// game's scoring plays back one at a time, every replayStepMs. Start it with:
//   adb shell am start -n dev.conor.scoreboard/.MainActivity --es nflReplay 401873116
class NflFeed(
    board: BoardModel,
    private val replayEventId: String? = null,
    private val replayStepMs: Long = 15_000L,
) : TeamFeed(board, BoardModel.Slot.TOP, BoardModel.RAVENS) {

    private val zone = ZoneId.systemDefault()
    private var schedule: List<ScheduledGame> = emptyList()
    private var scheduleAt = Instant.EPOCH

    // Fresher state for games from the single-game endpoint, which is ahead of the schedule.
    private val overrides = HashMap<String, ScheduledGame>()

    private val tracker = ScoreTracker()
    private var summaryGameId: String? = null
    private var summaryTotal = -1
    private var summaryAt = Instant.EPOCH
    private var awaitingTry = false

    private var seasonOverCache: Pair<Instant, Boolean>? = null

    private var replaySummary: JSONObject? = null
    private var replayShown = 0

    override fun poll(now: Instant): PollResult {
        if (replayEventId != null) return replay(replayEventId, now)

        if (schedule.isEmpty() || Duration.between(scheduleAt, now) > SCHEDULE_EVERY) loadSchedule(now)

        val games = schedule.map { overrides[it.id] ?: it }
        val active = games
            .filter { it.state == GameState.LIVE || (it.state == GameState.UPCOMING && it.timeKnown && it.start <= now + WATCH_BEFORE) }
            .minByOrNull { it.start }

        if (active != null) {
            val event = Http.getJson("$SITE/scoreboard/${active.id}")
            val updated = NflParse.parseGame(event)
            if (updated != null) {
                overrides[active.id] = updated
                var celebrations = emptyList<ScoringEvent>()
                if (updated.state == GameState.LIVE || updated.state == GameState.FINAL) {
                    celebrations = checkScoring(updated, now)
                }
                if (updated.state == GameState.LIVE) {
                    val live = NflParse.live(event)
                    if (live != null) return PollResult(live, celebrations, LIVE_POLL_MS)
                }
                if (updated.state == GameState.FINAL) scheduleAt = Instant.EPOCH // refresh soon
                val half = notLive(schedule.map { overrides[it.id] ?: it }, now)
                val next = if (updated.state == GameState.UPCOMING) PREGAME_POLL_MS else 60_000L
                return PollResult(half, celebrations, next)
            }
        }

        val half = notLive(games, now)
        val nextStart = games.filter { it.state == GameState.UPCOMING && it.timeKnown && it.start > now }.minOfOrNull { it.start }
        var wait = SCHEDULE_EVERY.toMillis()
        if (nextStart != null) {
            val untilWatch = Duration.between(now, nextStart - WATCH_BEFORE).toMillis()
            wait = wait.coerceAtMost(untilWatch.coerceAtLeast(PREGAME_POLL_MS))
        }
        return PollResult(half, emptyList(), wait)
    }

    private fun checkScoring(game: ScheduledGame, now: Instant): List<ScoringEvent> {
        val total = (game.awayScore ?: 0) + (game.homeScore ?: 0)
        val due = game.id != summaryGameId || total != summaryTotal || awaitingTry ||
            Duration.between(summaryAt, now) > Duration.ofMinutes(1)
        if (!due) return emptyList()
        val scoring = NflParse.scoring(Http.getJson("$SITE/summary?event=${game.id}"))
        summaryGameId = game.id
        summaryTotal = total
        summaryAt = now
        awaitingTry = scoring.awaitingTry && game.state == GameState.LIVE
        return tracker.newEvents(game.id, scoring.events)
    }

    private fun notLive(games: List<ScheduledGame>, now: Instant) =
        NotLiveCards.build(our, games, now, zone) { seasonOver(games, now) }

    private fun loadSchedule(now: Instant) {
        val base = Http.getJson("$SITE/teams/$TEAM/schedule")
        val year = base.optJSONObject("requestedSeason")?.optInt("year")
            ?: base.optJSONObject("season")?.optInt("year")
            ?: throw IllegalStateException("schedule has no season")
        val byId = LinkedHashMap<String, ScheduledGame>()
        fun add(json: JSONObject) = NflParse.schedule(json).forEach { byId[it.id] = it }

        for (type in 1..3) add(Http.getJson("$SITE/teams/$TEAM/schedule?season=$year&seasontype=$type"))
        if (byId.values.none { it.state == GameState.FINAL }) {
            // Early in a new season year with nothing played yet: get last season's results too.
            for (type in 2..3) add(Http.getJson("$SITE/teams/$TEAM/schedule?season=${year - 1}&seasontype=$type"))
        }
        if (byId.values.none { it.state == GameState.UPCOMING || it.state == GameState.LIVE }) {
            // Season's done: see if next season's schedule is out yet.
            for (type in 1..2) add(Http.getJson("$SITE/teams/$TEAM/schedule?season=${year + 1}&seasontype=$type"))
        }

        schedule = byId.values.sortedBy { it.start }
        scheduleAt = now
        // Once the schedule shows a game as final, it has caught up with the live data.
        overrides.keys.removeAll { id -> schedule.any { it.id == id && it.state == GameState.FINAL } }
    }

    private fun replay(eventId: String, now: Instant): PollResult {
        val summary = replaySummary ?: Http.getJson("$SITE/summary?event=$eventId").also { replaySummary = it }
        val all = summary.optJSONArray("scoringPlays") ?: JSONArray()
        val shown = JSONArray()
        for (i in 0 until replayShown) shown.put(all.getJSONObject(i))
        val partial = JSONObject().put("header", summary.getJSONObject("header")).put("scoringPlays", shown)
        val scoring = NflParse.scoring(partial)
        val celebrations = tracker.newEvents(eventId, scoring.events)

        val comp = summary.getJSONObject("header").getJSONArray("competitions").getJSONObject(0)
        val game = NflParse.parseGame(JSONObject().put("id", eventId).put("date", comp.optString("date"))
            .put("competitions", JSONArray().put(comp))) ?: throw IllegalStateException("bad replay game")
        val last = if (replayShown > 0) all.getJSONObject(replayShown - 1) else null
        val awayScore = last?.optInt("awayScore") ?: 0
        val homeScore = last?.optInt("homeScore") ?: 0
        val half = if (replayShown >= all.length()) {
            NotLive(listOf(FinalCard(game.away, game.home, awayScore, homeScore, game.finalText,
                if ((awayScore > homeScore) == (game.away.fullName == our.fullName)) 'W' else 'L', now)))
        } else {
            val period = last?.optJSONObject("period")?.optInt("number") ?: 1
            FootballLive(
                away = game.away,
                home = game.home,
                awayScore = awayScore,
                homeScore = homeScore,
                periodText = if (period <= 4) Format.ordinal(period) else "OT",
                clock = last?.optJSONObject("clock")?.optString("displayValue") ?: "15:00",
                possession = null,
                downDistance = null,
            )
        }
        if (replayShown < all.length()) replayShown++
        return PollResult(half, celebrations, replayStepMs)
    }

    // Only asked when there's no next game: is the season over, or are we waiting on the playoffs?
    private fun seasonOver(games: List<ScheduledGame>, now: Instant): Boolean {
        seasonOverCache?.let { (at, value) -> if (Duration.between(at, now) < Duration.ofHours(1)) return value }
        val last = games.filter { it.state == GameState.FINAL }.maxByOrNull { it.start } ?: return false
        val over = if (last.phase == Phase.POSTSEASON) {
            val ourScore = if (last.away.fullName == our.fullName) last.awayScore else last.homeScore
            val theirScore = if (last.away.fullName == our.fullName) last.homeScore else last.awayScore
            val won = (ourScore ?: 0) > (theirScore ?: 0)
            !won || last.championship
        } else {
            // Regular season finished: in the playoffs unless the standings say eliminated.
            val clincher = clincher(Http.getJson("$STANDINGS?season=${last.season}"))
            clincher !in listOf("x", "y", "z", "*")
        }
        seasonOverCache = now to over
        return over
    }

    // ESPN marks playoff teams x / y / z / * and eliminated teams e.
    private fun clincher(standings: JSONObject): String? {
        val confs = standings.optJSONArray("children") ?: return null
        for (i in 0 until confs.length()) {
            val entries = confs.getJSONObject(i).optJSONObject("standings")?.optJSONArray("entries") ?: continue
            for (j in 0 until entries.length()) {
                val e = entries.getJSONObject(j)
                if (e.optJSONObject("team")?.optString("displayName") != our.fullName) continue
                val stats = e.optJSONArray("stats") ?: return null
                for (k in 0 until stats.length()) {
                    val s = stats.getJSONObject(k)
                    if (s.optString("name") == "clincher") return s.optString("displayValue")
                }
                return null
            }
        }
        return null
    }

    companion object {
        const val SITE = "https://site.api.espn.com/apis/site/v2/sports/football/nfl"
        const val STANDINGS = "https://site.api.espn.com/apis/v2/sports/football/nfl/standings"
        const val TEAM = "bal"
        const val LIVE_POLL_MS = 10_000L
        const val PREGAME_POLL_MS = 30_000L
        val SCHEDULE_EVERY: Duration = Duration.ofHours(1)
        val WATCH_BEFORE: Duration = Duration.ofMinutes(30)
    }
}
