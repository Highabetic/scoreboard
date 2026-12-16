package dev.conor.scoreboard.wifi

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import dev.conor.scoreboard.BoardModel
import dev.conor.scoreboard.SetupScreen
import dev.conor.scoreboard.TeamFeed
import dev.conor.scoreboard.kiosk.Kiosk
import java.net.Inet4Address
import java.net.NetworkInterface

// Watches the Wi-Fi. If no saved network connects for 30 seconds, it shows QR codes:
// one joins a temporary hotspot on this phone, the other opens a page to pick a network.
// The phone's own Wi-Fi is off while the hotspot runs, so every 3 minutes the codes go away for
// a moment to try the saved networks again. That way a power cut or router restart fixes itself.
// Both have a countdown on screen, so nobody is surprised when the codes change.
// Only works in kiosk mode, because Android doesn't let normal apps change Wi-Fi networks.
//
// Everything here runs on its own thread. Being connected to Wi-Fi with no internet doesn't
// count: that's "CAN'T REACH SCORES", and a new password wouldn't fix it.
@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
class WifiSetup(private val context: Context, private val board: BoardModel) {

    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val thread = HandlerThread("wifi-setup")
    private lateinit var handler: Handler

    private var offlineSince = 0L
    private var offlineChecks = 0
    private var setupSince = 0L
    private var hotspot: WifiManager.LocalOnlyHotspotReservation? = null
    private var server: SetupServer? = null
    private var message: String? = null
    @Volatile private var networks = emptyList<WifiText.Network>()

    private var testing = false // codes were asked for, so show them even though Wi-Fi works
    private var showMs = SHOW_MS

    fun start(showNow: Boolean, showSec: Int) {
        testing = showNow
        if (showSec > 0) showMs = showSec * 1000L
        thread.start()
        handler = Handler(thread.looper)
        offlineSince = SystemClock.elapsedRealtime()
        handler.post { if (showNow) beginSetup() else tick() }
    }

    fun stop() {
        if (!thread.isAlive) return
        handler.removeCallbacksAndMessages(null)
        handler.post { closeHotspot(); Kiosk.setLocation(context, false) }
        thread.quitSafely()
    }

    private fun connected(): Boolean = connectivity.allNetworks.any {
        connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            connectivity.getLinkProperties(it)?.linkAddresses?.any { a -> a.address is Inet4Address } == true
    }

