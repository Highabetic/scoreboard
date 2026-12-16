package dev.conor.scoreboard

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Format {
    private val shortDate = DateTimeFormatter.ofPattern("MMM d", Locale.US)
    private val dayDate = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)
    private val time = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun shortDate(i: Instant, zone: ZoneId): String = shortDate.format(i.atZone(zone)).uppercase()

    fun dayDate(i: Instant, zone: ZoneId): String = dayDate.format(i.atZone(zone)).uppercase()

    fun time(i: Instant, zone: ZoneId): String = time.format(i.atZone(zone)).uppercase()

    // NEXT, or TODAY / TONIGHT on game day (5 PM or later counts as tonight).
    fun upcomingLabel(start: Instant, now: Instant, zone: ZoneId): String {
        val s = start.atZone(zone)
        if (s.toLocalDate() != now.atZone(zone).toLocalDate()) return "NEXT"
        return if (s.hour >= 17) "TONIGHT" else "TODAY"
    }

    fun ordinal(n: Int): String {
        val suffix = if (n % 100 in 11..13) "TH" else when (n % 10) {
            1 -> "ST"
            2 -> "ND"
            3 -> "RD"
            else -> "TH"
        }
        return "$n$suffix"
    }
}
