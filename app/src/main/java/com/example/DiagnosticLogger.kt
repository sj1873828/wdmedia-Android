package com.example

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Choreographer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Motor privado de diagnóstico y monitoreo de rendimiento para wdMedia.
 * - Desactivado por defecto (cero escritura y cero monitoreo cuando está apagado).
 * - Registra errores, excepciones no controladas, fallos de corrutinas,
 *   bloqueos del hilo principal (Watchdog / riesgo ANR), frames lentos/congelados (Choreographer),
 *   uso de memoria y uso aproximado de CPU del proceso.
 * - Sanitiza credenciales, tokens y claves privadas antes de escribir.
 */
object DiagnosticLogger {
    private const val PREFS_NAME = "wdmedia_prefs"
    private const val KEY_LOGS_ENABLED = "logs_enabled"
    private const val LOG_DIR_NAME = "diagnostics"
    private const val LOG_FILE_NAME = "wdmedia_diagnostics.log"
    private const val MAX_LOG_BYTES = 512 * 1024L
    private const val TRIM_TARGET_BYTES = 256 * 1024L

    private const val WATCHDOG_INTERVAL_MS = 500L
    private const val FREEZE_THRESHOLD_MS = 1500L
    private const val ANR_RISK_THRESHOLD_MS = 4500L
    private const val CPU_SAMPLE_INTERVAL_MS = 10_000L
    private const val SNAPSHOT_INTERVAL_MS = 30_000L
    private const val SLOW_FRAME_MS = 34L
    private const val FROZEN_FRAME_MS = 200L

    private lateinit var appContext: Context
    @Volatile
    private var initialized = false
    @Volatile
    private var enabled = false

    private val fileLock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wdmedia-diag-io").apply { isDaemon = true }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val foregroundCount = AtomicInteger(0)

    // Contexto actual (lectura lock-free desde watchdog / IO)
    @Volatile var activeScreen: String = "Home"
    @Volatile var recentAction: String = "app_start"
    @Volatile var currentOperation: String = "idle"
    @Volatile private var lastOperationStartMs: Long = 0L

    // Watchdog state
    @Volatile private var lastMainTickMs: Long = 0L
    @Volatile private var watchdogRunning = false
    private var watchdogThread: Thread? = null
    private var previousUncaughtHandler: Thread.UncaughtExceptionHandler? = null

    // Frame jank state (main thread only)
    private var choreographerActive = false
    private var lastFrameNanos = 0L
    private var slowFrameWindowStartMs = 0L
    private var slowFrameCount = 0
    private var slowFrameMaxMs = 0L

