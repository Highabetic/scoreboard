package dev.conor.scoreboard

import android.util.Log
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

// Polls one team's data on its own background thread and publishes it to the board.
// Each half of the screen runs independently, so one feed failing doesn't touch the other.
abstract class TeamFeed(
    private val board: BoardModel,
    private val slot: BoardModel.Slot,
    protected val our: TeamRef,
) {
    class PollResult(val half: HalfState, val celebrations: List<ScoringEvent>, val nextPollMs: Long)

    private var executor: ScheduledExecutorService? = null
    private var failures = 0
    private var lastDelayMs = 30_000L

    // Called on the background thread. Throws if the data can't be loaded.
    protected abstract fun poll(now: Instant): PollResult

    fun start() {
        if (executor != null) return
        val ex = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "feed-${our.nickname}") }
        executor = ex
        ex.execute { runOnce(ex) }
    }

    fun stop() {
        executor?.shutdownNow()
        executor = null
    }

    private fun runOnce(ex: ScheduledExecutorService) {
        val delay = try {
            val result = poll(Instant.now())
            failures = 0
            board.update(slot, result.half, result.celebrations)
            lastDelayMs = result.nextPollMs
            result.nextPollMs
        } catch (e: InterruptedException) {
            return
        } catch (e: Exception) {
            if (ex.isShutdown) return
            failures++
            Log.w(TAG, "${our.nickname} poll failed ($failures in a row)", e)
            // One blip is ignored; two in a row means the scores on screen can't be trusted.
            if (failures >= 2) board.update(slot, Notice(our, "CAN'T REACH SCORES"), emptyList())
            minOf(lastDelayMs, 30_000L)
        }
        if (!ex.isShutdown) ex.schedule({ runOnce(ex) }, delay, TimeUnit.MILLISECONDS)
    }

    companion object {
        const val TAG = "Scoreboard"
    }
}
