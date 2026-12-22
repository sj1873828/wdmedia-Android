package com.example

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Player Interno (estilo MPV) para wdMedia impulsado por Media3 ExoPlayer con compatibilidad total VLC.
 * Incluye controles modernos estilo reproductor de Android (Play/Pause/Stop/Avance/Retroceso/Zapping),
 * previsualización aleatoria de películas y primer episodio de series al 45% de duración,
 * portada flotante en la esquina inferior izquierda al reproducir, selector de aspecto, subtítulos,
 * y fallback automático a VLC en caso de incompatibilidad de códec.
 */
@OptIn(UnstableApi::class)
class InternalPlayerActivity : ComponentActivity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var playerView: PlayerView
    private var exoPlayer: ExoPlayer? = null
    private lateinit var loadingSpinner: ProgressBar
    private lateinit var osdOverlay: FrameLayout
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var titleTextView: TextView
    private lateinit var timeTextView: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseBtn: ImageButton
    private lateinit var stopBtn: ImageButton
    private lateinit var rewind10Btn: ImageButton
    private lateinit var forward10Btn: ImageButton
    private lateinit var prevItemBtn: ImageButton
    private lateinit var nextItemBtn: ImageButton
    private lateinit var topPrevBtn: TextView
    private lateinit var topNextBtn: TextView
    private lateinit var saveWatchLaterBtn: TextView
    private lateinit var previewBadge: TextView
    private lateinit var speedBtn: TextView
    private lateinit var audioTrackBtn: TextView
    private lateinit var audioBoostBtn: TextView
    private var isAudioBoostEnabled = true
    private var loudnessEnhancer: android.media.audiofx.LoudnessEnhancer? = null
    private lateinit var aspectRatioBtn: TextView
    private lateinit var subtitleBadgeBtn: TextView
    private lateinit var subtitleOverlay: TextView
    private lateinit var feedbackBadge: TextView

    // Portada flotante en esquina inferior izquierda
    private lateinit var floatingPosterContainer: FrameLayout
    private lateinit var floatingPosterImageView: ImageView

    private val handler = Handler(Looper.getMainLooper())
    private var isControlsVisible = true
    private var isUserSeeking = false
    private var currentAspectRatioMode = 0 // 0: Fit, 1: Zoom, 2: Stretch
    private var subtitlesList: List<SubtitleEntry> = emptyList()
    private var areSubtitlesEnabled = true
    data class ExternalSubtitleItem(val name: String, val url: String)
    private val availableExternalSubtitles: MutableList<ExternalSubtitleItem> = mutableListOf()
    private var selectedSubtitleUrl: String? = null
    private var activeSubtitleName: String = ""
    private var subtitleSelectionDialog: android.app.Dialog? = null
    private val speeds = listOf(1.0f, 1.1f, 1.2f, 1.3f, 1.4f, 1.5f, 1.6f, 1.7f, 1.8f, 1.9f, 2.0f)
    private var currentSpeedIndex = 0
    private var currentAudioTrackIndex = -1
    private var isExiting = false
    @Volatile private var isScreenTurnedOff = false
    private var wasPausedByUser = false
    private var pausedDueToBackground = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenTurnedOff = true
                    if (!isExiting && (exoPlayer?.playWhenReady == true || exoPlayer?.isPlaying == true)) {
                        PlaybackKeepAliveService.start(this@InternalPlayerActivity, currentTitle)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenTurnedOff = false
                }
            }
        }
    }

    private val sleepTimerListener = object : SleepTimerManager.Listener {
        override fun onSleepTimerUpdated(remainingSeconds: Long, selectedMinutes: Int) {}
        override fun onSleepTimerExpired() {
            runOnUiThread {
                if (isExiting) return@runOnUiThread
                isExiting = true
                try {
                    if (!isLiveMode) saveCurrentProgress(waitCompletion = false)
                } catch (_: Exception) {}
                try {
                    exoPlayer?.playWhenReady = false
                    exoPlayer?.stop()
                    exoPlayer?.release()
                    exoPlayer = null
                } catch (_: Exception) {}
                PlaybackKeepAliveService.stop(this@InternalPlayerActivity)
                finishAffinity()
            }
        }
    }

    // Modo Previsualización Aleatoria (45%) y Live IPTV
    data class PreviewMediaItem(
        val url: String,
        val title: String,
        val posterUrl: String,
        val group: String = "",
        val src: String = "",
        val srcName: String = ""
    )
    private var isPreviewMode = false
    private var isLiveMode = false
    private var previewModeType = ""
    private var startAtPercentage = 0f
    private var previewItemsList: MutableList<PreviewMediaItem> = mutableListOf()
    private var currentPreviewIndex = 0
    private var lastChannelUrl = ""
    private var zapMetaJson = ""
    private var liveAuthUser = ""
    private var liveAuthPass = ""

    private var currentVideoUrl = ""
    private var currentPosterUrl = ""
    private var currentTitle = ""

    data class SubtitleEntry(val startTimeMs: Long, val endTimeMs: Long, val text: String)

    private val updateProgressRunnable = object : Runnable {
        override fun run() {
            val player = exoPlayer
            if (player != null && !isUserSeeking && player.isPlaying) {
                val current = player.currentPosition
                val total = player.duration
                if (isLiveMode || player.isCurrentMediaItemLive || total <= 0) {
                    timeTextView.text = "🔴 EN DIRECTO"
                    seekBar.isEnabled = false
                } else if (total > 0) {
                    seekBar.isEnabled = true
                    seekBar.max = total.toInt()
                    seekBar.progress = current.toInt()
                    timeTextView.text = "${formatTime(current)} / ${formatTime(total)}"
                }
                updateSubtitle(current)
            }
            handler.postDelayed(this, 300)
        }
    }

    private val hideControlsRunnable = Runnable {
        hideControls()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DiagnosticLogger.init(this)
        super.onCreate(savedInstanceState)

        // Keep screen on during playback
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Sensor landscape for optimal cinema viewing
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        // Immersive edge-to-edge
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemUI()

        currentVideoUrl = intent.getStringExtra("video_url") ?: ""
        currentTitle = intent.getStringExtra("title") ?: currentVideoUrl.substringAfterLast("/")
        currentPosterUrl = intent.getStringExtra("poster_url") ?: ""
        val resumePosition = intent.getLongExtra("resume_position", 0L)
        DiagnosticLogger.updateContext(screen = "InternalPlayer:$currentTitle", action = "open_player", operation = "setup")
        DiagnosticLogger.logInfo("PLAYER", "Abriendo InternalPlayer: $currentTitle (resume=${resumePosition}ms)")

        isLiveMode = intent.getBooleanExtra("is_live", false) ||
                currentVideoUrl.contains(".m3u8", ignoreCase = true) ||
                currentVideoUrl.contains("/live/", ignoreCase = true) ||
                currentVideoUrl.contains(":94/", ignoreCase = true)

        if (isLiveMode) {
            isPreviewMode = false
            startAtPercentage = 0f
        } else {
            isPreviewMode = intent.getBooleanExtra("is_preview_mode", false)
            previewModeType = intent.getStringExtra("preview_mode_type") ?: ""
            startAtPercentage = intent.getFloatExtra("start_at_percentage", if (isPreviewMode) 45f else 0f)
        }

        lastChannelUrl = intent.getStringExtra("last_channel_url") ?: ""
        zapMetaJson = intent.getStringExtra("zap_meta_json") ?: ""
        liveAuthUser = intent.getStringExtra("auth_user") ?: ""
        liveAuthPass = intent.getStringExtra("auth_pass") ?: ""

        parsePreviewListJson(intent.getStringExtra("preview_list_json"))
        selectedSubtitleUrl = intent.getStringExtra("selected_subtitle_url")
        parseAvailableSubtitlesJson(intent.getStringExtra("available_subtitles_json"))

        buildPlayerUI()
        setContentView(rootLayout)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                exitPlayer()
            }
        })

        titleTextView.text = currentTitle.ifBlank { "Video" }

        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, screenStateReceiver, screenFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        SleepTimerManager.registerListener(sleepTimerListener)

        if (currentVideoUrl.isNotBlank()) {
            if (isLiveMode) {
                saveLiveLastChannel(
                    PreviewMediaItem(
                        url = currentVideoUrl,
                        title = currentTitle,
                        posterUrl = currentPosterUrl,
                        group = previewItemsList.getOrNull(currentPreviewIndex)?.group ?: "",
                        src = previewItemsList.getOrNull(currentPreviewIndex)?.src ?: "",
                        srcName = previewItemsList.getOrNull(currentPreviewIndex)?.srcName ?: ""
                    )
                )
            }
            PlaybackKeepAliveService.start(this, currentTitle)
            setupVideoPlayback(currentVideoUrl, resumePosition, startAtPercentage)
            loadSubtitlesIfAvailable(currentVideoUrl)
            loadFloatingPoster(currentPosterUrl)
        } else {
            Toast.makeText(this, "URL de video no válida", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newUrl = intent.getStringExtra("video_url") ?: return
        if (newUrl.isBlank()) return

        currentVideoUrl = newUrl
        currentTitle = intent.getStringExtra("title") ?: newUrl.substringAfterLast("/")
        currentPosterUrl = intent.getStringExtra("poster_url") ?: ""
        val resumePosition = intent.getLongExtra("resume_position", 0L)
        isLiveMode = intent.getBooleanExtra("is_live", false) ||
                currentVideoUrl.contains(".m3u8", ignoreCase = true) ||
                currentVideoUrl.contains("/live/", ignoreCase = true) ||
                currentVideoUrl.contains(":94/", ignoreCase = true)
        if (isLiveMode) {
            isPreviewMode = false
            startAtPercentage = 0f
            saveWatchLaterBtn.visibility = View.GONE
            topPrevBtn.text = "⏮ Canal Anterior"
            topNextBtn.text = "⏭ Canal Siguiente"
        } else {
            isPreviewMode = intent.getBooleanExtra("is_preview_mode", false)
            previewModeType = intent.getStringExtra("preview_mode_type") ?: ""
            startAtPercentage = intent.getFloatExtra("start_at_percentage", if (isPreviewMode) 45f else 0f)
        }
        lastChannelUrl = intent.getStringExtra("last_channel_url") ?: lastChannelUrl
        zapMetaJson = intent.getStringExtra("zap_meta_json") ?: zapMetaJson
        liveAuthUser = intent.getStringExtra("auth_user") ?: liveAuthUser
        liveAuthPass = intent.getStringExtra("auth_pass") ?: liveAuthPass
        parsePreviewListJson(intent.getStringExtra("preview_list_json"))
        selectedSubtitleUrl = intent.getStringExtra("selected_subtitle_url")
        availableExternalSubtitles.clear()
        parseAvailableSubtitlesJson(intent.getStringExtra("available_subtitles_json"))
        titleTextView.text = currentTitle.ifBlank { "Video" }
        wasPausedByUser = false
        pausedDueToBackground = false
        isExiting = false

        if (isLiveMode) {
            saveLiveLastChannel(
                PreviewMediaItem(
                    url = currentVideoUrl,
                    title = currentTitle,
                    posterUrl = currentPosterUrl,
                    group = previewItemsList.getOrNull(currentPreviewIndex)?.group ?: "",
                    src = previewItemsList.getOrNull(currentPreviewIndex)?.src ?: "",
                    srcName = previewItemsList.getOrNull(currentPreviewIndex)?.srcName ?: ""
                )
            )
        }
        PlaybackKeepAliveService.start(this, currentTitle)
        setupVideoPlayback(currentVideoUrl, resumePosition, startAtPercentage)
        loadSubtitlesIfAvailable(currentVideoUrl)
        loadFloatingPoster(currentPosterUrl)
    }

    private fun parsePreviewListJson(jsonStr: String?) {
        if (jsonStr.isNullOrBlank()) return
        try {
            val arr = JSONArray(jsonStr)
            previewItemsList.clear()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val u = obj.optString("url")
                val t = obj.optString("title")
                val p = obj.optString("posterUrl")
                val g = obj.optString("group")
                val s = obj.optString("src")
                val sn = obj.optString("srcName")
                if (u.isNotBlank()) {
                    previewItemsList.add(PreviewMediaItem(u, t, p, g, s, sn))
                }
            }
            // Locate current index
            val foundIdx = previewItemsList.indexOfFirst { it.url == currentVideoUrl }
            if (foundIdx >= 0) {
                currentPreviewIndex = foundIdx
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun parseAvailableSubtitlesJson(jsonStr: String?) {
        if (jsonStr.isNullOrBlank()) return
        try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("name")
                val url = obj.optString("url")
                if (url.isNotBlank()) {
                    val cleanName = if (name.isNotBlank()) name else url.substringAfterLast("/")
                    if (availableExternalSubtitles.none { it.url == url }) {
                        availableExternalSubtitles.add(ExternalSubtitleItem(cleanName, url))
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildPlayerUI() {
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        rootLayout = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(android.graphics.Color.BLACK)
        }

        // ExoPlayer PlayerView
        playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        rootLayout.addView(playerView)

        // Subtitle Overlay text (MPV style crisp white with black shadow)
        subtitleOverlay = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(115)
                leftMargin = dp(24)
                rightMargin = dp(24)
            }
            setTextColor(android.graphics.Color.WHITE)
            textSize = 20f
            setShadowLayer(6f, 2f, 2f, android.graphics.Color.BLACK)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        rootLayout.addView(subtitleOverlay)

        // Loading Progress Spinner
        loadingSpinner = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER)
            indeterminateTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#0088ff"))
        }
        rootLayout.addView(loadingSpinner)

        // Center Quick Feedback Badge (e.g. "+10s", "-10s", "Previsualización (45%)")
        feedbackBadge = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            setPadding(dp(20), dp(12), dp(20), dp(12))
            val bg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#CC10141E"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), android.graphics.Color.parseColor("#330088FF"))
            }
            background = bg
            setTextColor(android.graphics.Color.WHITE)
            textSize = 19f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        rootLayout.addView(feedbackBadge)

        // OSD Controls Overlay
        osdOverlay = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // TOP BAR
        topBar = LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(62),
                Gravity.TOP
            )
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(6))
            val topBg = GradientDrawable().apply {
                colors = intArrayOf(
                    android.graphics.Color.parseColor("#E60B0E14"),
                    android.graphics.Color.parseColor("#800B0E14"),
                    android.graphics.Color.TRANSPARENT
                )
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
            }
            background = topBg
        }

        val backBtn = ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setImageResource(android.R.drawable.ic_menu_revert)
            setColorFilter(android.graphics.Color.WHITE)
            contentDescription = "Volver"
            setOnClickListener { exitPlayer() }
        }
        applyTvFocusStyle(backBtn, isCircle = true)
        topBar.addView(backBtn)

        titleTextView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
            }
            setTextColor(android.graphics.Color.WHITE)
            textSize = 16f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        topBar.addView(titleTextView)

        previewBadge = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            }
            text = "⚡ PREVISUALIZACIÓN 45%"
            setTextColor(android.graphics.Color.parseColor("#FFCC00"))
            textSize = 11f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            val badgeBg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#33FFCC00"))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), android.graphics.Color.parseColor("#80FFCC00"))
            }
            background = badgeBg
            visibility = if (isPreviewMode) View.VISIBLE else View.GONE
            setOnClickListener { showPercentageSelectorDialog() }
        }
        applyTvFocusStyle(previewBadge)
        topBar.addView(previewBadge)

        topPrevBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            }
            text = "⏮ Anterior"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            val pBg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#33FFFFFF"))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), android.graphics.Color.parseColor("#44FFFFFF"))
            }
            background = pBg
            setOnClickListener { navigatePreview(isNext = false) }
        }
        applyTvFocusStyle(topPrevBtn)
        topBar.addView(topPrevBtn)

        topNextBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(12)
            }
            text = "⏭ Siguiente"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            val nBg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#33FFFFFF"))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), android.graphics.Color.parseColor("#44FFFFFF"))
            }
            background = nBg
            setOnClickListener { navigatePreview(isNext = true) }
        }
        applyTvFocusStyle(topNextBtn)
        topBar.addView(topNextBtn)

        saveWatchLaterBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            }
            text = "⭐ Guardar"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            val sBg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#33FFCC00"))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), android.graphics.Color.parseColor("#80FFCC00"))
            }
            background = sBg
            contentDescription = "Guardar para ver después y en últimas reproducciones"
            setOnClickListener { saveForWatchLaterAndLatestPlays() }
        }
        applyTvFocusStyle(saveWatchLaterBtn)
        if (isLiveMode) {
            saveWatchLaterBtn.visibility = View.GONE
            topPrevBtn.text = "⏮ Canal Anterior"
            topNextBtn.text = "⏭ Canal Siguiente"
        }
        topBar.addView(saveWatchLaterBtn)

        val pipBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8)
            }
            text = "📺 PiP"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            val pipBg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#0075eb"))
                cornerRadius = dp(6).toFloat()
            }
            background = pipBg
            setOnClickListener { enterPipMode() }
        }
        applyTvFocusStyle(pipBtn)
        topBar.addView(pipBtn)

        osdOverlay.addView(topBar)

        // PORTADA FLOTANTE EN ESQUINA INFERIOR IZQUIERDA (30% más grande: 118dp x 176dp)
        floatingPosterContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(118), dp(176), Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(20)
                bottomMargin = dp(130)
            }
            val posterBorder = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#CC11141E"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(2), android.graphics.Color.parseColor("#800088FF"))
            }
            background = posterBorder
            elevation = dp(12).toFloat()
            visibility = View.GONE
        }

        floatingPosterImageView = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
        }
        floatingPosterContainer.addView(floatingPosterImageView)
        osdOverlay.addView(floatingPosterContainer)

        // BOTTOM BAR (Modern Android Media Player Layout)
        bottomBar = LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(16))
            val bottomBg = GradientDrawable().apply {
                colors = intArrayOf(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.parseColor("#B30A0D14"),
                    android.graphics.Color.parseColor("#F2080A10")
                )
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
            }
            background = bottomBg
        }

        // Timeline SeekBar row with time
        val timelineRow = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        seekBar = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            progressTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#0088ff"))
            thumbTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#0088ff"))
            isFocusable = true
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        timeTextView.text = "${formatTime(progress.toLong())} / ${formatTime(exoPlayer?.duration ?: 0L)}"
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = true
                    handler.removeCallbacks(hideControlsRunnable)
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = false
                    exoPlayer?.seekTo(sb?.progress?.toLong() ?: 0L)
                    scheduleHideControls()
                }
            })
        }
        timelineRow.addView(seekBar)

        timeTextView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(12)
            }
            text = "00:00 / 00:00"
            setTextColor(android.graphics.Color.parseColor("#DDDDDD"))
            textSize = 13f
        }
        timelineRow.addView(timeTextView)
        bottomBar.addView(timelineRow)

        // CENTER PLAYBACK CONTROLS (Anterior, Retroceso -10s, Stop, Play/Pausa, Avance +10s, Siguiente)
        val centerControls = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(58)
            )
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        // Prev item button
        prevItemBtn = ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) }
            setImageResource(R.drawable.ic_player_prev)
            contentDescription = "Anterior película o serie"
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(android.graphics.Color.parseColor("#33FFFFFF"))
            }
            background = bg
            setOnClickListener { navigatePreview(isNext = false) }
        }
        applyTvFocusStyle(prevItemBtn, isCircle = true)
        centerControls.addView(prevItemBtn)

        // Rewind 10s button
        rewind10Btn = ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) }
            setImageResource(R.drawable.ic_player_rewind10)
            contentDescription = "Retroceder 10 segundos"
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(android.graphics.Color.parseColor("#33FFFFFF"))
            }
            background = bg
            setOnClickListener { seekBy(-10_000) }
        }
        applyTvFocusStyle(rewind10Btn, isCircle = true)
        centerControls.addView(rewind10Btn)

        // Stop button
        stopBtn = ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(16) }
            setImageResource(R.drawable.ic_player_stop)
            contentDescription = "Detener reproducción"
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(android.graphics.Color.parseColor("#33FFFFFF"))
            }
            background = bg
            setOnClickListener { exitPlayer() }
        }
        applyTvFocusStyle(stopBtn, isCircle = true)
        centerControls.addView(stopBtn)

        // Center Main Play/Pause Button (large glowing circular button)
        playPauseBtn = ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54)).apply { rightMargin = dp(16) }
            setImageResource(R.drawable.ic_player_pause)
            contentDescription = "Reproducir o pausar"
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(android.graphics.Color.parseColor("#0088ff"))
            }
            background = bg
            setOnClickListener { togglePlayPause() }
        }
        applyTvFocusStyle(playPauseBtn, isCircle = true, isPrimary = true)
        centerControls.addView(playPauseBtn)

        // Forward 10s button
        forward10Btn = ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) }
            setImageResource(R.drawable.ic_player_forward10)
            contentDescription = "Adelantar 10 segundos"
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(android.graphics.Color.parseColor("#33FFFFFF"))
            }
            background = bg
            setOnClickListener { seekBy(10_000) }
        }
        applyTvFocusStyle(forward10Btn, isCircle = true)
        centerControls.addView(forward10Btn)

        // Next item button
        nextItemBtn = ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setImageResource(R.drawable.ic_player_next)
            contentDescription = "Siguiente película o serie"
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(android.graphics.Color.parseColor("#33FFFFFF"))
            }
            background = bg
            setOnClickListener { navigatePreview(isNext = true) }
        }
        applyTvFocusStyle(nextItemBtn, isCircle = true)
        centerControls.addView(nextItemBtn)

        bottomBar.addView(centerControls)

        // SECONDARY ROW: [VEL] [AUDIO] [SUB] [AJUSTAR]
        val secondaryRow = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        speedBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            }
            text = "VEL: 1.0x"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            val bg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#26FFFFFF"))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
            setOnClickListener { cyclePlaybackSpeed() }
        }
        applyTvFocusStyle(speedBtn)
        secondaryRow.addView(speedBtn)

        audioTrackBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            }
            text = "AUDIO"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            val bg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#26FFFFFF"))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
            setOnClickListener { cycleAudioTrack() }
        }
        applyTvFocusStyle(audioTrackBtn)
        secondaryRow.addView(audioTrackBtn)

        audioBoostBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            }
            text = "AMP: ON"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            val bg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#26FFFFFF"))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
            setOnClickListener { toggleAudioBoost() }
        }
        applyTvFocusStyle(audioBoostBtn)
        secondaryRow.addView(audioBoostBtn)

        subtitleBadgeBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            }
            text = "SUB: SI"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            val bg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#26FFFFFF"))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
            setOnClickListener { showSubtitleSelectionDialog() }
        }
        applyTvFocusStyle(subtitleBadgeBtn)
        secondaryRow.addView(subtitleBadgeBtn)

        aspectRatioBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            text = "AJUSTAR"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            val bg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#26FFFFFF"))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
            setOnClickListener { toggleAspectRatio() }
        }
        applyTvFocusStyle(aspectRatioBtn)
        secondaryRow.addView(aspectRatioBtn)

        bottomBar.addView(secondaryRow)
        osdOverlay.addView(bottomBar)
        rootLayout.addView(osdOverlay)

        // Touch & Gesture detector for seeking and controls toggle
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                toggleControls()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val screenWidth = rootLayout.width
                if (screenWidth > 0) {
                    if (e.x < screenWidth * 0.4f) {
                        seekBy(-10_000)
                    } else if (e.x > screenWidth * 0.6f) {
                        seekBy(10_000)
                    } else {
                        togglePlayPause()
                    }
                }
                return true
            }
        })

        rootLayout.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun loadFloatingPoster(url: String) {
        if (url.isBlank()) {
            floatingPosterContainer.visibility = View.GONE
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val bmp: Bitmap? = when {
                    url.startsWith(LocalMediaRepository.LOCAL_COVER_ORIGIN) -> {
                        val coverName = url.removePrefix(LocalMediaRepository.LOCAL_COVER_ORIGIN).substringBefore('?')
                        val coverFile = java.io.File(java.io.File(filesDir, "local_covers"), coverName)
                        if (coverFile.exists()) BitmapFactory.decodeFile(coverFile.absolutePath) else null
                    }
                    url.startsWith("file://") -> {
                        val path = Uri.parse(url).path
                        if (!path.isNullOrBlank() && java.io.File(path).exists()) BitmapFactory.decodeFile(path) else null
                    }
                    url.startsWith("/") -> {
                        if (java.io.File(url).exists()) BitmapFactory.decodeFile(url) else null
                    }
                    url.startsWith("content://") -> {
                        contentResolver.openInputStream(Uri.parse(url))?.use { BitmapFactory.decodeStream(it) }
                    }
                    else -> {
                        val conn = URL(url).openConnection() as HttpURLConnection
                        conn.connectTimeout = 3000
                        conn.readTimeout = 3000
                        if (liveAuthUser.isNotBlank() || liveAuthPass.isNotBlank()) {
                            val creds = "$liveAuthUser:$liveAuthPass"
                            val encoded = Base64.encodeToString(creds.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                            conn.setRequestProperty("Authorization", "Basic $encoded")
                        }
                        if (conn.responseCode == 200) BitmapFactory.decodeStream(conn.inputStream) else null
                    }
                }
                withContext(Dispatchers.Main) {
                    if (bmp != null) {
                        floatingPosterImageView.setImageBitmap(bmp)
                        if (isControlsVisible) {
                            floatingPosterContainer.visibility = View.VISIBLE
                        }
                    } else {
                        floatingPosterContainer.visibility = View.GONE
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    floatingPosterContainer.visibility = View.GONE
                }
            }
        }
    }

    private fun setupVideoPlayback(url: String, resumePosition: Long = 0L, targetPercentage: Float = 0f) {
        loadingSpinner.visibility = View.VISIBLE
        try {
            exoPlayer?.release()
            val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(this)
                .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                .setEnableDecoderFallback(true)

            val httpDataSourceFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(15000)
            if (liveAuthUser.isNotBlank() || liveAuthPass.isNotBlank()) {
                val creds = "$liveAuthUser:$liveAuthPass"
                val encoded = Base64.encodeToString(creds.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                httpDataSourceFactory.setDefaultRequestProperties(mapOf("Authorization" to "Basic $encoded"))
            }
            val dataSourceFactory = DefaultDataSource.Factory(this, httpDataSourceFactory)
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(if (isLiveMode) C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()

            val player = ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                .build()
            player.setAudioAttributes(audioAttributes, true)
            player.setWakeMode(C.WAKE_MODE_NETWORK)
            exoPlayer = player
            playerView.player = player
            playerView.keepScreenOn = true

            val resolvedUri = if (url.startsWith("/")) Uri.fromFile(java.io.File(url)) else Uri.parse(url)
            val mediaItem = MediaItem.fromUri(resolvedUri)
            player.setMediaItem(mediaItem)

            var hasAppliedInitialSeek = false

            player.addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    applyLoudnessEnhancer(audioSessionId)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_BUFFERING -> {
                            loadingSpinner.visibility = View.VISIBLE
                        }
                        Player.STATE_READY -> {
                            loadingSpinner.visibility = View.GONE
                            applyLoudnessEnhancer(player.audioSessionId)
                            val total = player.duration
                            if (isLiveMode || player.isCurrentMediaItemLive || total <= 0) {
                                timeTextView.text = "🔴 EN DIRECTO"
                                seekBar.isEnabled = false
                            } else {
                                seekBar.isEnabled = true
                                seekBar.max = total.toInt()
                                if (!hasAppliedInitialSeek) {
                                    hasAppliedInitialSeek = true
                                    if (targetPercentage > 0f) {
                                        val targetMs = (total * (targetPercentage / 100f)).toLong()
                                        player.seekTo(targetMs)
                                        showFeedback("Previsualización (${targetPercentage.toInt()}%)")
                                    } else if (resumePosition > 2000L) {
                                        player.seekTo(resumePosition)
                                        showFeedback("Reanudando en ${formatTime(resumePosition)}")
                                    }
                                }
                                timeTextView.text = "${formatTime(player.currentPosition)} / ${formatTime(total)}"
                            }
                            handler.post(updateProgressRunnable)
                        }
                        Player.STATE_ENDED -> {
                            playPauseBtn.setImageResource(R.drawable.ic_player_play)
                            showControls()
                            PlaybackKeepAliveService.stop(this@InternalPlayerActivity)
                        }
                        Player.STATE_IDLE -> {}
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) {
                        wasPausedByUser = false
                        playPauseBtn.setImageResource(R.drawable.ic_player_pause)
                        PlaybackKeepAliveService.start(this@InternalPlayerActivity, currentTitle)
                        scheduleHideControls()
                    } else {
                        playPauseBtn.setImageResource(R.drawable.ic_player_play)
                        showControls()
                        if (wasPausedByUser) {
                            PlaybackKeepAliveService.stop(this@InternalPlayerActivity)
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    loadingSpinner.visibility = View.GONE
                    val isAudioErr = error.errorCodeName.contains("AUDIO", ignoreCase = true) ||
                            error.errorCodeName.contains("DECODER", ignoreCase = true) ||
                            error.errorCodeName.contains("CODEC", ignoreCase = true)
                    DiagnosticLogger.logError("PLAYER_EXO", "Error ExoPlayer (${error.errorCodeName}) en $currentTitle", error)
                    val msg = if (isAudioErr) {
                        "Incompatibilidad de códec de audio (${error.errorCodeName})"
                    } else {
                        "Error de reproducción (${error.errorCodeName})"
                    }
                    showFeedback(msg)
                    Toast.makeText(
                        this@InternalPlayerActivity,
                        "$msg. Puedes cambiar pista de audio o pasar al siguiente.",
                        Toast.LENGTH_LONG
                    ).show()
                    showControls()
                }
            })

            player.prepare()
            player.playWhenReady = true
            playPauseBtn.setImageResource(R.drawable.ic_player_pause)
            PlaybackKeepAliveService.start(this, currentTitle)
            scheduleHideControls()
        } catch (e: Exception) {
            DiagnosticLogger.logError("PLAYER_SETUP", "Error inicializando ExoPlayer para $currentTitle", e)
            e.printStackTrace()
            loadingSpinner.visibility = View.GONE
            Toast.makeText(this, "Error al inicializar reproductor: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun navigatePreview(isNext: Boolean) {
        if (previewItemsList.isEmpty()) {
            showFeedback("No hay más elementos en la lista")
            return
        }
        if (isNext) {
            currentPreviewIndex = (currentPreviewIndex + 1) % previewItemsList.size
        } else {
            currentPreviewIndex = if (currentPreviewIndex > 0) currentPreviewIndex - 1 else previewItemsList.size - 1
        }
        val item = previewItemsList[currentPreviewIndex]
        currentVideoUrl = item.url
        currentTitle = item.title
        currentPosterUrl = item.posterUrl

        titleTextView.text = currentTitle
        val tag = if (isLiveMode) "Canal" else (if (isNext) "Siguiente" else "Anterior")
        showFeedback(if (isNext) "⏭ $tag: $currentTitle" else "⏮ $tag: $currentTitle")

        // Reset Guardar button for the new movie
        val density = resources.displayMetrics.density
        val sBg = GradientDrawable().apply {
            setColor(android.graphics.Color.parseColor("#33FFCC00"))
            cornerRadius = (6 * density).toInt().toFloat()
            setStroke((1 * density).toInt(), android.graphics.Color.parseColor("#80FFCC00"))
        }
        saveWatchLaterBtn.background = sBg
        saveWatchLaterBtn.text = "⭐ Guardar"

        loadFloatingPoster(currentPosterUrl)
        if (isLiveMode) {
            saveLiveLastChannel(item)
        }
        setupVideoPlayback(currentVideoUrl, 0L, if (isLiveMode) 0f else 45f)
        loadSubtitlesIfAvailable(currentVideoUrl)
    }

    private fun saveLiveLastChannel(item: PreviewMediaItem) {
        try {
            val chObj = JSONObject().apply {
                put("name", item.title)
                put("url", item.url)
                put("logo", if (item.posterUrl.isBlank()) JSONObject.NULL else item.posterUrl)
                put("group", item.group)
                put("src", item.src)
                put("srcName", item.srcName)
            }
            val zapObj = try {
                if (zapMetaJson.isNotBlank()) JSONObject(zapMetaJson) else JSONObject().put("tab", "favs")
            } catch (e: Exception) {
                JSONObject().put("tab", "favs")
            }
            val root = JSONObject().apply {
                put("channel", chObj)
                put("zap", zapObj)
            }
            WebDavClientHelper.saveLastChannelAsync(
                context = applicationContext,
                rawUrl = lastChannelUrl,
                jsonBody = root.toString(),
                authUser = liveAuthUser,
                authPass = liveAuthPass
            )
        } catch (e: Exception) {
            DiagnosticLogger.logError("PLAYER_LIVE_SAVE", "Error preparando last_channel.json", e)
        }
    }

    private fun loadSubtitlesIfAvailable(videoUrl: String) {
        val targetSubUrl = selectedSubtitleUrl
        val lastDot = videoUrl.lastIndexOf('.')
        val baseUrlWithoutExt = if (lastDot > 0) videoUrl.substring(0, lastDot) else ""
        val candidateExts = listOf(".srt", ".vtt", ".ass", ".ssa")
        val subOpStart = DiagnosticLogger.logOpStart("SUBTITLES_LOAD", currentTitle)

        lifecycleScope.launch(Dispatchers.IO + DiagnosticLogger.coroutineExceptionHandler("SUBTITLES_LOAD")) {
            var loadedSubtitles: List<SubtitleEntry> = emptyList()
            var detectedExt = ""
            var loadedUrl = ""

            // Try selectedSubtitleUrl first if specified
            if (!targetSubUrl.isNullOrBlank()) {
                var conn: HttpURLConnection? = null
                try {
                    val urlObj = URL(targetSubUrl)
                    conn = urlObj.openConnection() as HttpURLConnection
                    conn.connectTimeout = 2500
                    conn.readTimeout = 2500
                    if (conn.responseCode == 200) {
                        val lines = readSubtitleTextSmart(conn.inputStream)
                        val ext = "." + targetSubUrl.substringAfterLast('.', "srt")
                        val parsed = parseSubtitlesByExt(lines, ext)
                        if (parsed.isNotEmpty()) {
                            loadedSubtitles = parsed
                            detectedExt = ext.replace(".", "").uppercase(Locale.ROOT)
                            loadedUrl = targetSubUrl
                        }
                    }
                } catch (e: Exception) {
                } finally {
                    try { conn?.disconnect() } catch (e: Exception) {}
                }
            }

            // If not loaded yet and baseUrlWithoutExt is available, scan matching files
            if (loadedSubtitles.isEmpty() && baseUrlWithoutExt.isNotBlank()) {
                for (ext in candidateExts) {
                    val subUrl = baseUrlWithoutExt + ext
                    var conn: HttpURLConnection? = null
                    try {
                        val urlObj = URL(subUrl)
                        conn = urlObj.openConnection() as HttpURLConnection
                        conn.connectTimeout = 2500
                        conn.readTimeout = 2500
                        if (conn.responseCode == 200) {
                            val lines = readSubtitleTextSmart(conn.inputStream)
                            val parsed = parseSubtitlesByExt(lines, ext)
                            if (parsed.isNotEmpty()) {
                                loadedSubtitles = parsed
                                detectedExt = ext.replace(".", "").uppercase(Locale.ROOT)
                                loadedUrl = subUrl
                                val name = subUrl.substringAfterLast("/")
                                if (availableExternalSubtitles.none { it.url == subUrl }) {
                                    availableExternalSubtitles.add(ExternalSubtitleItem(name, subUrl))
                                }
                                break
                            }
                        }
                    } catch (e: Exception) {
                        // Try next extension candidate
                    } finally {
                        try { conn?.disconnect() } catch (e: Exception) {}
                    }
                }
            }

            withContext(Dispatchers.Main) {
                if (loadedSubtitles.isNotEmpty()) {
                    DiagnosticLogger.logOpEnd("SUBTITLES_LOAD", subOpStart, "cargados=${loadedSubtitles.size} ($detectedExt)")
                    subtitlesList = loadedSubtitles
                    activeSubtitleName = loadedUrl.substringAfterLast("/")
                    subtitleBadgeBtn.visibility = View.VISIBLE
                    subtitleBadgeBtn.text = "SUB: $detectedExt"
                    areSubtitlesEnabled = true
                } else if (availableExternalSubtitles.isNotEmpty()) {
                    DiagnosticLogger.logOpEnd("SUBTITLES_LOAD", subOpStart, "disponibles=${availableExternalSubtitles.size}")
                    subtitleBadgeBtn.visibility = View.VISIBLE
                    subtitleBadgeBtn.text = "SUB: OPCC"
                    areSubtitlesEnabled = false
                } else {
                    DiagnosticLogger.logOpEnd("SUBTITLES_LOAD", subOpStart, "sin subtítulos")
                    subtitlesList = emptyList()
                    activeSubtitleName = ""
                    subtitleBadgeBtn.visibility = View.VISIBLE
                    subtitleBadgeBtn.text = "SUB"
                    areSubtitlesEnabled = false
                }
            }
        }
    }

    private fun readSubtitleTextSmart(inputStream: java.io.InputStream): List<String> {
        val bytes = try {
            inputStream.readBytes()
        } catch (e: Exception) {
            return emptyList()
        } finally {
            try { inputStream.close() } catch (e: Exception) {}
        }
        if (bytes.isEmpty()) return emptyList()

        var offset = 0
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            offset = 3
        }

        val length = bytes.size - offset
        if (length <= 0) return emptyList()

        var decodedText: String? = null
        try {
            val utf8Charset = java.nio.charset.Charset.forName("UTF-8")
            val utf8Decoder = utf8Charset.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            val bb = java.nio.ByteBuffer.wrap(bytes, offset, length)
            decodedText = utf8Decoder.decode(bb).toString()
        } catch (e: Exception) {
            decodedText = null
        }

        if (decodedText == null || decodedText.contains('\uFFFD')) {
            try {
                decodedText = String(bytes, offset, length, Charsets.ISO_8859_1)
            } catch (e: Exception) {
                decodedText = String(bytes, offset, length, Charsets.UTF_8)
            }
        }

        val finalText = fixDoubleEncodedUtf8(decodedText ?: "")
        return finalText.split("\r\n", "\n", "\r")
    }

    private fun fixDoubleEncodedUtf8(raw: String): String {
        if (!raw.contains("Ã") && !raw.contains("Â")) return raw
        return raw
            .replace("Ã¡", "á")
            .replace("Ã©", "é")
            .replace("Ã*", "í")
            .replace("Ã\u00AD", "í")
            .replace("Ã³", "ó")
            .replace("Ãº", "ú")
            .replace("Ã±", "ñ")
            .replace("Ã\u0081", "Á")
            .replace("Ã\u0089", "É")
            .replace("Ã\u008D", "Í")
            .replace("Ã\u0093", "Ó")
            .replace("Ã\u009A", "Ú")
            .replace("Ã\u0091", "Ñ")
            .replace("Â¿", "¿")
            .replace("Â¡", "¡")
            .replace("Ã¼", "ü")
            .replace("Ã\u009C", "Ü")
    }

    private fun parseSubtitlesByExt(lines: List<String>, ext: String): List<SubtitleEntry> {
        val lowerExt = ext.lowercase(Locale.ROOT)
        return when {
            lowerExt == ".ass" || lowerExt == ".ssa" -> parseAssOrSsa(lines)
            lowerExt == ".vtt" -> parseVtt(lines)
            else -> parseSrt(lines)
        }
    }

    private fun parseSrt(lines: List<String>): List<SubtitleEntry> {
        val entries = mutableListOf<SubtitleEntry>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.isEmpty() || line.all { it.isDigit() }) {
                i++
                continue
            }
            if (line.contains("-->")) {
                val parts = line.split("-->")
                if (parts.size == 2) {
                    val startMs = parseTimestamp(parts[0].trim())
                    val endMs = parseTimestamp(parts[1].trim())
                    i++
                    val textBuilder = StringBuilder()
                    while (i < lines.size && lines[i].trim().isNotEmpty()) {
                        val cleanText = stripFormattingTags(lines[i].trim())
                        if (cleanText.isNotEmpty()) {
                            textBuilder.append(cleanText).append("\n")
                        }
                        i++
                    }
                    val text = textBuilder.toString().trim()
                    if (startMs >= 0 && endMs >= startMs && text.isNotEmpty()) {
                        entries.add(SubtitleEntry(startMs, endMs, text))
                    }
                }
            }
            i++
        }
        return entries
    }

    private fun parseVtt(lines: List<String>): List<SubtitleEntry> {
        val entries = mutableListOf<SubtitleEntry>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.isEmpty() || line.startsWith("WEBVTT") || line.startsWith("NOTE") || line.startsWith("STYLE")) {
                i++
                continue
            }
            if (line.contains("-->")) {
                val parts = line.split("-->")
                if (parts.size == 2) {
                    val startMs = parseTimestamp(parts[0].trim().split(" ")[0])
                    val endMs = parseTimestamp(parts[1].trim().split(" ")[0])
                    i++
                    val textBuilder = StringBuilder()
                    while (i < lines.size && lines[i].trim().isNotEmpty()) {
                        val cleanText = stripFormattingTags(lines[i].trim())
                        if (cleanText.isNotEmpty()) {
                            textBuilder.append(cleanText).append("\n")
                        }
                        i++
                    }
                    val text = textBuilder.toString().trim()
                    if (startMs >= 0 && endMs >= startMs && text.isNotEmpty()) {
                        entries.add(SubtitleEntry(startMs, endMs, text))
                    }
                }
            }
            i++
        }
        return entries
    }

    private fun parseAssOrSsa(lines: List<String>): List<SubtitleEntry> {
        val entries = mutableListOf<SubtitleEntry>()
        var inEventsSection = false
        var formatIndices: Map<String, Int> = emptyMap()

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("[Events]", ignoreCase = true)) {
                inEventsSection = true
                continue
            }
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                inEventsSection = false
                continue
            }
            if (!inEventsSection) continue

            if (trimmed.startsWith("Format:", ignoreCase = true)) {
                val headers = trimmed.substringAfter(":").split(",").map { it.trim().lowercase(Locale.ROOT) }
                formatIndices = headers.mapIndexed { idx, name -> name to idx }.toMap()
                continue
            }

            if (trimmed.startsWith("Dialogue:", ignoreCase = true) || trimmed.startsWith("Comment:", ignoreCase = true)) {
                val rawContent = trimmed.substringAfter(":")
                val startIdx = formatIndices["start"] ?: 1
                val endIdx = formatIndices["end"] ?: 2
                val textIdx = formatIndices["text"] ?: 9

                val parts = rawContent.split(",", limit = (textIdx + 1).coerceAtLeast(10))
                if (parts.size > textIdx) {
                    val startMs = parseAssTimestamp(parts[startIdx].trim())
                    val endMs = parseAssTimestamp(parts[endIdx].trim())
                    val rawText = parts[textIdx].trim()
                    val cleanText = stripAssTags(rawText)

                    if (startMs >= 0 && endMs >= startMs && cleanText.isNotEmpty()) {
                        entries.add(SubtitleEntry(startMs, endMs, cleanText))
                    }
                }
            }
        }
        return entries
    }

    private fun parseAssTimestamp(ts: String): Long {
        try {
            val parts = ts.split(":")
            if (parts.size == 3) {
                val hours = parts[0].toLong()
                val minutes = parts[1].toLong()
                val secParts = parts[2].split(".")
                val seconds = secParts[0].toLong()
                val centis = if (secParts.size > 1) secParts[1].padEnd(2, '0').take(2).toLong() else 0L
                return hours * 3600_000 + minutes * 60_000 + seconds * 1000 + centis * 10
            }
        } catch (e: Exception) {}
        return -1L
    }

    private fun stripFormattingTags(text: String): String {
        return text.replace(Regex("<[^>]*>"), "").trim()
    }

    private fun stripAssTags(text: String): String {
        return text.replace(Regex("\\{\\\\[^\\}]*\\}"), "")
            .replace("\\N", "\n")
            .replace("\\n", "\n")
            .replace(Regex("<[^>]*>"), "")
            .trim()
    }

    private fun parseTimestamp(ts: String): Long {
        try {
            val parts = ts.replace(',', '.').split(':')
            if (parts.size == 3) {
                val hours = parts[0].toLong()
                val minutes = parts[1].toLong()
                val secParts = parts[2].split('.')
                val seconds = secParts[0].toLong()
                val millis = if (secParts.size > 1) secParts[1].padEnd(3, '0').take(3).toLong() else 0L
                return hours * 3600_000 + minutes * 60_000 + seconds * 1000 + millis
            }
        } catch (e: Exception) {}
        return -1L
    }

    private fun updateSubtitle(currentPositionMs: Long) {
        if (!areSubtitlesEnabled || subtitlesList.isEmpty()) {
            subtitleOverlay.visibility = View.GONE
            return
        }
        val match = subtitlesList.firstOrNull { currentPositionMs in it.startTimeMs..it.endTimeMs }
        if (match != null) {
            subtitleOverlay.text = match.text
            subtitleOverlay.visibility = View.VISIBLE
        } else {
            subtitleOverlay.visibility = View.GONE
        }
    }

    private fun togglePlayPause() {
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            wasPausedByUser = true
            player.pause()
            PlaybackKeepAliveService.stop(this)
            showFeedback("Pausa")
        } else {
            wasPausedByUser = false
            pausedDueToBackground = false
            player.play()
            PlaybackKeepAliveService.start(this, currentTitle)
            showFeedback("Reproducir")
        }
    }

    private fun seekBy(deltaMs: Long) {
        val player = exoPlayer ?: return
        val current = player.currentPosition
        val duration = player.duration
        val target = if (duration > 0) (current + deltaMs).coerceIn(0, duration) else (current + deltaMs).coerceAtLeast(0)
        player.seekTo(target)
        seekBar.progress = target.toInt()
        timeTextView.text = "${formatTime(target)} / ${formatTime(duration)}"
        showFeedback(if (deltaMs > 0) "+${deltaMs / 1000}s" else "${deltaMs / 1000}s")
        showControls()
    }

    private fun toggleAspectRatio() {
        currentAspectRatioMode = (currentAspectRatioMode + 1) % 3
        when (currentAspectRatioMode) {
            0 -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                aspectRatioBtn.text = "AJUSTAR"
                showFeedback("Aspecto: Ajustar (Fit)")
            }
            1 -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                aspectRatioBtn.text = "ZOOM"
                showFeedback("Aspecto: Zoom (Llenar)")
            }
            2 -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                aspectRatioBtn.text = "ESTIRAR"
                showFeedback("Aspecto: Estirar (Stretch)")
            }
        }
    }

    private fun showFeedback(text: String) {
        feedbackBadge.text = text
        feedbackBadge.visibility = View.VISIBLE
        handler.removeCallbacksAndMessages("feedback")
        handler.postAtTime({
            feedbackBadge.visibility = View.GONE
        }, "feedback", SystemClock.uptimeMillis() + 1300)
    }

    private fun toggleControls() {
        if (isControlsVisible) hideControls() else showControls()
    }

    private fun showControls() {
        isControlsVisible = true
        osdOverlay.visibility = View.VISIBLE
        if (currentPosterUrl.isNotBlank()) {
            floatingPosterContainer.visibility = View.VISIBLE
        }
        hideSystemUI()
        scheduleHideControls()
    }

    private fun hideControls() {
        if (exoPlayer?.isPlaying != true) return
        isControlsVisible = false
        osdOverlay.visibility = View.GONE
        floatingPosterContainer.visibility = View.GONE
        hideSystemUI()
    }

    private fun scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable)
        handler.postDelayed(hideControlsRunnable, 4000)
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = (ms / 1000).coerceAtLeast(0)
        val s = totalSeconds % 60
        val m = (totalSeconds / 60) % 60
        val h = totalSeconds / 3600
        return if (h > 0) {
            String.format(Locale.getDefault(), "%02d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", m, s)
        }
    }

    private fun hideSystemUI() {
        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun applyTvFocusStyle(view: View, isCircle: Boolean = false, isPrimary: Boolean = false) {
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        view.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                v.animate().scaleX(1.15f).scaleY(1.15f).setDuration(120).start()
                val focusBg = GradientDrawable().apply {
                    if (isCircle) shape = GradientDrawable.OVAL else {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(8).toFloat()
                    }
                    setColor(if (isPrimary) android.graphics.Color.parseColor("#0075eb") else android.graphics.Color.parseColor("#330088ff"))
                    setStroke(dp(2), android.graphics.Color.parseColor("#0088ff"))
                }
                v.background = focusBg
                showControls()
            } else {
                v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(120).start()
                val defaultBg = GradientDrawable().apply {
                    if (isCircle) shape = GradientDrawable.OVAL else {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(6).toFloat()
                    }
                    setColor(if (isPrimary) android.graphics.Color.parseColor("#0088ff") else android.graphics.Color.parseColor("#26FFFFFF"))
                }
                v.background = defaultBg
            }
        }
    }

    private fun saveForWatchLaterAndLatestPlays() {
        val videoUrl = currentVideoUrl.ifBlank { intent.getStringExtra("video_url") ?: return }
        val posterUrl = currentPosterUrl.ifBlank { intent.getStringExtra("poster_url") ?: "" }
        val title = currentTitle.ifBlank { "Película" }

        showFeedback("Guardando para ver después...")
        saveWatchLaterBtn.text = "⏳ Guardando..."

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val uri = Uri.parse(videoUrl)
                val baseUrl = "${uri.scheme}://${uri.authority}"

                // 1. Update play.txt (para que en las últimas reproducciones del servidor aparezca esta película)
                val playTxtUrl = intent.getStringExtra("play_txt_url").takeIf { !it.isNullOrBlank() }
                    ?: "$baseUrl/db/play.txt"

                try {
                    val conn = URL(playTxtUrl).openConnection() as HttpURLConnection
                    conn.connectTimeout = 3000
                    conn.readTimeout = 3000
                    val oldText = if (conn.responseCode == 200) {
                        conn.inputStream.bufferedReader().use { it.readText() }
                    } else ""

                    val lines = oldText.split('\n')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("$videoUrl,") }
                        .toMutableList()

                    lines.add(0, "$videoUrl,$posterUrl")
                    val newBody = lines.joinToString("\n") + "\n"

                    val putConn = URL(playTxtUrl).openConnection() as HttpURLConnection
                    putConn.requestMethod = "PUT"
                    putConn.doOutput = true
                    putConn.connectTimeout = 4000
                    putConn.readTimeout = 4000
                    putConn.setRequestProperty("Content-Type", "text/plain; charset=UTF-8")
                    putConn.outputStream.use { it.write(newBody.toByteArray(Charsets.UTF_8)) }
                    val responseCode = putConn.responseCode
                    if (responseCode !in 200..299) {
                        // Fallback to POST if PUT fails
                        val postConn = URL(playTxtUrl).openConnection() as HttpURLConnection
                        postConn.requestMethod = "POST"
                        postConn.doOutput = true
                        postConn.connectTimeout = 4000
                        postConn.readTimeout = 4000
                        postConn.setRequestProperty("Content-Type", "text/plain; charset=UTF-8")
                        postConn.outputStream.use { it.write(newBody.toByteArray(Charsets.UTF_8)) }
                        postConn.responseCode
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                // 2. Update watch-later (lista para reproducir después)
                val watchLaterUrl = intent.getStringExtra("watch_later_url").takeIf { !it.isNullOrBlank() }
                    ?: when {
                        videoUrl.contains("TG_Series", ignoreCase = true) || videoUrl.contains("series", ignoreCase = true) ->
                            "$baseUrl/db/ver_mas_tarde-series.txt"
                        videoUrl.contains("TG_Peliculas", ignoreCase = true) || videoUrl.contains("pelicula", ignoreCase = true) ->
                            "$baseUrl/db/ver_mas_tarde-peliculas"
                        else -> "$baseUrl/db/ver_mas_tarde-media.txt"
                    }

                try {
                    val wlConn = URL(watchLaterUrl).openConnection() as HttpURLConnection
                    wlConn.connectTimeout = 3000
                    wlConn.readTimeout = 3000
                    val oldWl = if (wlConn.responseCode == 200) {
                        wlConn.inputStream.bufferedReader().use { it.readText() }
                    } else ""

                    val wlLines = oldWl.split('\n')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && it != posterUrl && !it.contains(posterUrl.substringAfterLast("/")) }
                        .toMutableList()

                    wlLines.add(0, posterUrl)
                    val newWlBody = wlLines.joinToString("\n") + "\n"

                    val putWlConn = URL(watchLaterUrl).openConnection() as HttpURLConnection
                    putWlConn.requestMethod = "PUT"
                    putWlConn.doOutput = true
                    putWlConn.connectTimeout = 4000
                    putWlConn.readTimeout = 4000
                    putWlConn.setRequestProperty("Content-Type", "text/plain; charset=UTF-8")
                    putWlConn.outputStream.use { it.write(newWlBody.toByteArray(Charsets.UTF_8)) }
                    val wlRespCode = putWlConn.responseCode
                    if (wlRespCode !in 200..299) {
                        val postWlConn = URL(watchLaterUrl).openConnection() as HttpURLConnection
                        postWlConn.requestMethod = "POST"
                        postWlConn.doOutput = true
                        postWlConn.connectTimeout = 4000
                        postWlConn.readTimeout = 4000
                        postWlConn.setRequestProperty("Content-Type", "text/plain; charset=UTF-8")
                        postWlConn.outputStream.use { it.write(newWlBody.toByteArray(Charsets.UTF_8)) }
                        postWlConn.responseCode
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                // 3. Local preferences cache for immediate response without saving minute playback position
                val prefs = getSharedPreferences("wdmedia_playback", Context.MODE_PRIVATE)
                prefs.edit()
                    .putBoolean("watch_later_$videoUrl", true)
                    .putBoolean("watch_later_$posterUrl", true)
                    .putString("last_random_saved_url", videoUrl)
                    .putString("last_random_saved_poster", posterUrl)
                    .putString("last_random_saved_title", title)
                    .apply()

                withContext(Dispatchers.Main) {
                    saveWatchLaterBtn.text = "✓ Guardado"
                    val density = resources.displayMetrics.density
                    val successBg = GradientDrawable().apply {
                        setColor(android.graphics.Color.parseColor("#10B981"))
                        cornerRadius = (6 * density).toInt().toFloat()
                    }
                    saveWatchLaterBtn.background = successBg
                    showFeedback("Guardado en Ver Más Tarde ⭐")
                    Toast.makeText(
                        this@InternalPlayerActivity,
                        "\"$title\" guardada en Ver más tarde y en Últimas Reproducciones",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    saveWatchLaterBtn.text = "⭐ Guardar"
                    showFeedback("Error al guardar")
                }
            }
        }
    }

    private fun exitPlayer() {
        if (isExiting) return
        isExiting = true
        showFeedback("Guardando reproducción...")
        exoPlayer?.pause()
        saveCurrentProgress(waitCompletion = true)
        PlaybackKeepAliveService.stop(this)
        finish()
    }

    private fun showPercentageSelectorDialog() {
        val percentages = arrayOf("0%", "2%", "5%", "10%", "20%", "30%", "40%", "45%", "50%", "60%", "70%", "80%", "90%", "100%")
        val values = arrayOf(0f, 2f, 5f, 10f, 20f, 30f, 40f, 45f, 50f, 60f, 70f, 80f, 90f, 100f)

        val builder = android.app.AlertDialog.Builder(this)
        builder.setTitle("Seleccionar Porcentaje")
        builder.setItems(percentages) { _, which ->
            val pct = values[which]
            val player = exoPlayer
            if (player != null) {
                val total = player.duration
                if (total > 0) {
                    val targetMs = (total * (pct / 100f)).toLong()
                    player.seekTo(targetMs)
                    previewBadge.text = "⚡ PREVISUALIZACIÓN ${pct.toInt()}%"
                    showFeedback("Salto a ${pct.toInt()}%")
                }
            }
        }
        builder.show()
    }

    private fun cyclePlaybackSpeed() {
        val player = exoPlayer ?: return
        currentSpeedIndex = (currentSpeedIndex + 1) % speeds.size
        val newSpeed = speeds[currentSpeedIndex]
        player.playbackParameters = PlaybackParameters(newSpeed)
        val speedStr = String.format(Locale.US, "%.1fx", newSpeed)
        speedBtn.text = "VEL: $speedStr"
        showFeedback("Velocidad: $speedStr")
    }

    private fun cycleAudioTrack() {
        val player = exoPlayer ?: return
        val audioGroups = mutableListOf<Pair<Tracks.Group, Int>>()
        for (group in player.currentTracks.groups) {
            if (group.type == C.TRACK_TYPE_AUDIO) {
                for (i in 0 until group.length) {
                    audioGroups.add(group to i)
                }
            }
        }
        if (audioGroups.isEmpty()) {
            showFeedback("Audio: Pista única")
            return
        }
        currentAudioTrackIndex = (currentAudioTrackIndex + 1) % audioGroups.size
        val (group, trackIdx) = audioGroups[currentAudioTrackIndex]
        val format = group.getTrackFormat(trackIdx)
        val lang = format.language?.uppercase() ?: "P${currentAudioTrackIndex + 1}"
        val label = format.label ?: "Pista ${currentAudioTrackIndex + 1} ($lang)"

        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIdx))
            .build()

        audioTrackBtn.text = "AUDIO: $lang"
        showFeedback("Audio: $label")
    }

    private fun showSubtitleSelectionDialog() {
        try { subtitleSelectionDialog?.dismiss() } catch (e: Exception) {}

        val dialog = android.app.Dialog(this).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setCancelable(true)
            window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        }

        val density = resources.displayMetrics.density
        fun dp(px: Int): Int = (px * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            val bg = GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#EE111827"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), android.graphics.Color.parseColor("#446366F1"))
            }
            background = bg
        }

        val title = TextView(this).apply {
            text = "💬 Selección de Subtítulos"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, dp(12))
        }
        container.addView(title)

        val scrollView = android.widget.ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(360), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        val optionsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun createOptionButton(label: String, isSelected: Boolean, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                textSize = 15f
                setPadding(dp(14), dp(10), dp(14), dp(10))
                val btnBg = GradientDrawable().apply {
                    if (isSelected) {
                        setColor(android.graphics.Color.parseColor("#446366F1"))
                        setStroke(dp(1), android.graphics.Color.parseColor("#818CF8"))
                    } else {
                        setColor(android.graphics.Color.parseColor("#22FFFFFF"))
                        setStroke(dp(1), android.graphics.Color.parseColor("#11FFFFFF"))
                    }
                    cornerRadius = dp(8).toFloat()
                }
                background = btnBg
                setTextColor(if (isSelected) android.graphics.Color.parseColor("#A5B4FC") else android.graphics.Color.WHITE)
                isFocusable = true
                isClickable = true
                val marginParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(6)
                }
                layoutParams = marginParams

                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) {
                        background = GradientDrawable().apply {
                            setColor(android.graphics.Color.parseColor("#FF6366F1"))
                            cornerRadius = dp(8).toFloat()
                        }
                        setTextColor(android.graphics.Color.WHITE)
                    } else {
                        background = btnBg
                        setTextColor(if (isSelected) android.graphics.Color.parseColor("#A5B4FC") else android.graphics.Color.WHITE)
                    }
                }

                setOnClickListener {
                    onClick()
                    dialog.dismiss()
                }
            }
        }

        // Option 1: Disable Subtitles
        val disableBtn = createOptionButton("🚫 Desactivar Subtítulos", !areSubtitlesEnabled && subtitlesList.isEmpty()) {
            disableAllSubtitles()
        }
        optionsLayout.addView(disableBtn)

        // Option 2: Embedded Text Tracks from ExoPlayer
        val player = exoPlayer
        if (player != null) {
            val currentTracks = player.currentTracks
            val textGroups = mutableListOf<Pair<Tracks.Group, Int>>()
            for (group in currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_TEXT) {
                    for (i in 0 until group.length) {
                        if (group.isTrackSupported(i)) {
                            textGroups.add(Pair(group, i))
                        }
                    }
                }
            }

            if (textGroups.isNotEmpty()) {
                val header = TextView(this).apply {
                    text = "Subtítulos Incrustados en el Video:"
                    setTextColor(android.graphics.Color.parseColor("#94A3B8"))
                    textSize = 13f
                    setPadding(0, dp(8), 0, dp(4))
                }
                optionsLayout.addView(header)

                textGroups.forEachIndexed { idx, (group, trackIdx) ->
                    val format = group.getTrackFormat(trackIdx)
                    val lang = format.language?.uppercase() ?: "P${idx + 1}"
                    val trackLabel = format.label ?: "Pista ${idx + 1} ($lang)"
                    val isSelected = group.isSelected && areSubtitlesEnabled
                    val btn = createOptionButton("📼 $trackLabel", isSelected) {
                        selectEmbeddedSubtitleTrack(group, trackIdx, trackLabel)
                    }
                    optionsLayout.addView(btn)
                }
            }
        }

        // Option 3: External Subtitle Files (.srt, .vtt, .ass, .ssa)
        if (availableExternalSubtitles.isNotEmpty()) {
            val header = TextView(this).apply {
                text = "Archivos de Subtítulos Externos:"
                setTextColor(android.graphics.Color.parseColor("#94A3B8"))
                textSize = 13f
                setPadding(0, dp(8), 0, dp(4))
            }
            optionsLayout.addView(header)

            availableExternalSubtitles.forEach { subItem ->
                val isSelected = activeSubtitleName == subItem.name && areSubtitlesEnabled && subtitlesList.isNotEmpty()
                val btn = createOptionButton("📄 ${subItem.name}", isSelected) {
                    loadExternalSubtitleFromItem(subItem)
                }
                optionsLayout.addView(btn)
            }
        }

        scrollView.addView(optionsLayout)
        container.addView(scrollView)

        dialog.setContentView(container)
        subtitleSelectionDialog = dialog
        dialog.show()

        handler.postDelayed({
            disableBtn.requestFocus()
        }, 100)
    }

    private fun disableAllSubtitles() {
        areSubtitlesEnabled = false
        subtitlesList = emptyList()
        activeSubtitleName = ""
        subtitleOverlay.visibility = View.GONE
        subtitleBadgeBtn.text = "SUB: NO"
        exoPlayer?.trackSelectionParameters = exoPlayer?.trackSelectionParameters
            ?.buildUpon()
            ?.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            ?.build() ?: return
        showFeedback("Subtítulos desactivados")
    }

    private fun selectEmbeddedSubtitleTrack(group: Tracks.Group, trackIdx: Int, trackLabel: String) {
        areSubtitlesEnabled = true
        subtitlesList = emptyList()
        activeSubtitleName = ""
        subtitleOverlay.visibility = View.GONE

        exoPlayer?.trackSelectionParameters = exoPlayer?.trackSelectionParameters
            ?.buildUpon()
            ?.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            ?.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIdx))
            ?.build() ?: return

        val lang = group.getTrackFormat(trackIdx).language?.uppercase() ?: "OK"
        subtitleBadgeBtn.text = "SUB: $lang"
        showFeedback("Subtítulo incrustado: $trackLabel")
    }

    private fun loadExternalSubtitleFromItem(subItem: ExternalSubtitleItem) {
        lifecycleScope.launch(Dispatchers.IO) {
            var parsed: List<SubtitleEntry> = emptyList()
            val ext = "." + subItem.url.substringAfterLast('.', "srt")
            var conn: HttpURLConnection? = null
            try {
                val urlObj = URL(subItem.url)
                conn = urlObj.openConnection() as HttpURLConnection
                conn.connectTimeout = 3000
                conn.readTimeout = 3000
                if (conn.responseCode == 200) {
                    val lines = readSubtitleTextSmart(conn.inputStream)
                    parsed = parseSubtitlesByExt(lines, ext)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                try { conn?.disconnect() } catch (e: Exception) {}
            }

            withContext(Dispatchers.Main) {
                if (parsed.isNotEmpty()) {
                    subtitlesList = parsed
                    activeSubtitleName = subItem.name
                    areSubtitlesEnabled = true
                    val extClean = ext.replace(".", "").uppercase(Locale.ROOT)
                    subtitleBadgeBtn.text = "SUB: $extClean"
                    // Disable embedded text track to avoid double overlays
                    exoPlayer?.trackSelectionParameters = exoPlayer?.trackSelectionParameters
                        ?.buildUpon()
                        ?.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        ?.build() ?: return@withContext
                    showFeedback("Subtítulo cargado: ${subItem.name}")
                } else {
                    showFeedback("Error al cargar subtítulo ${subItem.name}")
                }
            }
        }
    }

    private fun toggleSubtitles() {
        showSubtitleSelectionDialog()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                exitPlayer()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        showControls()
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePlayPause()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> {
                exitPlayer()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> {
                navigatePreview(isNext = true)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                navigatePreview(isNext = false)
                return true
            }
            KeyEvent.KEYCODE_CAPTIONS -> {
                showSubtitleSelectionDialog()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> {
                cycleAudioTrack()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                // If focus is on the seekbar, or on root layout: seek by 10s smoothly
                if (currentFocus == null || currentFocus == rootLayout || currentFocus == playerView || currentFocus == seekBar) {
                    seekBy(-10_000)
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                // If focus is on the seekbar, or on root layout: seek by 10s smoothly
                if (currentFocus == null || currentFocus == rootLayout || currentFocus == playerView || currentFocus == seekBar) {
                    seekBy(10_000)
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (isLiveMode && !isControlsVisible) {
                    navigatePreview(isNext = false)
                    return true
                }
                showControls()
                if (currentFocus == playPauseBtn || currentFocus == rewind10Btn || currentFocus == forward10Btn || currentFocus == stopBtn) {
                    seekBar.requestFocus()
                    return true
                } else if (currentFocus == seekBar) {
                    topPrevBtn.requestFocus()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (isLiveMode && !isControlsVisible) {
                    navigatePreview(isNext = true)
                    return true
                }
                showControls()
                if (currentFocus == null || currentFocus == playerView || currentFocus == rootLayout || currentFocus == seekBar) {
                    playPauseBtn.requestFocus()
                    return true
                }
            }
            KeyEvent.KEYCODE_BACK -> {
                exitPlayer()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        DiagnosticLogger.onActivityResumed("InternalPlayer:$currentTitle")
        isScreenTurnedOff = false
        hideSystemUI()
        if (!isExiting && pausedDueToBackground && !wasPausedByUser) {
            pausedDueToBackground = false
            exoPlayer?.playWhenReady = true
            exoPlayer?.play()
        }
    }

    private fun saveCurrentProgress(waitCompletion: Boolean = false) {
        if (isPreviewMode || isLiveMode) return
        val player = exoPlayer ?: return
        try {
            val currentPos = player.currentPosition
            val duration = player.duration
            val playerJsonUrl = intent.getStringExtra("player_json_url")
            val videoUrl = currentVideoUrl.ifBlank { intent.getStringExtra("video_url") }

            // Immediate local cache persistence
            if (!videoUrl.isNullOrBlank()) {
                val prefs = getSharedPreferences("wdmedia_playback", Context.MODE_PRIVATE)
                prefs.edit()
                    .putLong("pos_$videoUrl", currentPos)
                    .putLong("dur_$videoUrl", duration)
                    .putLong("time_$videoUrl", System.currentTimeMillis())
                    .apply()
            }

            if (!playerJsonUrl.isNullOrBlank() && !videoUrl.isNullOrBlank() && currentPos > 1000) {
                val performSave: suspend () -> Unit = {
                    try {
                        val urlObj = URL(playerJsonUrl)
                        val jsonMap = mutableMapOf<String, Any>()
                        var conn: HttpURLConnection? = null
                        try {
                            conn = urlObj.openConnection() as HttpURLConnection
                            conn.connectTimeout = 2500
                            conn.readTimeout = 2500
                            if (conn.responseCode == 200) {
                                val text = conn.inputStream.bufferedReader().use { it.readText() }
                                val jsonOrg = JSONObject(text)
                                val keys = jsonOrg.keys()
                                while (keys.hasNext()) {
                                    val k = keys.next()
                                    val obj = jsonOrg.getJSONObject(k)
                                    val map = mutableMapOf<String, Any>()
                                    map["url"] = obj.optString("url")
                                    map["positionMs"] = obj.optLong("positionMs")
                                    map["durationMs"] = obj.optLong("durationMs")
                                    map["timeFormatted"] = obj.optString("timeFormatted")
                                    map["updatedAt"] = obj.optString("updatedAt")
                                    jsonMap[k] = map
                                }
                            }
                        } catch (e: Exception) {
                        } finally {
                            try { conn?.disconnect() } catch (e: Exception) {}
                        }

                        val totalSec = (currentPos / 1000).toInt()
                        val s = totalSec % 60
                        val m = (totalSec / 60) % 60
                        val h = totalSec / 3600
                        val timeFormatted = if (h > 0) String.format(Locale.getDefault(), "%d:%02d:%02d", h, m, s) else String.format(Locale.getDefault(), "%02d:%02d", m, s)

                        val itemMap = mutableMapOf<String, Any>()
                        itemMap["url"] = videoUrl
                        itemMap["positionMs"] = currentPos
                        itemMap["durationMs"] = duration
                        itemMap["timeFormatted"] = timeFormatted
                        itemMap["updatedAt"] = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(java.util.Date())
                        jsonMap[videoUrl] = itemMap

                        var putConn: HttpURLConnection? = null
                        try {
                            putConn = urlObj.openConnection() as HttpURLConnection
                            putConn.requestMethod = "PUT"
                            putConn.connectTimeout = 3000
                            putConn.readTimeout = 3000
                            putConn.doOutput = true
                            putConn.setRequestProperty("Content-Type", "application/json")
                            val jsonBody = JSONObject(jsonMap as Map<*, *>).toString()
                            putConn.outputStream.use { os ->
                                os.write(jsonBody.toByteArray(Charsets.UTF_8))
                            }
                            putConn.responseCode
                        } catch (e: Exception) {
                            e.printStackTrace()
                        } finally {
                            try { putConn?.disconnect() } catch (e: Exception) {}
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

                if (waitCompletion) {
                    // Evitar runBlocking en hilo principal al salir del reproductor: guardado asíncrono seguro en background
                    CoroutineScope(SupervisorJob() + Dispatchers.IO + DiagnosticLogger.coroutineExceptionHandler("SAVE_PROGRESS_EXIT")).launch {
                        performSave()
                    }
                } else {
                    lifecycleScope.launch(Dispatchers.IO + DiagnosticLogger.coroutineExceptionHandler("SAVE_PROGRESS")) {
                        performSave()
                    }
                }
            }
        } catch (e: Exception) {
            DiagnosticLogger.logError("SAVE_PROGRESS", "Error guardando progreso", e)
            e.printStackTrace()
        }
    }

    override fun onStart() {
        super.onStart()
        DiagnosticLogger.onActivityStarted("InternalPlayer:$currentTitle")
    }

    override fun onPause() {
        DiagnosticLogger.onActivityPaused()
        if (!isExiting && !isLiveMode) {
            saveCurrentProgress(waitCompletion = false)
        }
        // No pausar en onPause() para mantener reproducción continua si la pantalla se apaga
        super.onPause()
    }

    override fun onStop() {
        DiagnosticLogger.onActivityStopped()
        super.onStop()
        val player = exoPlayer
        if (!isExiting && player != null && (player.isPlaying || player.playWhenReady)) {
            handler.postDelayed({
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val isInteractive = pm?.isInteractive ?: true
                val pipActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) isInPictureInPictureMode else false
                if (!isInteractive || isScreenTurnedOff) {
                    // Pantalla apagada: mantener reproducción activa con WakeLock/WifiLock en ForegroundService
                    PlaybackKeepAliveService.start(this@InternalPlayerActivity, currentTitle)
                } else if (!isExiting && !pipActive) {
                    // App enviada a segundo plano con pantalla encendida (sin PiP): pausar limpiamente
                    pausedDueToBackground = true
                    exoPlayer?.pause()
                }
            }, 250L)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        DiagnosticLogger.onTrimMemory(level)
    }

    private fun enterPipMode() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val rational = android.util.Rational(16, 9)
                val params = android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(rational)
                    .build()
                enterPictureInPictureMode(params)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().build())
                }
            } catch (ex: Exception) {}
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && exoPlayer?.isPlaying == true) {
            try {
                val params = android.app.PictureInPictureParams.Builder().build()
                enterPictureInPictureMode(params)
            } catch (e: Exception) {}
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            hideControls()
            floatingPosterContainer.visibility = View.GONE
        } else {
            showControls()
        }
    }

    private fun applyLoudnessEnhancer(audioSessionId: Int) {
        try {
            loudnessEnhancer?.release()
            loudnessEnhancer = null
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId != 0) {
                val enhancer = android.media.audiofx.LoudnessEnhancer(audioSessionId)
                enhancer.setTargetGain(2500) // 25 dB boost by default
                enhancer.enabled = isAudioBoostEnabled
                loudnessEnhancer = enhancer
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun toggleAudioBoost() {
        isAudioBoostEnabled = !isAudioBoostEnabled
        audioBoostBtn.text = if (isAudioBoostEnabled) "AMP: ON" else "AMP: OFF"
        try {
            loudnessEnhancer?.enabled = isAudioBoostEnabled
        } catch (e: Exception) {
            e.printStackTrace()
        }
        showFeedback(if (isAudioBoostEnabled) "Amplificación de audio: ACTIVADA (25dB)" else "Amplificación de audio: NORMAL")
    }

    override fun onDestroy() {
        SleepTimerManager.unregisterListener(sleepTimerListener)
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (_: Exception) {}
        if (!isExiting) {
            saveCurrentProgress(waitCompletion = true)
        }
        PlaybackKeepAliveService.stop(this)
        handler.removeCallbacksAndMessages(null)
        try {
            loudnessEnhancer?.release()
            loudnessEnhancer = null
        } catch (e: Exception) {}
        try {
            exoPlayer?.stop()
            exoPlayer?.release()
            exoPlayer = null
        } catch (e: Exception) {
            e.printStackTrace()
        }
        super.onDestroy()
    }
}
