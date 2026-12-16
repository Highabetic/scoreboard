package dev.conor.scoreboard

import android.content.Context
import android.os.Process
import android.util.Log
import dev.conor.scoreboard.kiosk.Kiosk
import dev.conor.scoreboard.kiosk.Watchdog

// Counts crashes in a row and gets the app reopened after each one. Normal restarts and updates don't count.
object CrashCounter {
    private var installed = false

    private fun prefs(context: Context) = context.getSharedPreferences("crashes", Context.MODE_PRIVATE)

    fun count(context: Context) = prefs(context).getInt("count", 0)

    fun reset(context: Context) = prefs(context).edit().putInt("count", 0).apply()

    fun install(context: Context) {
        if (installed) return
        installed = true
        val normal = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            Log.e(TeamFeed.TAG, "crashed on ${thread.name}", error)
            // commit, not apply: the app is about to be gone
            prefs(context).edit().putInt("count", count(context) + 1).commit()
            Watchdog.reopenSoon(context)
            // Android's normal handling shows "Scoreboard keeps stopping" and freezes the app until
            // someone taps it. In kiosk mode nobody can, so quit right away instead.
            if (Kiosk.isOwner(context)) Process.killProcess(Process.myPid())
            else normal?.uncaughtException(thread, error)
        }
    }
}
