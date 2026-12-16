package dev.conor.scoreboard

import java.time.Instant

enum class League { NFL, MLB }

enum class Side { AWAY, HOME }

// A team as the feeds describe it. Logos and colors are looked up by fullName in TeamAssets.
data class TeamRef(
    val league: League,
    val fullName: String,   // "Baltimore Ravens"
    val abbr: String,       // "BAL"
    val nickname: String,   // "Ravens"
)

// ---------- Schedule ----------

enum class Phase { PRESEASON, REGULAR, POSTSEASON }

enum class GameState { UPCOMING, LIVE, FINAL, POSTPONED, CANCELLED }

data class ScheduledGame(
    val id: String,
    val start: Instant,
    val timeKnown: Boolean,          // false when the league hasn't set a kickoff time yet
    val season: Int,
    val phase: Phase,
    val state: GameState,
    val away: TeamRef,
    val home: TeamRef,
    val awayScore: Int? = null,
    val homeScore: Int? = null,
    val finalText: String = "FINAL", // "FINAL/OT" for football overtime
    val stateLabel: String? = null,  // "POSTPONED", "SUSPENDED"
    val championship: Boolean = false, // Super Bowl or World Series
)

// ---------- What one half of the screen shows ----------

sealed interface HalfState

data class FootballLive(
    val away: TeamRef,
    val home: TeamRef,
    val awayScore: Int,
    val homeScore: Int,
    val periodText: String,      // "2ND", "OT", "HALFTIME", "END 3RD"
    val clock: String?,          // "8:38"
    val possession: Side?,
    val downDistance: String?,   // "3RD & 4"
    val note: String? = null,    // "DELAYED"
) : HalfState

data class BaseballLive(
    val away: TeamRef,
    val home: TeamRef,
    val awayScore: Int,
    val homeScore: Int,
    val inningText: String,      // "▲ 5", "MID 5", "END 5"
    val showCount: Boolean,      // false between half innings
    val outs: Int,
    val onFirst: Boolean,
    val onSecond: Boolean,
    val onThird: Boolean,
    val note: String? = null,    // "DELAYED"
) : HalfState

// Not live: these cards take turns every 5 seconds.
data class NotLive(val cards: List<Card>) : HalfState

// Something went wrong or we're starting up: one line of text next to our logo.
data class Notice(val our: TeamRef, val text: String) : HalfState

sealed interface Card

data class FinalCard(
    val away: TeamRef,
    val home: TeamRef,
    val awayScore: Int,
    val homeScore: Int,
    val finalText: String,
    val result: Char,            // 'W', 'L' or 'T' for our team
    val date: Instant,
) : Card

data class UpcomingCard(
    val away: TeamRef,
    val home: TeamRef,
    val start: Instant,
    val timeKnown: Boolean,
    val preseason: Boolean,
    val overrideLabel: String? = null, // "POSTPONED" replaces NEXT / TODAY / TONIGHT
) : Card

// Off-season: our team against a mystery box, with the date of the first game.
data class SeasonStartCard(val our: TeamRef, val start: Instant) : Card

data class MessageCard(val our: TeamRef, val lines: List<String>) : Card

// ---------- Scoring ----------

// One thing that gets its own celebration screen. The key stays the same every time
// the feed is read, so each one is only celebrated once.
data class ScoringEvent(
    val key: String,
    val team: TeamRef,
    val headline: String,      // "Touchdown", "3-run home run"
    val detail: String,        // "Derrick Henry 4 yd rush"
    val away: TeamRef,
    val home: TeamRef,
    val awayScore: Int,
    val homeScore: Int,
)

// ---------- Wi-Fi setup ----------

// With joinQr and pageUrl set, the screen shows the two QR codes. Otherwise just the status line.
data class SetupScreen(
    val status: String? = null,
    val joinQr: String? = null,
    val pageUrl: String? = null,
    val ssid: String? = null,
    val countdownTo: Long = 0, // SystemClock.elapsedRealtime() when the codes go away or come back, 0 for none
    val password: String? = null, // of the temporary hotspot, never of anyone's home Wi-Fi
)
