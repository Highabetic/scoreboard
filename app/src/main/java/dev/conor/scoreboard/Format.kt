package dev.conor.scoreboard

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Format {
    // "2:05", rounded up so it only says 0:00 when time is really up
    fun countdown(ms: Long): String {
        val s = (ms.coerceAtLeast(0) + 999) / 1000
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    private val dayDate = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)
    private val time = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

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
