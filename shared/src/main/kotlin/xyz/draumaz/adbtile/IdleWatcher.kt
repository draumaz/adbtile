package xyz.draumaz.adbtile

import android.app.AlarmManager
import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors

/** One watcher per session. All decisions run on main. Never block a tap on network accounting. */
internal class IdleWatcher(
    ctx: Context,
    private val handler: Handler,
    private val onTimer: (IdleTimer) -> Unit,
    private val expire: () -> Unit,
) {
    private val alarms = ctx.getSystemService(AlarmManager::class.java)
    private val traffic = SessionTraffic(ctx.applicationContext)
    private val worker = Executors.newSingleThreadExecutor()
    private var running = false
    private var sampling = false
    private lateinit var timer: IdleTimer
    private val poll = Runnable { sample() }
    private val timeout = Runnable { if (running) expire() }
    private val alarm = AlarmManager.OnAlarmListener { checkDeadline() }
    private val deadline = Runnable { checkDeadline() }

    fun start(initial: IdleTimer) {
        running = true
        schedule(initial)
        sample()
    }

    private fun schedule(next: IdleTimer) {
        timer = next
        onTimer(timer)
        handler.removeCallbacks(deadline)
        handler.postDelayed(deadline, (timer.deadlineElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        // Handler delays exclude deep sleep. Wake only for the deadline, never for routine polls.
        try {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, timer.deadlineElapsed, "ADB idle", alarm, handler)
        } catch (e: SecurityException) {
            alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, timer.deadlineElapsed, "ADB idle", alarm, handler)
        }
    }

    private fun checkDeadline() {
        if (!running || SystemClock.elapsedRealtime() < timer.deadlineElapsed) return
        if (!handler.hasCallbacks(timeout)) handler.postDelayed(timeout, 4_000)
        sample()
    }

    private fun sample() {
        if (!running || sampling) return
        handler.removeCallbacks(poll)
        sampling = true
        worker.execute {
            val active = runCatching { traffic.sample() }
                .onFailure { Log.w("AdbTile", "Traffic unavailable, keeping deadline", it) }
                .getOrDefault(false)
            handler.post {
                if (!running) return@post
                sampling = false
                val now = SystemClock.elapsedRealtime()
                val next = timer.afterSample(now, active)
                if (next != timer) {
                    handler.removeCallbacks(timeout)
                    schedule(next)
                }
                val remaining = timer.deadlineElapsed - now
                if (remaining <= 0) expire()
                else if (remaining > 30_000) handler.postDelayed(poll, 30_000)
            }
        }
    }

    fun stop() {
        running = false
        alarms.cancel(alarm)
        handler.removeCallbacks(poll)
        handler.removeCallbacks(deadline)
        handler.removeCallbacks(timeout)
        worker.shutdownNow()
    }
}
