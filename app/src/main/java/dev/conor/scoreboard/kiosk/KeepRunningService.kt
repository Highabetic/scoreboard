package dev.conor.scoreboard.kiosk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager

// Keeps the app running while the phone's screen sleeps (panel off, or too hot), so it still
// updates at night and notices when the phone has cooled down. MainActivity runs it only while
// there's wall power. Without this service Android ignores the wake lock once the screen is off.
// Android requires a notification for it, which nobody sees because the phone shows pure black.
class KeepRunningService : Service() {
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Scoreboard is running", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Scoreboard is running")
            .build())
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "scoreboard:running")
        wakeLock.acquire()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    override fun onDestroy() {
        wakeLock.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "running"

        fun set(context: Context, on: Boolean) {
            val intent = Intent(context, KeepRunningService::class.java)
            if (on) context.startForegroundService(intent) else context.stopService(intent)
        }
    }
}
