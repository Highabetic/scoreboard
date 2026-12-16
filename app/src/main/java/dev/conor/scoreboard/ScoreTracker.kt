package dev.conor.scoreboard

// Remembers which scores have already been celebrated for the current game.
// The first time a game is seen, everything already on the board counts as seen,
// so starting the app mid-game doesn't replay old scores.
class ScoreTracker {
    private var gameId: String? = null
    private val seen = HashSet<String>()

    fun newEvents(gameId: String, events: List<ScoringEvent>): List<ScoringEvent> {
        if (gameId != this.gameId) {
            this.gameId = gameId
            seen.clear()
            events.mapTo(seen) { it.key }
            return emptyList()
        }
        val fresh = events.filter { it.key !in seen }
        fresh.mapTo(seen) { it.key }
        return fresh
    }
}
