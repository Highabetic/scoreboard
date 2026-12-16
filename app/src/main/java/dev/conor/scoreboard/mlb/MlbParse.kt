package dev.conor.scoreboard.mlb

import dev.conor.scoreboard.BaseballLive
import dev.conor.scoreboard.GameState
import dev.conor.scoreboard.League
import dev.conor.scoreboard.Phase
import dev.conor.scoreboard.ScheduledGame
import dev.conor.scoreboard.ScoringEvent
import dev.conor.scoreboard.TeamRef
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

// Turns MLB Stats API JSON into the app's model. Pure functions, so they can be unit tested
// against saved responses.
object MlbParse {

    fun team(t: JSONObject) = TeamRef(
        league = League.MLB,
        fullName = t.optString("name"),
        abbr = t.optString("abbreviation"),
        nickname = t.optString("teamName").ifEmpty { t.optString("name") },
    )

    class Series(val isOver: Boolean, val winnerId: Int?)

    class Schedule(val games: List<ScheduledGame>, val series: Map<String, Series>)

    // /api/v1/schedule?teamId=110&hydrate=team,seriesStatus
    fun schedule(json: JSONObject): Schedule {
        val games = mutableListOf<ScheduledGame>()
        val series = HashMap<String, Series>()
        val dates = json.optJSONArray("dates") ?: JSONArray()
        for (i in 0 until dates.length()) {
            val list = dates.getJSONObject(i).optJSONArray("games") ?: continue
            for (j in 0 until list.length()) {
                val g = list.getJSONObject(j)
                val game = parseGame(g) ?: continue
                games += game
                g.optJSONObject("seriesStatus")?.let { s ->
                    val winner = s.optJSONObject("winningTeam")?.optInt("id")
                    series[game.id] = Series(s.optBoolean("isOver"), winner)
                }
            }
        }
        return Schedule(games, series)
    }

    private fun parseGame(g: JSONObject): ScheduledGame? {
        val teams = g.optJSONObject("teams") ?: return null
        val away = teams.optJSONObject("away") ?: return null
        val home = teams.optJSONObject("home") ?: return null
        val status = g.optJSONObject("status") ?: JSONObject()
        val type = g.optString("gameType")
        val (state, label) = state(status)
        return ScheduledGame(
            id = g.optString("gamePk"),
            start = Instant.parse(g.optString("gameDate")),
            timeKnown = !status.optBoolean("startTimeTBD"),
            season = g.optString("season").toIntOrNull() ?: 0,
            phase = when (type) {
                "S", "E" -> Phase.PRESEASON
                "F", "D", "L", "W" -> Phase.POSTSEASON
                else -> Phase.REGULAR
            },
            state = state,
            away = team(away.getJSONObject("team")),
            home = team(home.getJSONObject("team")),
            awayScore = if (away.has("score")) away.optInt("score") else null,
            homeScore = if (home.has("score")) home.optInt("score") else null,
            stateLabel = label,
            championship = type == "W",
        )
    }

    fun state(status: JSONObject): Pair<GameState, String?> {
        val abstract = status.optString("abstractGameState")
        val detailed = status.optString("detailedState")
        return when {
            detailed == "Postponed" -> GameState.POSTPONED to "POSTPONED"
            detailed.startsWith("Suspended") -> GameState.POSTPONED to "SUSPENDED"
            detailed == "Cancelled" -> GameState.CANCELLED to null
            abstract == "Final" -> GameState.FINAL to null
            detailed.startsWith("Delayed") && abstract == "Preview" -> GameState.UPCOMING to "DELAYED"
            detailed == "Warmup" || detailed == "Pre-Game" -> GameState.UPCOMING to null
            abstract == "Live" -> GameState.LIVE to null
            else -> GameState.UPCOMING to null
        }
    }

    fun teams(feed: JSONObject): Pair<TeamRef, TeamRef> {
        val t = feed.getJSONObject("gameData").getJSONObject("teams")
        return team(t.getJSONObject("away")) to team(t.getJSONObject("home"))
    }

    // Live feed: the panel while the game is on.
    fun live(feed: JSONObject): BaseballLive {
        val (away, home) = teams(feed)
        val ls = feed.getJSONObject("liveData").optJSONObject("linescore") ?: JSONObject()
        val inning = ls.optInt("currentInning", 1)
        val inningState = ls.optString("inningState")
        val (inningText, showCount) = when (inningState) {
            "Middle" -> "MID $inning" to false
            "End" -> "END $inning" to false
            "Bottom" -> "▼ $inning" to true
            else -> "▲ $inning" to true
        }
        val offense = ls.optJSONObject("offense") ?: JSONObject()
        val lsTeams = ls.optJSONObject("teams") ?: JSONObject()
        val detailed = feed.getJSONObject("gameData").optJSONObject("status")?.optString("detailedState").orEmpty()
        return BaseballLive(
            away = away,
            home = home,
            awayScore = lsTeams.optJSONObject("away")?.optInt("runs") ?: 0,
            homeScore = lsTeams.optJSONObject("home")?.optInt("runs") ?: 0,
            inningText = inningText,
            showCount = showCount,
            outs = if (showCount) ls.optInt("outs") else 0,
            onFirst = showCount && offense.has("first"),
            onSecond = showCount && offense.has("second"),
            onThird = showCount && offense.has("third"),
            note = if (detailed.startsWith("Delayed")) "DELAYED" else null,
        )
    }