    private val dateFormatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    private val mainHeartbeatRunnable = object : Runnable {
        override fun run() {
            if (!enabled || foregroundCount.get() <= 0) return
            lastMainTickMs = SystemClock.elapsedRealtime()
            mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!enabled || !choreographerActive || foregroundCount.get() <= 0) {
                choreographerActive = false
                lastFrameNanos = 0L
                return
            }
            if (lastFrameNanos > 0L) {
                val frameDurationMs = (frameTimeNanos - lastFrameNanos) / 1_000_000L
                if (frameDurationMs >= FROZEN_FRAME_MS) {
                    val mem = readMemoryBrief()
                    logAsync(
                        "PERF",
                        "FROZEN_FRAME",
                        "Frame congelado ${frameDurationMs}ms | screen=$activeScreen | action=$recentAction | op=$currentOperation | $mem"
                    )
                } else if (frameDurationMs >= SLOW_FRAME_MS) {
                    val nowMs = SystemClock.elapsedRealtime()
                    if (slowFrameWindowStartMs == 0L) slowFrameWindowStartMs = nowMs
                    slowFrameCount++
                    if (frameDurationMs > slowFrameMaxMs) slowFrameMaxMs = frameDurationMs
                    if (nowMs - slowFrameWindowStartMs >= 3000L) {
                        if (slowFrameCount >= 3) {
                            val mem = readMemoryBrief()
                            logAsync(
                                "PERF",
                                "UI_JANK",
                                "Scroll/UI entrecortado: $slowFrameCount frames lentos en 3s (max=${slowFrameMaxMs}ms) | screen=$activeScreen | action=$recentAction | op=$currentOperation | $mem"
                            )
                        }
                        slowFrameWindowStartMs = nowMs
                        slowFrameCount = 0
                        slowFrameMaxMs = 0L
                    }
                }
            }
            lastFrameNanos = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            enabled = prefs.getBoolean(KEY_LOGS_ENABLED, false)
            installUncaughtExceptionHandler()
            initialized = true
            if (enabled) {
                startMonitorsIfNeeded()
            }
        }
    }

    fun isEnabled(): Boolean = enabled

    fun setEnabled(enable: Boolean) {
        if (!initialized) return
        val changed = (enabled != enable)
        enabled = enable
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LOGS_ENABLED, enable)
            .apply()

        if (enable) {
            if (changed) {
                logAsync(
                    "INFO",
                    "LOGGER",
                    "=== LOGS HABILITADOS (se continúa el registro actual; rotación automática a 512 KB) | screen=$activeScreen ==="
                )
            }
            startMonitorsIfNeeded()
        } else {
            stopMonitors()
        }
    }

    fun onActivityStarted(screenName: String) {
        activeScreen = screenName
        val count = foregroundCount.incrementAndGet()
        if (enabled && count >= 1) {
            startMonitorsIfNeeded()
        }
    }

    fun onActivityResumed(screenName: String) {
        activeScreen = screenName
        if (enabled && foregroundCount.get() > 0) {
            startFrameMonitorOnMain()
        }
    }

    fun onActivityPaused() {
        stopFrameMonitorOnMain()
    }

    fun onActivityStopped() {
        val count = foregroundCount.decrementAndGet().coerceAtLeast(0)
        if (count == 0) {
            foregroundCount.set(0)
            stopMonitors()
        }
    }

    fun updateContext(screen: String? = null, action: String? = null, operation: String? = null) {
        if (!screen.isNullOrBlank()) activeScreen = screen.take(80)
        if (!action.isNullOrBlank()) recentAction = action.take(80)
        if (!operation.isNullOrBlank()) currentOperation = operation.take(120)
    }

    fun logInfo(tag: String, message: String) {
        if (!enabled) return
        logAsync("INFO", tag, message)
    }

    fun logWarn(tag: String, message: String) {
        if (!enabled) return
        logAsync("WARN", tag, message)
    }

    fun logError(tag: String, message: String, throwable: Throwable? = null) {
        if (!enabled) return
        val fullMsg = if (throwable != null) {
            "$message\n${stackTraceToString(throwable)}"
        } else {
            message
        }
        logAsync("ERROR", tag, fullMsg)
    }

    fun logPerf(tag: String, durationMs: Long, detail: String) {
        if (!enabled) return
        val mem = readMemoryBrief()
        logAsync(
            "PERF",
            tag,
            "${durationMs}ms | $detail | screen=$activeScreen | action=$recentAction | op=$currentOperation | $mem"
        )
    }

    fun logOpStart(opName: String, detail: String = ""): Long {
        currentOperation = opName
        lastOperationStartMs = SystemClock.elapsedRealtime()
        if (enabled) {
            val extra = if (detail.isNotBlank()) " | $detail" else ""
            logAsync("OP_START", opName, "Iniciando$extra | screen=$activeScreen | action=$recentAction")
        }
        return lastOperationStartMs
    }

    fun logOpEnd(opName: String, startMs: Long, detail: String = "") {
        val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
        if (currentOperation == opName) {
            currentOperation = "idle"
        }
        if (enabled) {
            val extra = if (detail.isNotBlank()) " | $detail" else ""
            val level = if (elapsed >= 1000L) "WARN" else "OP_END"
            logAsync(level, opName, "Finalizado en ${elapsed}ms$extra | screen=$activeScreen | ${readMemoryBrief()}")
        }
    }

    fun logOpError(opName: String, startMs: Long, throwable: Throwable, detail: String = "") {
        val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
        if (currentOperation == opName) {
            currentOperation = "idle"
        }
        if (!enabled) return
        val extra = if (detail.isNotBlank()) " | $detail" else ""
        logAsync(
            "ERROR",
            opName,
            "Error tras ${elapsed}ms$extra | screen=$activeScreen | action=$recentAction\n${stackTraceToString(throwable)}"
        )
    }

    fun onTrimMemory(level: Int) {
        if (!enabled) return
        val levelName = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "RUNNING_CRITICAL"
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "RUNNING_LOW"
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "RUNNING_MODERATE"
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "UI_HIDDEN"
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "COMPLETE"
            ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "MODERATE"
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "BACKGROUND"
            else -> "LEVEL_$level"
        }
        logAsync("MEM_TRIM", "SYSTEM_MEM", "onTrimMemory=$levelName | screen=$activeScreen | op=$currentOperation | ${readMemoryBrief()}")
    }

    fun coroutineExceptionHandler(tag: String): CoroutineExceptionHandler =
        CoroutineExceptionHandler { _, throwable ->
            if (throwable is CancellationException) return@CoroutineExceptionHandler
            logError("COROUTINE_$tag", "Excepción en corrutina (screen=$activeScreen, op=$currentOperation)", throwable)
        }

    fun readAllLogs(): String {
        if (!initialized) return ""
        synchronized(fileLock) {
            val file = getLogFile()
            if (!file.exists() || file.length() == 0L) return ""
            return try {
                file.readText(Charsets.UTF_8)
            } catch (e: Exception) {
                ""
            }
        }
    }

    fun getStatusJson(): String {
        if (!initialized) return "{}"
        synchronized(fileLock) {
            val file = getLogFile()
            val exists = file.exists()
            val sizeBytes = if (exists) file.length() else 0L
            val lines = if (exists && sizeBytes > 0L) {
                try {
                    file.useLines { seq -> seq.count() }
                } catch (e: Exception) {
                    0
                }
            } else 0
            return JSONObject().apply {
                put("enabled", enabled)
                put("hasLogs", sizeBytes > 0L)
                put("sizeBytes", sizeBytes)
                put("lineCount", lines)
                put("maxBytes", MAX_LOG_BYTES)
            }.toString()
        }
    }

    fun copyLogsToClipboard(context: Context): String {
        val text = readAllLogs()
        if (text.isBlank()) return "EMPTY"
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            // Si es muy largo para un solo binder transaction, conservamos los últimos 200 KB más recientes
            val clipped = if (text.length > 200_000) {
                "...[recortado por tamaño de portapapeles]...\n" + text.takeLast(200_000)
            } else {
                text
            }
            cm.setPrimaryClip(ClipData.newPlainText("wdMedia Logs", clipped))
            "OK"
        } catch (e: Exception) {
            "ERROR:${e.message}"
        }
    }

    fun clearLogs(): Boolean {
        if (!initialized) return false
        synchronized(fileLock) {
            return try {
                val file = getLogFile()
                if (file.exists()) {
                    file.delete()
                }
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    private fun installUncaughtExceptionHandler() {
        previousUncaughtHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                if (enabled) {
                    val msg = "EXCEPCIÓN NO CONTROLADA en hilo '${thread.name}' | screen=$activeScreen | action=$recentAction | op=$currentOperation | ${readMemoryBrief()}\n${stackTraceToString(throwable)}"
                    writeEntrySync("FATAL", "UNCAUGHT_EXCEPTION", msg)
                }
            } catch (_: Throwable) {
                // No impedir nunca el manejo estándar del crash
            } finally {
                previousUncaughtHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun startMonitorsIfNeeded() {
        if (!enabled || foregroundCount.get() <= 0) return
        mainHandler.post {
            lastMainTickMs = SystemClock.elapsedRealtime()
            mainHandler.removeCallbacks(mainHeartbeatRunnable)
            mainHandler.postDelayed(mainHeartbeatRunnable, WATCHDOG_INTERVAL_MS)
            startFrameMonitorOnMain()
        }
        startWatchdogThread()
    }

    private fun stopMonitors() {
        watchdogRunning = false
        watchdogThread?.interrupt()
        watchdogThread = null
        mainHandler.post {
            mainHandler.removeCallbacks(mainHeartbeatRunnable)
            stopFrameMonitorOnMain()
        }
    }

    private fun startFrameMonitorOnMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startFrameMonitorOnMain() }
            return
        }
        if (!enabled || choreographerActive || foregroundCount.get() <= 0) return
        choreographerActive = true
        lastFrameNanos = 0L
        slowFrameWindowStartMs = 0L
        slowFrameCount = 0
        slowFrameMaxMs = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopFrameMonitorOnMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopFrameMonitorOnMain() }
            return
        }
        choreographerActive = false
        lastFrameNanos = 0L
        try {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        } catch (_: Exception) {}
    }

    private fun startWatchdogThread() {
        if (watchdogRunning && watchdogThread?.isAlive == true) return
        watchdogRunning = true
        lastMainTickMs = SystemClock.elapsedRealtime()
        val t = Thread({
            var reportedFreezeTick = -1L
            var reportedAnrTick = -1L
            var stallStartTick = -1L
            var lastCpuSampleWallMs = SystemClock.elapsedRealtime()
            var lastProcessCpuMs = Process.getElapsedCpuTime()
            var lastSnapshotMs = lastCpuSampleWallMs
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

            while (watchdogRunning && enabled && foregroundCount.get() > 0) {
                try {
                    Thread.sleep(WATCHDOG_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    if (!watchdogRunning || !enabled) break
                }

                if (!watchdogRunning || !enabled || foregroundCount.get() <= 0) break

                val nowMs = SystemClock.elapsedRealtime()
                val tick = lastMainTickMs
                val stallElapsed = nowMs - tick

                if (stallStartTick > 0L && tick > stallStartTick) {
                    val totalBlocked = nowMs - stallStartTick
                    writeEntrySync(
                        "WARN",
                        "WATCHDOG_RECOVERED",
                        "Hilo principal recuperado tras bloqueo (~${totalBlocked}ms) | screen=$activeScreen | action=$recentAction | op=$currentOperation"
                    )
                    stallStartTick = -1L
                    reportedFreezeTick = -1L
                    reportedAnrTick = -1L
                }

                if (stallElapsed >= ANR_RISK_THRESHOLD_MS && reportedAnrTick != tick) {
                    reportedAnrTick = tick
                    reportedFreezeTick = tick
                    stallStartTick = tick
                    val mainTrace = captureMainThreadStackTrace()
                    val mem = readMemoryBrief()
                    writeEntrySync(
                        "ERROR",
                        "ANR_RISK_WATCHDOG",
                        "POSIBLE ANR: hilo principal bloqueado ${stallElapsed}ms | screen=$activeScreen | action=$recentAction | op=$currentOperation | $mem\n$mainTrace"
                    )
                } else if (stallElapsed >= FREEZE_THRESHOLD_MS && reportedFreezeTick != tick) {
                    reportedFreezeTick = tick
                    stallStartTick = tick
                    val mainTrace = captureMainThreadStackTrace()
                    val mem = readMemoryBrief()
                    writeEntrySync(
                        "WARN",
                        "MAIN_THREAD_FREEZE",
                        "Congelamiento detectado: hilo principal bloqueado ${stallElapsed}ms | screen=$activeScreen | action=$recentAction | op=$currentOperation | $mem\n$mainTrace"
                    )
                }

                // Muestreo periódico de CPU y memoria cada 10s
                if (nowMs - lastCpuSampleWallMs >= CPU_SAMPLE_INTERVAL_MS) {
                    val wallDelta = (nowMs - lastCpuSampleWallMs).coerceAtLeast(1L)
                    val curCpuMs = Process.getElapsedCpuTime()
                    val cpuDelta = (curCpuMs - lastProcessCpuMs).coerceAtLeast(0L)
                    val cpuPct = ((cpuDelta.toDouble() / wallDelta.toDouble()) / cores.toDouble()) * 100.0
                    lastCpuSampleWallMs = nowMs
                    lastProcessCpuMs = curCpuMs

                    val rt = Runtime.getRuntime()
                    val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
                    val maxMb = (rt.maxMemory() / (1024L * 1024L)).coerceAtLeast(1L)
                    val heapPct = ((usedMb * 100L) / maxMb).toInt()
                    val sysLowMem = isSystemLowMemory()

                    if (cpuPct >= 70.0 || heapPct >= 75 || sysLowMem) {
                        writeEntrySync(
                            "WARN",
                            "RESOURCE_PRESSURE",
                            String.format(
                                Locale.US,
                                "Alto consumo: CPU=%.1f%% (%d cores) | Heap=%dMB/%dMB (%d%%) | lowMem=%s | screen=%s | action=%s | op=%s",
                                cpuPct, cores, usedMb, maxMb, heapPct, sysLowMem, activeScreen, recentAction, currentOperation
                            )
                        )
                        lastSnapshotMs = nowMs
                    } else if (nowMs - lastSnapshotMs >= SNAPSHOT_INTERVAL_MS) {
                        writeEntrySync(
                            "INFO",
                            "HEALTH_SNAPSHOT",
                            String.format(
                                Locale.US,
                                "CPU=%.1f%% | Heap=%dMB/%dMB (%d%%) | screen=%s | op=%s",
                                cpuPct, usedMb, maxMb, heapPct, activeScreen, currentOperation
                            )
                        )
                        lastSnapshotMs = nowMs
                    }
                }
            }
        }, "wdmedia-watchdog").apply { isDaemon = true }
        watchdogThread = t
        t.start()
    }

    private fun captureMainThreadStackTrace(): String {
        return try {
            val mainThread = Looper.getMainLooper().thread
            val frames = mainThread.stackTrace
            val sb = StringBuilder("MainThread StackTrace:")
            val limit = frames.size.coerceAtMost(35)
            for (i in 0 until limit) {
                sb.append("\n  at ").append(frames[i].toString())
            }
            if (frames.size > limit) {
                sb.append("\n  ... (${frames.size - limit} frames más)")
            }
            sb.toString()
        } catch (e: Exception) {
            "MainThread StackTrace unavailable: ${e.message}"
        }
    }

    private fun readMemoryBrief(): String {
        return try {
            val rt = Runtime.getRuntime()
            val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
            val maxMb = (rt.maxMemory() / (1024L * 1024L)).coerceAtLeast(1L)
            val pct = (usedMb * 100L) / maxMb
            "mem=${usedMb}MB/${maxMb}MB(${pct}%)"
        } catch (_: Exception) {
            "mem=?"
        }
    }

    private fun isSystemLowMemory(): Boolean {
        return try {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.lowMemory
        } catch (_: Exception) {
            false
        }
    }

    private fun logAsync(level: String, tag: String, message: String) {
        if (!initialized || !enabled) return
        val timestamp = dateFormatter.get()?.format(Date()) ?: ""
        ioExecutor.execute {
            writeEntryWithTimestampSync(timestamp, level, tag, message)
        }
    }

    private fun writeEntrySync(level: String, tag: String, message: String) {
        if (!initialized || !enabled) return
        val timestamp = dateFormatter.get()?.format(Date()) ?: ""
        writeEntryWithTimestampSync(timestamp, level, tag, message)
    }

    private fun writeEntryWithTimestampSync(timestamp: String, level: String, tag: String, message: String) {
        if (!initialized || !enabled) return
        val safeMsg = sanitize(message)
        val entry = "[$timestamp] [$level] [$tag] $safeMsg\n"
        val entryBytes = entry.toByteArray(Charsets.UTF_8)

        synchronized(fileLock) {
            try {
                val file = getLogFile()
                file.parentFile?.let { if (!it.exists()) it.mkdirs() }

                if (file.exists() && file.length() + entryBytes.size > MAX_LOG_BYTES) {
                    trimLogFileLocked(file)
                }

                FileOutputStream(file, true).use { fos ->
                    fos.write(entryBytes)
                    fos.flush()
                    if (level == "FATAL") {
                        try { fos.fd.sync() } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {
                // Evitar recursión o fallo en el logger
            }
        }
    }

    private fun trimLogFileLocked(file: File) {
        try {
            val bytes = file.readBytes()
            if (bytes.size <= TRIM_TARGET_BYTES) return
            var startOffset = bytes.size - TRIM_TARGET_BYTES.toInt()
            while (startOffset < bytes.size && bytes[startOffset] != '\n'.code.toByte()) {
                startOffset++
            }
            if (startOffset < bytes.size - 1) startOffset++
            val kept = bytes.copyOfRange(startOffset.coerceAtMost(bytes.size), bytes.size)
            val header = "--- [ROTACIÓN AUTOMÁTICA: registros antiguos recortados para mantener el límite de 512 KB] ---\n".toByteArray(Charsets.UTF_8)
            FileOutputStream(file, false).use { fos ->
                fos.write(header)
                fos.write(kept)
                fos.flush()
            }
        } catch (_: Exception) {
            try { file.delete() } catch (_: Exception) {}
        }
    }

    private fun getLogFile(): File {
        val dir = File(appContext.filesDir, LOG_DIR_NAME)
        return File(dir, LOG_FILE_NAME)
    }

    private fun stackTraceToString(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString().trimEnd()
    }

    private val urlCredsRegex = Regex("""(https?://)([^:@/\s]+):([^@/\s]+)@""", RegexOption.IGNORE_CASE)
    private val authHeaderRegex = Regex("""\b(Basic|Bearer)\s+[A-Za-z0-9+/=._-]+""", RegexOption.IGNORE_CASE)
    private val secretParamRegex = Regex("""\b(pass|password|contraseña|pwd|token|secret|ssh_pass|api_key|apikey|keycontent|id_rsa)(\s*[:=]\s*)([^\s,;'"&]+)""", RegexOption.IGNORE_CASE)
    private val pemKeyRegex = Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----""")

    fun sanitize(raw: String): String {
        var out = raw
        out = pemKeyRegex.replace(out, "[PRIVATE_KEY_REDACTED]")
        out = urlCredsRegex.replace(out, "$1[REDACTED]:[REDACTED]@")
        out = authHeaderRegex.replace(out, "$1 [REDACTED]")
        out = secretParamRegex.replace(out, "$1$2[REDACTED]")
        return out
    }
}
