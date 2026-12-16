package dev.conor.scoreboard.nfl

import dev.conor.scoreboard.FootballLive
import dev.conor.scoreboard.Format
import dev.conor.scoreboard.GameState
import dev.conor.scoreboard.League
import dev.conor.scoreboard.Phase
import dev.conor.scoreboard.ScheduledGame
import dev.conor.scoreboard.ScoringEvent
import dev.conor.scoreboard.Side
import dev.conor.scoreboard.TeamRef
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

// Turns ESPN's NFL JSON into the app's model. Pure functions, so they can be unit tested
// against saved responses.
object NflParse {

    fun team(t: JSONObject) = TeamRef(
        league = League.NFL,
        fullName = t.optString("displayName"),
        abbr = t.optString("abbreviation"),
        nickname = t.optString("shortDisplayName").ifEmpty { t.optString("name") },
    )

    // ESPN dates look like "2026-12-20T18:00Z" (no seconds), which Instant.parse rejects.
    fun time(s: String): Instant = OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()

    // The schedule endpoint gives {"value": 20.0, "displayValue": "20"}; the scoreboard gives "20".
    fun score(competitor: JSONObject): Int? = when (val s = competitor.opt("score")) {
        is JSONObject -> if (s.has("value")) s.optDouble("value").toInt() else s.optString("displayValue").toIntOrNull()
        is String -> s.toIntOrNull()
        is Number -> s.toInt()
        else -> null
    }

