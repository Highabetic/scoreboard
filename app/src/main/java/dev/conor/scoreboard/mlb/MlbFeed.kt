package dev.conor.scoreboard.mlb

import dev.conor.scoreboard.BoardModel
import dev.conor.scoreboard.FinalCard
import dev.conor.scoreboard.GameState
import dev.conor.scoreboard.Http
import dev.conor.scoreboard.NotLive
import dev.conor.scoreboard.NotLiveCards
import dev.conor.scoreboard.Phase
import dev.conor.scoreboard.ScheduledGame
import dev.conor.scoreboard.ScoreTracker
import dev.conor.scoreboard.ScoringEvent
import dev.conor.scoreboard.TeamFeed
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// Orioles, bottom half. Data from the MLB Stats API.
//
// - Schedule (about 7 months back and forward): once an hour.
// - From 30 minutes before first pitch: a tiny slice of the live feed every 30 seconds,
//   then every 10 seconds once the game is on.
// - The plays (bigger): only when the runs change, a play is still being written up, or once a minute.
//
// Replay mode (for testing in the off-season): plays a finished game back from the start,
// one saved moment every replayStepMs. Start it with:
//   adb shell am start -n dev.conor.scoreboard/.MainActivity --es mlbReplay 824784
class MlbFeed(
    board: BoardModel,
    private val replayGamePk: String? = null,
    private val replayStepMs: Long = 2_000L,
    replayStart: Int = 0, // which saved moment to start from
) : TeamFeed(board, BoardModel.Slot.BOTTOM, BoardModel.ORIOLES) {

    private val zone = ZoneId.systemDefault()
    private var schedule: List<ScheduledGame> = emptyList()
    private var series: Map<String, MlbParse.Series> = emptyMap()
    private var scheduleAt = Instant.EPOCH
    private val overrides = HashMap<String, ScheduledGame>()

    private val tracker = ScoreTracker()
    private var playsGameId: String? = null
    private var playsTotal = -1
    private var playsAt = Instant.EPOCH
    private var pending = false

    private var seasonOverCache: Pair<Instant, Boolean>? = null

    private var replayTimecodes: List<String>? = null
    private var replayIndex = replayStart

    override fun poll(now: Instant): PollResult {
        if (replayGamePk != null) return replay(replayGamePk, now)

        if (schedule.isEmpty() || Duration.between(scheduleAt, now) > SCHEDULE_EVERY) loadSchedule(now)

        val games = schedule.map { overrides[it.id] ?: it }
        val active = games
            .filter { it.state == GameState.LIVE || (it.state == GameState.UPCOMING && it.timeKnown && it.start <= now + WATCH_BEFORE) }
            .minByOrNull { it.start }

        if (active != null) {
            val light = Http.getJson(feedUrl(active.id, LIGHT_FIELDS))
            val (state, label) = MlbParse.state(light.getJSONObject("gameData").optJSONObject("status") ?: JSONObject())
            val live = MlbParse.live(light)
            val updated = active.copy(state = state, stateLabel = label, awayScore = live.awayScore, homeScore = live.homeScore)
            overrides[active.id] = updated

            var celebrations = emptyList<ScoringEvent>()
            if (state == GameState.LIVE || state == GameState.FINAL) {
                celebrations = checkScoring(updated, now, null)
            }
            if (state == GameState.LIVE) return PollResult(live, celebrations, LIVE_POLL_MS)
            if (state == GameState.FINAL) scheduleAt = Instant.EPOCH // refresh soon
            val half = notLive(schedule.map { overrides[it.id] ?: it }, now)
            val next = if (state == GameState.UPCOMING) PREGAME_POLL_MS else 60_000L
            return PollResult(half, celebrations, next)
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

    private fun checkScoring(game: ScheduledGame, now: Instant, timecode: String?): List<ScoringEvent> {
        val total = (game.awayScore ?: 0) + (game.homeScore ?: 0)
        val due = game.id != playsGameId || total != playsTotal || pending ||
            Duration.between(playsAt, now) > Duration.ofMinutes(1)
        if (!due) return emptyList()
        val scoring = MlbParse.scoring(Http.getJson(feedUrl(game.id, FULL_FIELDS, timecode)))
        playsGameId = game.id
        playsTotal = total
        playsAt = now
        pending = scoring.pending
        return tracker.newEvents(game.id, scoring.events)
    }

    private fun notLive(games: List<ScheduledGame>, now: Instant) =
        NotLiveCards.build(our, games, now, zone) { seasonOver(games, now) }

    private fun loadSchedule(now: Instant) {
        val today = LocalDate.now(zone)
        val url = "$API/v1/schedule?sportId=1&teamId=$TEAM_ID" +
            "&startDate=${today.minusDays(200)}&endDate=${today.plusDays(200)}" +
            "&gameType=S,E,R,F,D,L,W&hydrate=team,seriesStatus&fields=$SCHEDULE_FIELDS"
        val parsed = MlbParse.schedule(Http.getJson(url))
        schedule = parsed.games.sortedBy { it.start }
        series = parsed.series
        scheduleAt = now
        overrides.keys.removeAll { id -> schedule.any { it.id == id && it.state == GameState.FINAL } }
    }

    // Only asked when there's no next game: is the season over, or are we waiting on the playoffs?
    private fun seasonOver(games: List<ScheduledGame>, now: Instant): Boolean {
        seasonOverCache?.let { (at, value) -> if (Duration.between(at, now) < Duration.ofHours(1)) return value }
        val last = games.filter { it.state == GameState.FINAL }.maxByOrNull { it.start } ?: return false
        val over = if (last.phase == Phase.POSTSEASON) {
            // A loss doesn't end a playoff series, so go by the series result.
            val s = series[last.id]
            when {
                s == null -> true
                !s.isOver -> false
                s.winnerId != TEAM_ID -> true
                else -> last.championship
            }
        } else {
            !clinched(Http.getJson("$API/v1/standings?leagueId=$LEAGUE_ID&season=${last.season}"))
        }
        seasonOverCache = now to over
        return over
    }

    private fun clinched(standings: JSONObject): Boolean {
        val records = standings.optJSONArray("records") ?: return false
        for (i in 0 until records.length()) {
            val teams = records.getJSONObject(i).optJSONArray("teamRecords") ?: continue
            for (j in 0 until teams.length()) {
                val t = teams.getJSONObject(j)
                if (t.optJSONObject("team")?.optInt("id") == TEAM_ID) return t.optBoolean("clinched")
            }
        }
        return false
    }

    private fun replay(gamePk: String, now: Instant): PollResult {
        val codes = replayTimecodes ?: run {
            val arr = Http.getJsonArray("$API/v1.1/game/$gamePk/feed/live/timestamps")
            List(arr.length()) { arr.getString(it) }.also { replayTimecodes = it }
        }
        val code = codes[replayIndex.coerceAtMost(codes.size - 1)]
        if (replayIndex < codes.size - 1) replayIndex++

        val light = Http.getJson(feedUrl(gamePk, LIGHT_FIELDS, code))
        val (state, _) = MlbParse.state(light.getJSONObject("gameData").optJSONObject("status") ?: JSONObject())
        val live = MlbParse.live(light)
        val game = ScheduledGame(gamePk, now, true, 0, Phase.REGULAR, state, live.away, live.home, live.awayScore, live.homeScore)
        val celebrations = if (state == GameState.UPCOMING) emptyList() else checkScoring(game, now, code)
        val half = when (state) {
            GameState.FINAL -> NotLive(listOf(FinalCard(live.away, live.home, live.awayScore, live.homeScore, "FINAL",
                if ((live.awayScore > live.homeScore) == (live.away.fullName == our.fullName)) 'W' else 'L', now)))
            else -> live
        }
        return PollResult(half, celebrations, replayStepMs)
    }

    private fun feedUrl(gamePk: String, fields: String, timecode: String? = null): String {
        val tc = if (timecode != null) "&timecode=$timecode" else ""
        return "$API/v1.1/game/$gamePk/feed/live?fields=$fields$tc"
    }

    companion object {
        const val API = "https://statsapi.mlb.com/api"
        const val TEAM_ID = 110        // Orioles
        const val LEAGUE_ID = 103      // American League
        const val LIVE_POLL_MS = 10_000L
        const val PREGAME_POLL_MS = 30_000L
        val SCHEDULE_EVERY: Duration = Duration.ofHours(1)
        val WATCH_BEFORE: Duration = Duration.ofMinutes(30)

        // The API returns only the fields named here (from any level), which cuts the live feed
        // from about 750 KB to a few KB (LIGHT) or about 80 KB (FULL).
        private const val SCHEDULE_FIELDS = "dates,games,gamePk,gameDate,gameType,season,status,abstractGameState," +
            "detailedState,startTimeTBD,teams,away,home,team,id,name,abbreviation,teamName,score,isWinner," +
            "seriesStatus,isOver,winningTeam"
        private const val LIGHT_FIELDS = "gameData,status,abstractGameState,detailedState,teams,away,home,id,name," +
            "abbreviation,teamName,liveData,linescore,currentInning,inningState,outs,offense,first,second,third,runs"
        private const val FULL_FIELDS = "$LIGHT_FIELDS,plays,allPlays,result,event,eventType,description,about," +
            "atBatIndex,halfInning,isComplete,playEvents,details,index,runners,movement,end,playIndex"
    }
}
