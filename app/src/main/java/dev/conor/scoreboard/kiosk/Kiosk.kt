package dev.conor.scoreboard.kiosk

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import dev.conor.scoreboard.MainActivity
import dev.conor.scoreboard.TeamFeed

// Kiosk mode. It only does anything once this app is the phone's Device Owner, set one time from a PC:
//   adb shell dpm set-device-owner dev.conor.scoreboard/.kiosk.AdminReceiver
// To undo it (the app stays installed, the phone goes back to normal):
//   adb shell am broadcast -n dev.conor.scoreboard/.kiosk.ReleaseReceiver
object Kiosk {
    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)
    private fun admin(context: Context) = ComponentName(context, AdminReceiver::class.java)

    fun isOwner(context: Context) = dpm(context).isDeviceOwnerApp(context.packageName)

    // Safe to call every time the app opens.
    fun lockDown(activity: Activity) {
        if (!isOwner(activity)) return
        val dpm = dpm(activity)
        val admin = admin(activity)
        attempt("lock task") {
            dpm.setLockTaskPackages(admin, arrayOf(activity.packageName))
            dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
        }
        attempt("home screen") {
            val home = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            dpm.addPersistentPreferredActivity(admin, home, ComponentName(activity, MainActivity::class.java))
        }
        attempt("no lock screen") { dpm.setKeyguardDisabled(admin, true) }
        attempt("no error popups") { dpm.addUserRestriction(admin, UserManager.DISALLOW_SYSTEM_ERROR_DIALOGS) }
        attempt("no status bar") { dpm.setStatusBarDisabled(admin, true) }
        attempt("location permission") {
            dpm.setPermissionGrantState(admin, activity.packageName,
                Manifest.permission.ACCESS_FINE_LOCATION, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
        }
        attempt("start lock task") {
            val am = activity.getSystemService(ActivityManager::class.java)
            if (am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE) activity.startLockTask()
        }
    }

    // Android refuses to list Wi-Fi networks or start a hotspot while location is off,
    // so Wi-Fi setup switches it on and then back off.
    @Suppress("DEPRECATION")
    fun setLocation(context: Context, on: Boolean) {
        if (!isOwner(context)) return
        attempt("location $on") {
            val mode = if (on) Settings.Secure.LOCATION_MODE_HIGH_ACCURACY else Settings.Secure.LOCATION_MODE_OFF
            dpm(context).setSecureSetting(admin(context), Settings.Secure.LOCATION_MODE, mode.toString())
        }
    }

    // Samsung keeps the phone awake for as long as HDMI is connected, so waiting for it to
    // fall asleep doesn't work.
    fun sleepNow(context: Context) {
        if (isOwner(context)) attempt("sleep now") { dpm(context).lockNow() }
    }

    @Suppress("DEPRECATION")
    fun release(context: Context) {
        if (!isOwner(context)) return
        val dpm = dpm(context)
        val admin = admin(context)
        attempt("error popups back") { dpm.clearUserRestriction(admin, UserManager.DISALLOW_SYSTEM_ERROR_DIALOGS) }
        attempt("status bar back") { dpm.setStatusBarDisabled(admin, false) }
        attempt("lock screen back") { dpm.setKeyguardDisabled(admin, false) }
        attempt("home screen back") { dpm.clearPackagePersistentPreferredActivities(admin, context.packageName) }
        attempt("lock task off") { dpm.setLockTaskPackages(admin, emptyArray()) }
        attempt("give up Device Owner") { dpm.clearDeviceOwnerApp(context.packageName) }
        Log.i(TeamFeed.TAG, "kiosk released, still owner: ${isOwner(context)}")
    }

    // One setting failing must never stop the scoreboard from showing.
    private fun attempt(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.e(TeamFeed.TAG, "kiosk: $what failed", e)
        }
    }
}