    // /teams/bal/schedule
    fun schedule(json: JSONObject): List<ScheduledGame> {
        val out = mutableListOf<ScheduledGame>()
        val events = json.optJSONArray("events") ?: return out
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            parseGame(e)?.let { out += it }
        }
        return out
    }

    // One event from the schedule or from /scoreboard/{id}. Both share this shape.
    fun parseGame(e: JSONObject): ScheduledGame? {
        val comp = e.optJSONArray("competitions")?.optJSONObject(0) ?: return null
        val competitors = comp.optJSONArray("competitors") ?: return null
        val away = competitor(competitors, "away") ?: return null
        val home = competitor(competitors, "home") ?: return null
        val statusType = comp.optJSONObject("status")?.optJSONObject("type") ?: e.optJSONObject("status")?.optJSONObject("type")
        val phaseNum = e.optJSONObject("seasonType")?.optInt("type")
            ?: e.optJSONObject("season")?.optInt("type")
            ?: 2
        val phase = when (phaseNum) {
            1 -> Phase.PRESEASON
            3 -> Phase.POSTSEASON
            else -> Phase.REGULAR
        }
        val week = e.optJSONObject("week")?.optInt("number") ?: 0
        val notes = comp.optJSONArray("notes")?.optJSONObject(0)?.optString("headline").orEmpty()
        return ScheduledGame(
            id = e.optString("id"),
            start = time(e.optString("date")),
            timeKnown = comp.optBoolean("timeValid", e.optBoolean("timeValid", true)),
            season = e.optJSONObject("season")?.optInt("year") ?: 0,
            phase = phase,
            state = state(statusType),
            away = team(away.getJSONObject("team")),
            home = team(home.getJSONObject("team")),
            awayScore = score(away),
            homeScore = score(home),
            finalText = if (statusType?.optString("shortDetail").orEmpty().contains("OT")) "FINAL/OT" else "FINAL",
            championship = phase == Phase.POSTSEASON && (week == 5 || notes.contains("Super Bowl")),
        )
    }

    private fun state(type: JSONObject?): GameState {
        val name = type?.optString("name").orEmpty()
        return when {
            name == "STATUS_POSTPONED" -> GameState.POSTPONED
            name == "STATUS_CANCELED" || name == "STATUS_CANCELLED" -> GameState.CANCELLED
            type?.optString("state") == "in" -> GameState.LIVE
            type?.optString("state") == "post" -> GameState.FINAL
            else -> GameState.UPCOMING
        }
    }

    private fun competitor(arr: JSONArray, homeAway: String): JSONObject? {
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            if (c.optString("homeAway") == homeAway) return c
        }
        return null
    }

    // /scoreboard/{id} while the game is on.
    fun live(e: JSONObject): FootballLive? {
        val g = parseGame(e) ?: return null
        val comp = e.getJSONArray("competitions").getJSONObject(0)
        val status = comp.optJSONObject("status") ?: return null
        val name = status.optJSONObject("type")?.optString("name").orEmpty()
        val period = status.optInt("period")
        val periodName = if (period <= 4) Format.ordinal(period) else if (period == 5) "OT" else "${period - 4}OT"

        var periodText = periodName
        var clock: String? = status.optString("displayClock").ifEmpty { null }
        var note: String? = null
        when (name) {
            "STATUS_HALFTIME" -> { periodText = "HALFTIME"; clock = null }
            "STATUS_END_PERIOD" -> { periodText = "END $periodName"; clock = null }
            "STATUS_DELAYED", "STATUS_RAIN_DELAY" -> note = "DELAYED"
        }

        val situation = comp.optJSONObject("situation")
        val competitors = comp.getJSONArray("competitors")
        val awayId = competitor(competitors, "away")?.optJSONObject("team")?.optString("id")
        val homeId = competitor(competitors, "home")?.optJSONObject("team")?.optString("id")
        val possession = when (situation?.optString("possession")) {
            null, "" -> null
            awayId -> Side.AWAY
            homeId -> Side.HOME
            else -> null
        }
        val downDistance = situation?.optString("shortDownDistanceText")?.ifEmpty { null }?.uppercase()

        return FootballLive(
            away = g.away,
            home = g.home,
            awayScore = g.awayScore ?: 0,
            homeScore = g.homeScore ?: 0,
            periodText = periodText,
            clock = clock,
            possession = if (periodText == "HALFTIME") null else possession,
            downDistance = if (clock == null) null else downDistance,
            note = note,
        )
    }

    class Scoring(val events: List<ScoringEvent>, val awaitingTry: Boolean)

    // /summary?event={id}. ESPN folds the extra point or two-point try into the touchdown,
    // so each touchdown is split here into a Touchdown screen (score +6) and a try screen.
    fun scoring(summary: JSONObject): Scoring {
        val comp = summary.getJSONObject("header").getJSONArray("competitions").getJSONObject(0)
        val competitors = comp.getJSONArray("competitors")
        val awayC = competitor(competitors, "away") ?: return Scoring(emptyList(), false)
        val homeC = competitor(competitors, "home") ?: return Scoring(emptyList(), false)
        val away = team(awayC.getJSONObject("team"))
        val home = team(homeC.getJSONObject("team"))
        val awayId = awayC.getJSONObject("team").optString("id")

        val plays = summary.optJSONArray("scoringPlays") ?: JSONArray()
        val events = mutableListOf<ScoringEvent>()
        var awaitingTry = false
        var prevAway = 0
        var prevHome = 0

        for (i in 0 until plays.length()) {
            val p = plays.getJSONObject(i)
            val id = p.optString("id")
            val newAway = p.optInt("awayScore")
            val newHome = p.optInt("homeScore")
            val scorerIsAway = p.optJSONObject("team")?.optString("id") == awayId
            val scorer = if (scorerIsAway) away else home
            val other = if (scorerIsAway) home else away
            val dScorer = if (scorerIsAway) newAway - prevAway else newHome - prevHome
            val dOther = if (scorerIsAway) newHome - prevHome else newAway - prevAway
            val text = p.optString("text")
            val kind = p.optJSONObject("scoringType")?.optString("name").orEmpty()
            val typeText = p.optJSONObject("type")?.optString("text").orEmpty()

            fun event(key: String, team: TeamRef, headline: String, detail: String, a: Int, h: Int) =
                ScoringEvent(key, team, headline, detail, away, home, a, h)

            if (kind == "touchdown" || typeText.contains("Touchdown")) {
                if (dScorer < 6) {
                    // Odd data (a correction?): show it as one screen with whatever the score is.
                    events += event("$id:td", scorer, "Touchdown", touchdownDetail(text), newAway, newHome)
                } else {
                    val tdAway = if (scorerIsAway) prevAway + 6 else prevAway
                    val tdHome = if (scorerIsAway) prevHome else prevHome + 6
                    events += event("$id:td", scorer, "Touchdown", touchdownDetail(text), tdAway, tdHome)
                    when {
                        dScorer - 6 == 1 ->
                            events += event("$id:try", scorer, "Extra point", kickDetail(text), newAway, newHome)
                        dScorer - 6 >= 2 ->
                            events += event("$id:try", scorer, "Two-point conversion", twoPointDetail(text), newAway, newHome)
                        dOther == 2 ->
                            events += event("$id:try", other, "Defensive two-point conversion", "Returned the try for 2", newAway, newHome)
                        !tryResolved(text) -> awaitingTry = true
                    }
                }
            } else if (kind == "field-goal" || typeText.contains("Field Goal")) {
                events += event(id, scorer, "Field goal", fieldGoalDetail(text), newAway, newHome)
            } else if (kind == "safety" || typeText.contains("Safety")) {
                events += event(id, scorer, "Safety", text, newAway, newHome)
            } else {
                events += event(id, scorer, typeText.ifEmpty { "Score" }, text, newAway, newHome)
            }
            prevAway = newAway
            prevHome = newHome
        }
        // Only the newest touchdown can still be waiting for its try.
        val lastIsTd = events.lastOrNull()?.key?.endsWith(":td") == true
        return Scoring(events, awaitingTry && lastIsTd)
    }

    // Has the try after a touchdown happened yet (made, missed, or not attempted)?
    private fun tryResolved(text: String): Boolean =
        text.contains("(") || text.contains("PAT") || text.contains("Two-Point", true) ||
            text.contains("Two Point", true)

    private val yardsRe = Regex("""^(.*?) (\d+) Yd (.*)$""")

    // "Derrick Henry 4 Yd Rush (Riley Patterson Kick)" -> "Derrick Henry 4 yd rush"
    fun touchdownDetail(text: String): String {
        var main = text.substringBefore(" (")
        main = main.substringBefore(" PAT ").substringBefore(" Two-Point").trim()
        val m = yardsRe.matchEntire(main) ?: return main
        val (who, yards, rest) = m.destructured
        val play = if (rest.startsWith("pass from ", ignoreCase = true)) {
            "pass from " + rest.substring("pass from ".length)
        } else {
            rest.lowercase()
        }
        return "$who $yards yd $play"
    }

    // "Riley Patterson 23 Yd Field Goal" -> "Riley Patterson, 23 yards"
    fun fieldGoalDetail(text: String): String {
        val m = Regex("""^(.*?) (\d+) Yd Field Goal""").find(text) ?: return text
        return "${m.groupValues[1]}, ${m.groupValues[2]} yards"
    }

    // "(Riley Patterson Kick)" -> "Riley Patterson"
    private fun kickDetail(text: String): String {
        val inside = text.substringAfter("(", "").substringBefore(")")
        return inside.removeSuffix(" Kick").trim().ifEmpty { "Kick is good" }
    }

    // "(Lamar Jackson Pass to Mark Andrews for Two-Point Conversion)" -> "Lamar Jackson pass to Mark Andrews"
    private fun twoPointDetail(text: String): String {
        val inside = text.substringAfter("(", "").substringBefore(")")
        return inside.substringBefore(" for Two-Point").substringBefore(" for Two Point")
            .replace(" Pass to ", " pass to ").replace(" Run", " run").trim()
    }
}
