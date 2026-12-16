package dev.conor.scoreboard.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import dev.conor.scoreboard.BaseballLive
import dev.conor.scoreboard.BoardModel
import dev.conor.scoreboard.BuildConfig
import dev.conor.scoreboard.FootballLive
import dev.conor.scoreboard.Http
import dev.conor.scoreboard.TeamFeed
import dev.conor.scoreboard.kiosk.Kiosk
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Once a night, looks at the newest GitHub release. If it's newer than this version, downloads it,
// checks it was signed with our key, and installs it. If any step fails, the current version stays.
// Releases are tagged v2, v3, ... to match versionCode, with the app attached as scoreboard.apk.
class Updater(private val context: Context, private val board: BoardModel) {

    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "updater") }
    private val prefs = context.getSharedPreferences("updater", Context.MODE_PRIVATE)

    fun start(checkNow: Boolean) {
        if (BuildConfig.UPDATE_REPO.isEmpty()) {
            Log.w(TeamFeed.TAG, "self-update is off: no GitHub repo set")
            return
        }
        if (checkNow) executor.execute { safeCheck() }
        executor.scheduleWithFixedDelay({
            val gameOn = board.top is FootballLive || board.bottom is BaseballLive
            if (!gameOn && UpdateRules.isDue(LocalDateTime.now(), prefs.getString("lastCheck", null)) && safeCheck()) {
                prefs.edit().putString("lastCheck", LocalDate.now().toString()).apply()
            }
        }, 1, 10, TimeUnit.MINUTES)
    }

    fun stop() {
        executor.shutdownNow()
    }

    // True if the check finished. False means try again in ten minutes.
    private fun safeCheck(): Boolean = try {
        check()
        true
    } catch (e: Exception) {
        Log.w(TeamFeed.TAG, "update check failed, keeping this version", e)
        false
    }

    private fun check() {
        val release = UpdateRules.parse(
            Http.getJson("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest"))
        Log.i(TeamFeed.TAG, "update check: have ${BuildConfig.VERSION_CODE}, newest is ${release?.version}")
        if (release == null || release.version <= BuildConfig.VERSION_CODE) return
        if (!Kiosk.isOwner(context)) throw IOException("silent install needs kiosk mode")

        val apk = File(context.cacheDir, "update.apk")
        try {
            download(release.url, apk)
            verify(apk)
            install(apk)
        } finally {
            apk.delete()
        }
    }

    private fun download(url: String, to: File) {
        if (!url.startsWith("https://")) throw IOException("not https")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} downloading update")
            val copied = conn.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
            if (conn.contentLengthLong > 0 && copied != conn.contentLengthLong) throw IOException("download cut off")
        } finally {
            conn.disconnect()
        }
    }

    // Android checks the signature too. This catches a bad file before it gets that far.
    // GET_SIGNATURES is the old way, but on Android 10 the new way comes back empty for a downloaded file.
    @Suppress("DEPRECATION")
    private fun verify(apk: File) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNATURES
        val new = pm.getPackageArchiveInfo(apk.path, flags) ?: throw IOException("not a valid app file")
        val mine = pm.getPackageInfo(context.packageName, flags)
        if (new.packageName != mine.packageName) throw IOException("wrong app: ${new.packageName}")
        if (new.longVersionCode <= mine.longVersionCode) throw IOException("not newer: ${new.longVersionCode}")
        if (signers(new).isEmpty() || signers(new) != signers(mine)) throw IOException("signed with a different key")
    }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> =
        info.signatures.orEmpty().map { it.toCharsString() }.toSet()

    private fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("scoreboard.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val result = PendingIntent.getBroadcast(context, id,
                Intent(context, InstallResultReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
            Log.i(TeamFeed.TAG, "installing update")
            session.commit(result.intentSender) // closes this app; StartReceiver opens the new version
        }
    }
}

object UpdateRules {
    class Release(val version: Int, val url: String)

    // Once per day, at 4 AM. If the scoreboard had no power or Wi-Fi then, as soon as it's back.
    fun isDue(now: LocalDateTime, lastCheck: String?) = now.hour >= 4 && lastCheck != now.toLocalDate().toString()

    fun parse(json: JSONObject): Release? {
        val version = Regex("v(\\d+)").matchEntire(json.optString("tag_name"))?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        val assets = json.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .find { it.optString("name") == "scoreboard.apk" } ?: return null
        return Release(version, apk.getString("browser_download_url"))
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        Log.i(TeamFeed.TAG, "update result $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
    }
}
