package dev.conor.scoreboard

// When the phone's battery gets too hot, the scoreboard says so for two minutes, then stops
// and lets the phone sleep. It starts again by itself once the battery has cooled down.
// Normal is about 34 C in a box. Android has its own protection on top of this.
object HeatRules {
    const val MESSAGE_MS = 2 * 60_000L

    // Android reports tenths of a degree C
    private const val TOO_HOT = 450
    private const val COOL_AGAIN = 400

    // Whether to rest now, given whether we already are. The gap between the two
    // temperatures stops it from flipping on and off.
    fun shouldRest(resting: Boolean, temperature: Int): Boolean = when {
        temperature !in -300..1000 -> resting // not a real reading
        resting -> temperature > COOL_AGAIN
        else -> temperature >= TOO_HOT
    }
}
