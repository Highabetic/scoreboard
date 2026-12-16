package dev.conor.scoreboard.kiosk

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import dev.conor.scoreboard.MainActivity

// Reopens the scoreboard if it ever dies. While the app is healthy it keeps pushing this alarm
// back, so the alarm only goes off when the app is gone. The alarm lives in Android, not in the app.
object Watchdog {
    const val CHECK_IN_MS = 30_000L
    private const val NORMAL_MS = 2 * 60_000L
    private const val AFTER_CRASH_MS = 2_000L

    fun checkIn(context: Context) = set(context, NORMAL_MS)

    fun reopenSoon(context: Context) = set(context, AFTER_CRASH_MS)

    private fun set(context: Context, delayMs: Long) {
        if (!Kiosk.isOwner(context)) return
        val alarms = context.getSystemService(AlarmManager::class.java)
        // Opens the screen directly. After two quick crashes Android ignores broadcasts to an app,
        // but opening its screen still works.
        val open = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val at = SystemClock.elapsedRealtime() + delayMs
        // Not a waking alarm: in a power cut the phone should stay asleep to save the battery.
        if (Build.VERSION.SDK_INT < 31) alarms.setExact(AlarmManager.ELAPSED_REALTIME, at, open)
        else alarms.set(AlarmManager.ELAPSED_REALTIME, at, open)
    }
}