    // Normal running: check every few seconds that there's Wi-Fi.
    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (connected()) {
            offlineSince = now
        } else {
            if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true
            if (offlineChecks++ % 6 == 0) wifi.startScan()
            if (now - offlineSince > WAIT_MS) {
                beginSetup()
                return
            }
        }
        handler.postDelayed(::tick, 5_000)
    }

    // ---------- Showing the QR codes ----------

    private fun beginSetup() {
        if (!Kiosk.isOwner(context)) {
            Log.w(TeamFeed.TAG, "Wi-Fi setup needs kiosk mode, skipping")
            offlineSince = SystemClock.elapsedRealtime()
            handler.postDelayed(::tick, 5_000)
            return
        }
        Log.i(TeamFeed.TAG, "Wi-Fi setup starting")
        Kiosk.setLocation(context, true)
        if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true
        board.setup = SetupScreen(status = "Getting the setup codes ready…")
        wifi.startScan()
        // The list has to be read before the hotspot starts, because the hotspot can stop scanning.
        handler.postDelayed({
            val found = wifi.scanResults.map { WifiText.Network(it.SSID, WifiText.security(it.capabilities), it.level) }
            WifiText.tidy(found).let { if (it.isNotEmpty()) networks = it }
            Log.i(TeamFeed.TAG, "Wi-Fi networks found: ${networks.size}")
            // That scan may have just brought a saved network back.
            if (connected() && !testing) finishSetup() else openHotspot()
        }, 8_000)
    }

    private fun openHotspot() {
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                    hotspot = reservation
                    handler.postDelayed(::showCodes, 2_000) // give it time to get its address
                }

                override fun onStopped() {
                    Log.w(TeamFeed.TAG, "hotspot stopped by the phone")
                    if (hotspot != null) retrySavedNetworks()
                }

                override fun onFailed(reason: Int) {
                    Log.e(TeamFeed.TAG, "hotspot failed, reason $reason")
                    retrySavedNetworks()
                }
            }, handler)
        } catch (e: Exception) {
            Log.e(TeamFeed.TAG, "hotspot couldn't start", e)
            retrySavedNetworks()
        }
    }

    private fun showCodes() {
        val config = hotspot?.wifiConfiguration ?: return retrySavedNetworks()
        val address = hotspotAddress() ?: return retrySavedNetworks()
        val ssid = config.SSID.removeSurrounding("\"")
        val password = config.preSharedKey.orEmpty().removeSurrounding("\"")
        try {
            server = SetupServer({ networks }, message) { name, pw -> handler.post { connect(name, pw) } }
                .also { it.start() }
        } catch (e: Exception) {
            Log.e(TeamFeed.TAG, "setup page couldn't start", e)
            return retrySavedNetworks()
        }
        val url = "http://$address:${SetupServer.PORT}"
        Log.i(TeamFeed.TAG, "Wi-Fi setup ready at $url")
        setupSince = SystemClock.elapsedRealtime()
        board.setup = SetupScreen(message, WifiText.joinQr(ssid, password), url, ssid,
            countdownTo = setupSince + showMs, password = password)
        handler.postDelayed(::whileShowing, 1_000)
    }

    private fun whileShowing() {
        if (connected() && !testing) return finishSetup()
        // Opening or using the setup page starts the countdown over.
        val until = maxOf(setupSince, server?.lastRequestAt ?: 0L) + showMs
        if (SystemClock.elapsedRealtime() >= until) return retrySavedNetworks()
        board.setup = board.setup?.copy(countdownTo = until)
        handler.postDelayed(::whileShowing, 1_000)
    }

    private fun hotspotAddress(): String? {
        // The phone may still be on a normal Wi-Fi network too. That address isn't the hotspot's.
        val normal = connectivity.allNetworks.mapNotNull { connectivity.getLinkProperties(it)?.interfaceName }
        val all = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
        Log.i(TeamFeed.TAG, "interfaces up: ${all.map { it.name }}, normal: $normal")
        return all
            .filter { it.name !in normal && Regex("(s?wlan|ap|softap)\\d*").matches(it.name) }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    }

    // ---------- Connecting ----------

    // Hotspot off for a bit, so the phone can look for networks it already knows.
    private fun retrySavedNetworks() {
        handler.removeCallbacksAndMessages(null) // only one thing in progress at a time
        closeHotspot()
        testing = false
        board.setup = SetupScreen(status = "Trying your saved Wi-Fi…",
            countdownTo = SystemClock.elapsedRealtime() + HOTSPOT_OFF_MS + RETRY_MS)
        handler.postDelayed({ // Wi-Fi ignores requests until the hotspot is fully off
            if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true
            wifi.configuredNetworks?.forEach { wifi.enableNetwork(it.networkId, false) }
            wifi.reconnect()
            waitForWifi(RETRY_MS, null, onSuccess = ::finishSetup, onFail = ::beginSetup)
        }, HOTSPOT_OFF_MS)
    }

    private fun connect(ssid: String, password: String) {
        handler.removeCallbacksAndMessages(null)
        // A moment for the "Connecting…" page to reach their phone before the hotspot goes away
        handler.postDelayed({
            closeHotspot()
            board.setup = SetupScreen(status = "Connecting to $ssid…")
            if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true
            handler.postDelayed({ join(ssid, password) }, 3_000)
        }, 2_000)
    }

    private fun join(ssid: String, password: String) {
        val quoted = "\"$ssid\""
        val known = networks.find { it.ssid == ssid }
        val config = WifiConfiguration().apply {
            SSID = quoted
            hiddenSSID = known == null
            when {
                password.isEmpty() -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                known?.security == WifiText.Security.WPA3_ONLY -> {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.SAE)
                    preSharedKey = "\"$password\""
                }
                else -> {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
                    preSharedKey = WifiText.quotedPassword(password)
                }
            }
        }
        val wasSaved = wifi.configuredNetworks?.any { it.SSID == quoted } == true
        val id = wifi.addNetwork(config)
        Log.i(TeamFeed.TAG, "Wi-Fi saved as network $id (already known: $wasSaved)")
        if (id == -1) {
            message = "Couldn't save $ssid. Try again."
            beginSetup()
            return
        }
        wifi.disconnect()
        wifi.enableNetwork(id, true)
        wifi.reconnect()
        waitForWifi(45_000, quoted,
            onSuccess = {
                // Picking one network switches the others off; turn them back on so all are remembered.
                wifi.configuredNetworks?.forEach { if (it.networkId != id) wifi.enableNetwork(it.networkId, false) }
                finishSetup()
            },
            onFail = {
                if (!wasSaved) wifi.removeNetwork(id)
                wifi.configuredNetworks?.forEach { wifi.enableNetwork(it.networkId, false) }
                message = "Couldn't connect to $ssid. Check the password and try again."
                beginSetup()
            })
    }

    private fun waitForWifi(ms: Long, wantSsid: String?, onSuccess: () -> Unit, onFail: () -> Unit) {
        val deadline = SystemClock.elapsedRealtime() + ms
        var checks = 0
        fun check() {
            // The phone's own scans get lazy and can miss a network that's right there. Ask for real ones.
            if (checks++ % 7 == 0) wifi.startScan()
            when {
                connected() && (wantSsid == null || wifi.connectionInfo?.ssid == wantSsid) -> onSuccess()
                SystemClock.elapsedRealtime() > deadline -> onFail()
                else -> handler.postDelayed(::check, 2_000)
            }
        }
        handler.postDelayed(::check, 2_000)
    }

    private fun finishSetup() {
        Log.i(TeamFeed.TAG, "Wi-Fi connected, setup done")
        closeHotspot()
        message = null
        testing = false
        board.setup = null
        Kiosk.setLocation(context, false)
        offlineSince = SystemClock.elapsedRealtime()
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed(::tick, 5_000)
    }

    private fun closeHotspot() {
        server?.stop()
        server = null
        val h = hotspot
        hotspot = null // cleared first, so onStopped knows this was on purpose
        h?.close()
    }

    companion object {
        private const val WAIT_MS = 30_000L // offline this long before the codes appear
        private const val HOTSPOT_OFF_MS = 4_000L
        private const val RETRY_MS = 30_000L // how long to try the saved networks
        private const val SHOW_MS = 3 * 60_000L // codes stay up this long after the last tap on the setup page
    }
}