    class Scoring(val events: List<ScoringEvent>, val pending: Boolean)

    // Every run-scoring moment gets its own screen: a home run, a wild pitch, an error, etc.
    // Runs are grouped by the pitch or action they scored on, so a wild pitch in the middle
    // of an at-bat is its own screen, separate from a hit later in the same at-bat.
    fun scoring(feed: JSONObject): Scoring {
        val (away, home) = teams(feed)
        val plays = feed.getJSONObject("liveData").optJSONObject("plays")?.optJSONArray("allPlays") ?: JSONArray()
        val events = mutableListOf<ScoringEvent>()
        var pending = false
        var awayRuns = 0
        var homeRuns = 0

        for (i in 0 until plays.length()) {
            val play = plays.getJSONObject(i)
            val about = play.optJSONObject("about") ?: continue
            val top = about.optString("halfInning") == "top"
            val runners = play.optJSONArray("runners") ?: continue

            // playIndex -> runners who scored on it
            val groups = sortedMapOf<Int, MutableList<JSONObject>>()
            for (r in 0 until runners.length()) {
                val runner = runners.getJSONObject(r)
                if (runner.optJSONObject("movement")?.optString("end") != "score") continue
                val idx = runner.optJSONObject("details")?.optInt("playIndex") ?: continue
                groups.getOrPut(idx) { mutableListOf() } += runner
            }
            if (groups.isEmpty()) continue

            val playEvents = play.optJSONArray("playEvents") ?: JSONArray()
            val lastIndex = (0 until playEvents.length()).maxOfOrNull { playEvents.getJSONObject(it).optInt("index") } ?: -1
            val result = play.optJSONObject("result") ?: JSONObject()

            for ((idx, scored) in groups) {
                val runs = scored.size
                if (top) awayRuns += runs else homeRuns += runs
                // On the at-bat's last pitch, the at-bat's own label ("Single") is right; a runner's
                // label can be something else that happened on the play ("Runner Out", "Error").
                val onLastPitch = idx >= lastIndex
                val label = if (onLastPitch && result.has("eventType")) result else scored[0].getJSONObject("details")
                val description = if (onLastPitch) {
                    // Scored on the at-bat's last pitch: wait until the at-bat is written up.
                    if (about.optBoolean("isComplete")) result.optString("description") else ""
                } else {
                    playEventDescription(playEvents, idx)
                }
                if (description.isBlank()) {
                    pending = true
                    continue
                }
                events += ScoringEvent(
                    key = "${about.optInt("atBatIndex")}:$idx",
                    team = if (top) away else home,
                    headline = headline(label.optString("eventType"), label.optString("event"), runs),
                    detail = withoutReview(description),
                    away = away,
                    home = home,
                    awayScore = awayRuns,
                    homeScore = homeRuns,
                )
            }
        }
        return Scoring(events, pending)
    }

    private val reviewRe = Regex("""^(?:[^:]*, call on the field was [^:]*: )+""")

    // Drops "Orioles challenged (tag play), call on the field was overturned: " from the front.
    fun withoutReview(description: String): String = description.replace(reviewRe, "")

    private fun playEventDescription(playEvents: JSONArray, index: Int): String {
        for (i in 0 until playEvents.length()) {
            val e = playEvents.getJSONObject(i)
            if (e.optInt("index") == index) return e.optJSONObject("details")?.optString("description").orEmpty()
        }
        return ""
    }

    fun headline(eventType: String, event: String, runs: Int): String {
        val hit = when (eventType) {
            "single" -> "single"
            "double" -> "double"
            "triple" -> "triple"
            else -> null
        }
        if (eventType == "home_run") {
            return when (runs) {
                1 -> "Solo home run"
                4 -> "Grand slam"
                else -> "$runs-run home run"
            }
        }
        if (hit != null) return if (runs == 1) "RBI $hit" else "$runs-run $hit"
        val name = when (eventType) {
            "sac_fly" -> "Sacrifice fly"
            "sac_bunt" -> "Sacrifice bunt"
            "walk", "intent_walk" -> "Bases-loaded walk"
            "hit_by_pitch" -> "Hit by pitch"
            "wild_pitch" -> "Wild pitch"
            "passed_ball" -> "Passed ball"
            "balk" -> "Balk"
            "field_error", "error" -> "Error"
            "fielders_choice", "fielders_choice_out" -> "Fielder's choice"
            "stolen_base_home" -> "Steal of home"
            // A run scored while another runner was thrown out; "Runner Out" would read backwards.
            "other_out", "caught_stealing_2b", "caught_stealing_3b", "caught_stealing_home",
            "pickoff_1b", "pickoff_2b", "pickoff_3b" -> "Run scores"
            else -> event.ifEmpty { "Run scores" }
        }
        return when {
            runs == 1 -> name
            name == "Run scores" -> "$runs runs score"
            else -> "$name, $runs runs score"
        }
    }
}
