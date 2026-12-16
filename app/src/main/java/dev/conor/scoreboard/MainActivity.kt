package dev.conor.scoreboard

import android.app.Activity
import android.app.Presentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import dev.conor.scoreboard.kiosk.KeepRunningService
import dev.conor.scoreboard.kiosk.Kiosk
import dev.conor.scoreboard.kiosk.Watchdog
import dev.conor.scoreboard.mlb.MlbFeed
import dev.conor.scoreboard.nfl.NflFeed
import dev.conor.scoreboard.update.Updater
import dev.conor.scoreboard.wifi.WifiSetup

// With HDMI connected, the scoreboard is drawn straight onto the HDMI display (Presentation API)
// and the phone screen shows pure black at lowest brightness. The phone screen has to stay on,
// because Samsung blanks the HDMI output when it sleeps. Black AMOLED pixels are off, so this
// uses little power and can't burn in.
//
// Without HDMI, the scoreboard shows on the phone screen instead (handy with scrcpy).
//
// Testing: replay finished games instead of live data (-S restarts the app):
//   adb shell am start -S -n dev.conor.scoreboard/.MainActivity --es nflReplay 401873116 --es mlbReplay 824784
//   optional: --ei nflStepSec 15 --ei mlbStepSec 2 --ei mlbStart 400
//   HDMI: --es hdmiMode 1280x720 picks a resolution, --ez hdmiFit true keeps the shape on a
//   normal widescreen monitor (by default it's stretched for the 4:3 panel)
//   --ez wifiSetup true shows the Wi-Fi setup screen now (--ei wifiSetupSec 40 for how long), --ez updateNow true checks for an update now
class MainActivity : Activity() {

    private lateinit var displayManager: DisplayManager
    private lateinit var board: BoardModel
    private lateinit var assets: TeamAssets
    private lateinit var root: FrameLayout
    private var phoneBoard: ScoreboardView? = null
    private var presentation: BoardPresentation? = null
    private lateinit var feeds: List<TeamFeed>
    private lateinit var wifiSetup: WifiSetup
    private lateinit var updater: Updater
    private val handler = Handler(Looper.getMainLooper())
    private var pluggedIn = true

