package dev.conor.scoreboard.kiosk

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.conor.scoreboard.MainActivity

// Android needs this to exist for the app to be Device Owner.
class AdminReceiver : DeviceAdminReceiver()

// Opens the scoreboard after a restart or an update.
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Kiosk.isOwner(context)) return
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

class ReleaseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Kiosk.release(context)
}
