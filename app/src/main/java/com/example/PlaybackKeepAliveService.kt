package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class PlaybackKeepAliveService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var currentTitle: String = "Reproducción activa"

    companion object {
        private const val CHANNEL_ID = "wdmedia_playback_channel"
        private const val NOTIF_ID = 4102
        const val ACTION_START_OR_UPDATE = "com.example.action.PLAYBACK_KEEP_ALIVE_START"
        const val ACTION_STOP = "com.example.action.PLAYBACK_KEEP_ALIVE_STOP"
        const val EXTRA_TITLE = "extra_title"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var lastKnownTitle: String = "Reproducción activa"

        fun start(context: Context, title: String = "Reproducción activa") {
            val cleanTitle = title.ifBlank { "Reproducción activa" }
            lastKnownTitle = cleanTitle
            try {
                val intent = Intent(context.applicationContext, PlaybackKeepAliveService::class.java).apply {
                    action = ACTION_START_OR_UPDATE
                    putExtra(EXTRA_TITLE, cleanTitle)
                }
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (e: Exception) {
                DiagnosticLogger.logWarn("KEEP_ALIVE_SVC", "No se pudo iniciar ForegroundService: ${e.message}")
            }
        }

        fun updateIfRunning(context: Context, title: String? = null) {
            if (!isRunning) return
            start(context, title ?: lastKnownTitle)
        }

        fun stop(context: Context) {
            isRunning = false
            try {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, PlaybackKeepAliveService::class.java)
                )
            } catch (e: Exception) {
                DiagnosticLogger.logWarn("KEEP_ALIVE_SVC", "Error deteniendo ForegroundService: ${e.message}")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForegroundCompat()
            releaseLocks()
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        val incomingTitle = intent?.getStringExtra(EXTRA_TITLE)
        if (!incomingTitle.isNullOrBlank()) {
            currentTitle = incomingTitle
            lastKnownTitle = incomingTitle
        }

        acquireLocks()
        val notification = buildNotification(currentTitle)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            isRunning = true
        } catch (e: Exception) {
            DiagnosticLogger.logError("KEEP_ALIVE_SVC", "Error en startForeground", e)
            isRunning = false
        }
        return START_STICKY
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Reproducción en segundo plano",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Mantiene activa la reproducción de radio, TV, películas y series con la pantalla apagada"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(title: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val contentIntent = PendingIntent.getActivity(this, 0, launchIntent, piFlags)

        val remainingSec = SleepTimerManager.getRemainingSeconds()
        val contentText = if (remainingSec > 0L) {
            val mins = remainingSec / 60
            val secs = remainingSec % 60
            "$title · Apagado en ${String.format(java.util.Locale.US, "%02d:%02d", mins, secs)}"
        } else {
            "$title · Reproduciendo con pantalla apagada"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("wdmedia")
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent)
            .build()
    }

    private fun acquireLocks() {
        try {
            if (wakeLock == null) {
                val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wdmedia:PlaybackWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(6 * 60 * 60 * 1000L) // Máximo 6 horas de seguridad
            }
        } catch (e: Exception) {
            DiagnosticLogger.logWarn("KEEP_ALIVE_LOCK", "Error adquiriendo WakeLock: ${e.message}")
        }

        try {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(lockMode, "wdmedia:PlaybackWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (e: Exception) {
            DiagnosticLogger.logWarn("KEEP_ALIVE_WIFI", "Error adquiriendo WifiLock: ${e.message}")
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {}
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (_: Exception) {}
    }

    private fun stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        isRunning = false
        releaseLocks()
        super.onDestroy()
    }
}