    // Resting means the scores and Wi-Fi setup are stopped and the phone is asleep. It happens
    // when the phone is too hot, and in a power cut. Each has a short wait first.
    private var tooHot = false
    private var restPlanned = false
    private var resting = false
    private val rest = Runnable {
        Log.w(TeamFeed.TAG, "resting: ${if (tooHot) "too hot" else "no wall power"}")
        resting = true
        feeds.forEach { it.stop() }
        wifiSetup.stop()
        applyPhoneScreen()
        Kiosk.sleepNow(this)
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val now = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    if (now != pluggedIn) {
                        pluggedIn = now
                        KeepRunningService.set(context, pluggedIn)
                        applyPhoneScreen()
                    }
                    checkHeat(intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE))
                    planRest()
                }
                // Someone or something pressed the power button. Wake back up, or HDMI goes dark.
                Intent.ACTION_SCREEN_OFF -> handler.postDelayed({
                    if (pluggedIn && !resting && presentation != null) wakeUp()
                }, 1_000)
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = updateDisplays()
        override fun onDisplayRemoved(displayId: Int) = updateDisplays()
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) return
            displayManager.getDisplay(displayId)?.let { Log.i(TeamFeed.TAG, "HDMI changed: ${it.mode}") }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        displayManager = getSystemService(DisplayManager::class.java)
        board = BoardModel()
        assets = TeamAssets(this)

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)

        val nflReplay = intent.getStringExtra("nflReplay")
        val mlbReplay = intent.getStringExtra("mlbReplay")
        feeds = listOf(
            NflFeed(board, nflReplay, intent.getIntExtra("nflStepSec", 15) * 1000L),
            MlbFeed(board, mlbReplay, intent.getIntExtra("mlbStepSec", 2) * 1000L, intent.getIntExtra("mlbStart", 0)),
        )
        if (nflReplay != null || mlbReplay != null) Log.i(TeamFeed.TAG, "replay: nfl=$nflReplay mlb=$mlbReplay")

        // Three crashes without a good minute in between means this version may be broken. Look for
        // a fixed version before starting the scores, since nobody at the scoreboard can do it by hand.
        CrashCounter.install(applicationContext)
        val crashes = CrashCounter.count(this)
        handler.postDelayed({ CrashCounter.reset(this) }, 60_000)
        handler.post(object : Runnable {
            override fun run() {
                Watchdog.checkIn(this@MainActivity)
                // After a crash the lock can fail to come back. Does nothing if it's already on.
                if (hasWindowFocus()) Kiosk.lockDown(this@MainActivity)
                handler.postDelayed(this, Watchdog.CHECK_IN_MS)
            }
        })
        val broken = crashes >= 3
        if (broken) {
            Log.e(TeamFeed.TAG, "crashed $crashes times in a row, checking for an update first")
            handler.postDelayed({ if (!resting) feeds.forEach { it.start() } }, 45_000)
        } else {
            feeds.forEach { it.start() }
        }

        wifiSetup = WifiSetup(this, board).also { 
            it.start(intent.getBooleanExtra("wifiSetup", false), intent.getIntExtra("wifiSetupSec", 0))
        }
        updater = Updater(applicationContext, board).also {
            it.start(checkNow = broken || intent.getBooleanExtra("updateNow", false))
        }

        KeepRunningService.set(this, pluggedIn)
        registerReceiver(powerReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        displayManager.registerDisplayListener(displayListener, null)
    }

    // Test commands can arrive while the app is already running (kiosk mode reopens it instantly).
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.extras?.isEmpty == false) {
            setIntent(intent)
            recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        Kiosk.lockDown(this)
        updateDisplays()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        unregisterReceiver(powerReceiver)
        wifiSetup.stop()
        updater.stop()
        displayManager.unregisterDisplayListener(displayListener)
        feeds.forEach { it.stop() }
        presentation?.dismiss()
        presentation = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // The navigation bar is light gray and would burn into the AMOLED screen, so hide it.
    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
    }

    private fun updateDisplays() {
        val target = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull()

        val current = presentation
        if (current != null && current.display != target) {
            current.dismiss()
            presentation = null
        }
        if (presentation == null && target != null) {
            Log.i(TeamFeed.TAG, "showing scoreboard on display ${target.displayId} (${target.name})")
            target.supportedModes.forEach { Log.i(TeamFeed.TAG, "  mode $it") }
            val p = BoardPresentation(this, target, board, assets,
                intent.getStringExtra("hdmiMode"), !intent.getBooleanExtra("hdmiFit", false))
            p.setOnDismissListener {
                if (presentation == p) presentation = null
                applyPhoneScreen()
            }
            try {
                p.show()
                presentation = p
                // The panel was just turned back on while the phone was asleep.
                if (pluggedIn && !resting && !getSystemService(PowerManager::class.java).isInteractive) wakeUp()
            } catch (e: WindowManager.InvalidDisplayException) {
                Log.e(TeamFeed.TAG, "couldn't show on HDMI", e)
            }
        }
        applyPhoneScreen()
    }

    private fun checkHeat(temperature: Int) {
        val now = HeatRules.shouldRest(tooHot, temperature)
        if (now == tooHot) return
        tooHot = now
        board.tooHot = now
        Log.w(TeamFeed.TAG, "battery at ${temperature / 10f} C, ${if (now) "too hot" else "cool again"}")
    }

    private fun planRest() {
        val needed = tooHot || !pluggedIn
        if (needed == restPlanned) return
        restPlanned = needed
        if (needed) {
            handler.postDelayed(rest, if (tooHot) HeatRules.MESSAGE_MS else POWER_CUT_WAIT_MS)
        } else if (resting) {
            wakeUp()
            recreate() // starts everything fresh
        } else {
            handler.removeCallbacks(rest) // fine again before the scores were stopped
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeUp() {
        Log.i(TeamFeed.TAG, "waking the phone's screen")
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "scoreboard:wake")
            .acquire(30_000) // long enough for the panel to come back
    }

    // With HDMI: phone stays awake, black, lowest brightness. Without: scoreboard on the phone.
    // In a power cut the phone is put to sleep, so the battery lasts as long as possible:
    // a Samsung phone that runs completely flat doesn't turn itself back on.
    private fun applyPhoneScreen() {
        val hdmi = presentation != null
        val attrs = window.attributes
        if (hdmi) {
            if (pluggedIn && !resting) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            // 0.01 rather than 0: 0 means "backlight off", which could count as the screen being off.
            attrs.screenBrightness = 0.01f
            phoneBoard?.let { root.removeView(it) }
            phoneBoard = null
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            if (phoneBoard == null) {
                phoneBoard = ScoreboardView(this, board, assets).also { root.addView(it) }
            }
        }
        window.attributes = attrs
    }

    private companion object {
        const val POWER_CUT_WAIT_MS = 60_000L // ignores flickers
    }

    private class BoardPresentation(
        context: Context,
        display: Display,
        private val board: BoardModel,
        private val assets: TeamAssets,
        private val wantedMode: String?, // "1280x720"
        private val fillPanel: Boolean,
    ) : Presentation(context, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val mode = display.supportedModes
                .filter { "${it.physicalWidth}x${it.physicalHeight}" == wantedMode }
                .maxByOrNull { it.refreshRate }
            if (mode != null) {
                window?.attributes = window?.attributes?.apply { preferredDisplayModeId = mode.modeId }
            }
            Log.i(TeamFeed.TAG, "HDMI mode now ${display.mode}, asking for ${mode ?: "no change"}")
            setContentView(ScoreboardView(context, board, assets, fillPanel))
        }
    }
}
