package com.example

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet

object SleepTimerManager {
    const val ACTION_SLEEP_TIMER_EXPIRED = "com.example.ACTION_SLEEP_TIMER_EXPIRED"
    const val ACTION_SLEEP_TIMER_UPDATED = "com.example.ACTION_SLEEP_TIMER_UPDATED"

    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null

    @Volatile
    private var endElapsedMs: Long = 0L

    @Volatile
    private var selectedMinutes: Int = 0

    interface Listener {
        fun onSleepTimerUpdated(remainingSeconds: Long, selectedMinutes: Int)
        fun onSleepTimerExpired()
    }

    private val listeners = CopyOnWriteArraySet<Listener>()

    private val tickRunnable = object : Runnable {
        override fun run() {
            val remaining = getRemainingSeconds()
            if (remaining <= 0L) {
                if (endElapsedMs > 0L) {
                    triggerExpiration()
                }
                return
            }
            notifyUpdated(remaining)
            val ctx = appContext
            if (ctx != null && remaining % 30L == 0L) {
                PlaybackKeepAliveService.updateIfRunning(ctx)
            }
            handler.postDelayed(this, 1000L)
        }
    }

    fun registerListener(listener: Listener) {
        listeners.add(listener)
    }

    fun unregisterListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun startTimer(context: Context, minutes: Int) {
        val validMinutes = minutes.coerceIn(1, 720)
        appContext = context.applicationContext
        selectedMinutes = validMinutes
        endElapsedMs = SystemClock.elapsedRealtime() + validMinutes * 60_000L
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
        DiagnosticLogger.logInfo("SLEEP_TIMER", "Temporizador activado: ${validMinutes} min")
        PlaybackKeepAliveService.updateIfRunning(context.applicationContext)
        sendLocalBroadcast(context.applicationContext, ACTION_SLEEP_TIMER_UPDATED)
    }

    fun cancelTimer(context: Context) {
        appContext = context.applicationContext
        endElapsedMs = 0L
        selectedMinutes = 0
        handler.removeCallbacks(tickRunnable)
        DiagnosticLogger.logInfo("SLEEP_TIMER", "Temporizador desactivado")
        notifyUpdated(0L)
        PlaybackKeepAliveService.updateIfRunning(context.applicationContext)
        sendLocalBroadcast(context.applicationContext, ACTION_SLEEP_TIMER_UPDATED)
    }

    fun isActive(): Boolean = endElapsedMs > SystemClock.elapsedRealtime()

    fun getSelectedMinutes(): Int = if (isActive()) selectedMinutes else 0

    fun getRemainingSeconds(): Long {
        val end = endElapsedMs
        if (end <= 0L) return 0L
        val diff = end - SystemClock.elapsedRealtime()
        if (diff <= 0L) return 0L
        return (diff + 999L) / 1000L
    }

    private fun notifyUpdated(remaining: Long) {
        for (l in listeners) {
            try {
                l.onSleepTimerUpdated(remaining, selectedMinutes)
            } catch (_: Exception) {}
        }
    }

    private fun triggerExpiration() {
        endElapsedMs = 0L
        selectedMinutes = 0
        handler.removeCallbacks(tickRunnable)
        DiagnosticLogger.logInfo("SLEEP_TIMER", "Temporizador finalizado: cerrando reproducción y aplicación")
        val ctx = appContext
        for (l in listeners) {
            try {
                l.onSleepTimerExpired()
            } catch (_: Exception) {}
        }
        if (ctx != null) {
            sendLocalBroadcast(ctx, ACTION_SLEEP_TIMER_EXPIRED)
            PlaybackKeepAliveService.stop(ctx)
        }
    }

    private fun sendLocalBroadcast(context: Context, action: String) {
        try {
            val intent = Intent(action).apply {
                setPackage(context.packageName)
            }
            context.sendBroadcast(intent)
        } catch (_: Exception) {}
    }
}
