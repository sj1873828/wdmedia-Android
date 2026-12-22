package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import com.jcraft.jsch.JSch
import com.jcraft.jsch.ChannelExec
import java.io.File
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.util.Base64
import androidx.core.content.ContextCompat
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.net.wifi.WifiManager
import android.webkit.ConsoleMessage
import android.webkit.WebResourceError
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URISyntaxException
import android.app.DownloadManager
import android.os.Environment
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import android.webkit.HttpAuthHandler
import kotlinx.coroutines.Job
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

object CryptoUtils {
    private const val ALGORITHM = "AES"
    private val secretKey: SecretKey by lazy {
        val keyBytes = byteArrayOf(
            0x2b.toByte(), 0x7e.toByte(), 0x15.toByte(), 0x16.toByte(),
            0x28.toByte(), 0xae.toByte(), 0xd2.toByte(), 0xa6.toByte(),
            0xab.toByte(), 0xf7.toByte(), 0x15.toByte(), 0x88.toByte(),
            0x09.toByte(), 0xcf.toByte(), 0x4f.toByte(), 0x3c.toByte()
        )
        SecretKeySpec(keyBytes, ALGORITHM)
    }

    fun encrypt(value: String): String {
        if (value.isBlank()) return ""
        return try {
            val cipher = Cipher.getInstance(ALGORITHM)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        } catch (e: Exception) {
            value
        }
    }

    fun decrypt(encrypted: String): String {
        if (encrypted.isBlank()) return ""
        return try {
            val cipher = Cipher.getInstance(ALGORITHM)
            cipher.init(Cipher.DECRYPT_MODE, secretKey)
            val decoded = Base64.decode(encrypted, Base64.NO_WRAP)
            val original = cipher.doFinal(decoded)
            String(original, Charsets.UTF_8)
        } catch (e: Exception) {
            encrypted
        }
    }
}

class MainActivity : ComponentActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fullscreenContainer: FrameLayout? = null
    private var radioExoPlayer: ExoPlayer? = null
    private var currentRadioUrl: String = ""
    private var currentRadioVolume: Float = 1.0f
    private var radioJob: Job? = null
    private var pageLoadStartMs: Long = 0L
    private var pendingExportJsonText: String? = null
    @Volatile private var isWebMediaPlaying: Boolean = false
    @Volatile private var activeWebMediaTitle: String = ""
    @Volatile private var isScreenTurnedOff: Boolean = false
    private var isWebViewPausedByLifecycle: Boolean = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val webdavHttpClient: OkHttpClient by lazy { WebDavClientHelper.httpClient }
    private val localMediaRepo: LocalMediaRepository by lazy { LocalMediaRepository(applicationContext) }
    private val localMediaSyncEngine: LocalMediaSyncEngine by lazy { LocalMediaSyncEngine(applicationContext, localMediaRepo) }

    private fun requiredLocalMediaPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun hasLocalMediaPermission(): Boolean {
        val perms = requiredLocalMediaPermissions()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private val requestLocalMediaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.values.any { it } || hasLocalMediaPermission()
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onLocalStoragePermissionResult && window.onLocalStoragePermissionResult($granted);",
                null
            )
        }
    }

    private val requestNotifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Permiso opcional para mostrar notificación de reproducción en segundo plano */ }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenTurnedOff = true
                    val radioActive = radioExoPlayer?.playWhenReady == true || radioExoPlayer?.isPlaying == true
                    if (radioActive || isWebMediaPlaying) {
                        val title = activeWebMediaTitle.ifBlank {
                            if (radioActive) "Radio en vivo" else "Reproducción activa"
                        }
                        PlaybackKeepAliveService.start(this@MainActivity, title)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenTurnedOff = false
                }
            }
        }
    }

    private val sleepTimerListener = object : SleepTimerManager.Listener {
        override fun onSleepTimerUpdated(remainingSeconds: Long, selectedMinutes: Int) {
            runOnUiThread {
                try {
                    webView.evaluateJavascript(
                        "window.onSleepTimerTick && window.onSleepTimerTick($remainingSeconds, $selectedMinutes);",
                        null
                    )
                } catch (_: Exception) {}
            }
        }

        override fun onSleepTimerExpired() {
            runOnUiThread {
                try {
                    webView.evaluateJavascript(
                        "(function(){document.querySelectorAll('audio,video').forEach(function(m){try{m.pause();}catch(e){}});window.onSleepTimerTick&&window.onSleepTimerTick(0,0);})();",
                        null
                    )
                } catch (_: Exception) {}
                stopNativeRadio()
                isWebMediaPlaying = false
                PlaybackKeepAliveService.stop(this@MainActivity)
                Toast.makeText(this@MainActivity, "Temporizador de apagado finalizado", Toast.LENGTH_SHORT).show()
                mainHandler.postDelayed({
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            finishAndRemoveTask()
                        } else {
                            finishAffinity()
                        }
                    } catch (_: Exception) {
                        finishAffinity()
                    }
                }, 150L)
            }
        }
    }

    private val createJsonFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val content = pendingExportJsonText
        pendingExportJsonText = null
        if (uri != null && content != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { os ->
                    os.write(content.toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "Archivo JSON exportado correctamente", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                DiagnosticLogger.logError("EXPORT_JSON", "Error escribiendo archivo JSON", e)
                Toast.makeText(this, "Error al guardar JSON: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DiagnosticLogger.init(this)
        DiagnosticLogger.updateContext(screen = "MainActivity", action = "onCreate", operation = "init")
        super.onCreate(savedInstanceState)

        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, screenStateReceiver, screenFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        SleepTimerManager.registerListener(sleepTimerListener)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                try {
                    requestNotifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } catch (_: Exception) {}
            }
        }

        try {
            val sshDir = File(filesDir, ".ssh")
            if (!sshDir.exists()) sshDir.mkdirs()
            val idRsaFile = File(sshDir, "id_rsa")
            if (!idRsaFile.exists()) {
                idRsaFile.writeText("-----BEGIN OPENSSH PRIVATE KEY-----\nplaceholder_key\n-----END OPENSSH PRIVATE KEY-----\n")
            }
        } catch (e: Exception) {
            DiagnosticLogger.logError("SSH_INIT", "Error inicializando .ssh", e)
            e.printStackTrace()
        }

        // Keep screen on for TV / Fire TV playback
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Read saved mode (tv vs mobile) and apply orientation
        val isTv = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        val prefs = getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
        val savedMode = prefs.getString("app_version_mode", if (isTv) "tv" else "mobile")
        if (savedMode == "mobile") {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        // Immersive edge-to-edge for TV displays
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemUI()

        rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        setupWebView()
        rootContainer.addView(webView)
        setContentView(rootContainer)

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackButton()
            }
        })

        // Load bundled wdMedia TV app
        webView.loadUrl("file:///android_asset/index.html")
    }

    fun isFireTVDevice(): Boolean {
        val manufacturer = Build.MANUFACTURER.lowercase(java.util.Locale.ROOT)
        val model = Build.MODEL.lowercase(java.util.Locale.ROOT)
        return manufacturer.contains("amazon") || model.contains("fire") || model.contains("aft")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_NONE, null)
        }

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            allowFileAccessFromFileURLs = true
            allowUniversalAccessFromFileURLs = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            defaultTextEncodingName = "utf-8"
        }

        // Bridge for direct TV integration and player launches
        webView.addJavascriptInterface(AndroidTVBridge(this), "AndroidBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback

                fullscreenContainer = FrameLayout(this@MainActivity).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    setBackgroundColor(android.graphics.Color.BLACK)
                    addView(customView)
                }

                rootContainer.addView(fullscreenContainer)
                webView.visibility = View.GONE
                hideSystemUI()
            }

            override fun onHideCustomView() {
                if (customView == null) return
                webView.visibility = View.VISIBLE
                fullscreenContainer?.let {
                    it.removeView(customView)
                    rootContainer.removeView(it)
                }
                customView = null
                fullscreenContainer = null
                customViewCallback?.onCustomViewHidden()
                hideSystemUI()
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null && DiagnosticLogger.isEnabled()) {
                    val level = consoleMessage.messageLevel()
                    if (level == ConsoleMessage.MessageLevel.ERROR || level == ConsoleMessage.MessageLevel.WARNING) {
                        val tag = if (level == ConsoleMessage.MessageLevel.ERROR) "WEBVIEW_JS_ERR" else "WEBVIEW_JS_WARN"
                        val src = consoleMessage.sourceId()?.substringAfterLast("/") ?: "webview"
                        val msg = "${consoleMessage.message()} ($src:${consoleMessage.lineNumber()})"
                        if (level == ConsoleMessage.MessageLevel.ERROR) {
                            DiagnosticLogger.logError(tag, msg)
                        } else {
                            DiagnosticLogger.logWarn(tag, msg)
                        }
                    }
                }
                return super.onConsoleMessage(consoleMessage)
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                pageLoadStartMs = SystemClock.elapsedRealtime()
                val pageName = url?.substringAfterLast("/")?.substringBefore("?") ?: "unknown"
                DiagnosticLogger.updateContext(screen = "WebView:$pageName", operation = "page_load")
                DiagnosticLogger.logInfo("WEBVIEW_NAV", "Cargando página: $pageName")
                if (url != null && !url.contains("wdradiotvc.html")) {
                    stopNativeRadio()
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) error?.errorCode else -1
                    val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) error?.description?.toString() else "Error"
                    DiagnosticLogger.logError("WEBVIEW_NET_ERR", "Error cargando frame principal (code=$code): $desc")
                }
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true && errorResponse != null) {
                    DiagnosticLogger.logWarn("WEBVIEW_HTTP_ERR", "HTTP ${errorResponse.statusCode} en frame principal")
                }
            }

            override fun onReceivedHttpAuthRequest(view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?) {
                val prefs = getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
                val targetHost = host.orEmpty()
                val hqUrl = prefs.getString("hq_server_url", "http://192.168.1.116:55055").orEmpty()
                val hqUser = prefs.getString("hq_server_user", "").orEmpty()
                val hqPass = CryptoUtils.decrypt(prefs.getString("hq_server_pass", "").orEmpty())
                val iptvUrl = prefs.getString("iptv_server_url", "").orEmpty()
                val iptvUser = prefs.getString("iptv_server_user", "").orEmpty()
                val iptvPass = CryptoUtils.decrypt(prefs.getString("iptv_server_pass", "").orEmpty())
                val mainHost = prefs.getString("server_host", "192.168.1.116").orEmpty()
                val mainUser = prefs.getString("server_user", "").orEmpty()
                val mainPass = CryptoUtils.decrypt(prefs.getString("server_pass", "").orEmpty())

                when {
                    targetHost.isNotBlank() && hqUrl.contains(targetHost, ignoreCase = true) && (hqUser.isNotBlank() || hqPass.isNotBlank()) -> {
                        handler?.proceed(hqUser, hqPass)
                    }
                    targetHost.isNotBlank() && iptvUrl.contains(targetHost, ignoreCase = true) && (iptvUser.isNotBlank() || iptvPass.isNotBlank()) -> {
                        handler?.proceed(iptvUser, iptvPass)
                    }
                    targetHost.isNotBlank() && targetHost.equals(mainHost, ignoreCase = true) && (mainUser.isNotBlank() || mainPass.isNotBlank()) -> {
                        handler?.proceed(mainUser, mainPass)
                    }
                    else -> handler?.cancel()
                }
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                if (url.startsWith(LocalMediaRepository.LOCAL_COVER_ORIGIN)) {
                    val fileName = url.removePrefix(LocalMediaRepository.LOCAL_COVER_ORIGIN).substringBefore('?')
                    val safeFile = File(localMediaRepo.coversDir, File(fileName).name)
                    if (safeFile.exists() && safeFile.isFile) {
                        return try {
                            WebResourceResponse(
                                "image/jpeg",
                                null,
                                200,
                                "OK",
                                mapOf("Cache-Control" to "public, max-age=31536000"),
                                safeFile.inputStream()
                            )
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return handleUrlScheme(url)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url == null) return false
                return handleUrlScheme(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (pageLoadStartMs > 0L) {
                    val loadMs = SystemClock.elapsedRealtime() - pageLoadStartMs
                    val pageName = url?.substringAfterLast("/")?.substringBefore("?") ?: "unknown"
                    DiagnosticLogger.logPerf("WEBVIEW_LOAD", loadMs, "Página lista: $pageName")
                    DiagnosticLogger.updateContext(screen = "WebView:$pageName", operation = "idle")
                }
                webView.requestFocus()

                // Hook global para mantener reproducción activa cuando se apague la pantalla en HTML5 audio/video
                val mediaKeepAliveHook = """
                    (function() {
                        if (window.__wdMediaKeepAliveInstalled) return;
                        window.__wdMediaKeepAliveInstalled = true;
                        var lastSentActive = null;
                        function checkMediaActivity() {
                            try {
                                var list = document.querySelectorAll('audio, video');
                                var anyPlaying = false;
                                var title = document.title || 'Reproducción activa';
                                for (var i = 0; i < list.length; i++) {
                                    var m = list[i];
                                    if (m && (!m.paused || m._nativeMode && !m._nativePaused) && !m.ended) {
                                        anyPlaying = true;
                                        break;
                                    }
                                }
                                if (anyPlaying !== lastSentActive) {
                                    lastSentActive = anyPlaying;
                                    if (window.AndroidBridge && window.AndroidBridge.setWebMediaActive) {
                                        window.AndroidBridge.setWebMediaActive(anyPlaying, title);
                                    }
                                }
                            } catch (e) {}
                        }
                        ['play', 'playing', 'pause', 'ended', 'emptied'].forEach(function(ev) {
                            document.addEventListener(ev, function() {
                                setTimeout(checkMediaActivity, 80);
                            }, true);
                        });
                        setTimeout(checkMediaActivity, 400);
                    })();
                """.trimIndent()
                webView.evaluateJavascript(mediaKeepAliveHook, null)

                // IPTV mode orientation & remote control usability
                if (url != null && url.contains("tv.html")) {
                    try {
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } catch (e: Exception) {}
                    // tv.html has its own modern player, sidebar (<aside id="panel">), and TV navigation
                    return
                }

                if (url != null && url.contains("wdradiotvc.html")) {
                    val isTvDevice = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                    val prefs = getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
                    val mode = prefs.getString("app_version_mode", if (isTvDevice) "tv" else "mobile") ?: "mobile"
                    val isMobileMode = mode.equals("mobile", ignoreCase = true)
                    try {
                        requestedOrientation = if (isMobileMode) {
                            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        }
                    } catch (e: Exception) {}

                    // Inject native ExoPlayer fallback/bridge for .m3u8 (mdstrm.com, etc.) & RadioBrowser streams
                    val radioAudioHook = """
                        (function() {
                            try {
                                if (window.__wdRadioNativeHookInstalled) return;
                                window.__wdRadioNativeHookInstalled = true;

                                var meta = document.querySelector('meta[name="viewport"]');
                                if (!meta) {
                                    meta = document.createElement('meta');
                                    meta.name = 'viewport';
                                    document.head.appendChild(meta);
                                }
                                meta.content = 'width=device-width, initial-scale=1.0, maximum-scale=2.0, user-scalable=yes';

                                function isNativePreferredUrl(u) {
                                    if (!u || typeof u !== 'string') return false;
                                    if (u.indexOf('blob:') === 0 || u.indexOf('data:') === 0) return false;
                                    return /\.m3u8(\?|#|${'$'})|\/live\.m3u8|m3u8|\.pls(\?|#|${'$'})|\.m3u(\?|#|${'$'})|mdstrm\.com/i.test(u);
                                }

                                var origSrcDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
                                var origPausedDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'paused');
                                var origCurrentSrcDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'currentSrc');
                                var origReadyStateDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'readyState');
                                var origVolumeDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'volume');
                                var origMutedDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'muted');
                                var origPlay = HTMLMediaElement.prototype.play;
                                var origPause = HTMLMediaElement.prototype.pause;
                                var origLoad = HTMLMediaElement.prototype.load;
                                var origSetAttr = Element.prototype.setAttribute;
                                var origRemoveAttr = Element.prototype.removeAttribute;

                                function emitMediaEvent(el, name) {
                                    if (!el) return;
                                    try { el.dispatchEvent(new Event(name)); } catch(e) {}
                                }

                                function startNativeOnElement(el, url) {
                                    if (!el || !url || !window.AndroidBridge || !window.AndroidBridge.playRadioNative) return false;
                                    window._activeNativeRadioEl = el;
                                    el._nativeMode = true;
                                    el._nativeUrl = url;
                                    el._nativePaused = false;
                                    el._lastHttpSrc = url;
                                    el._suppressAudioError = true;
                                    try { origPause.call(el); } catch(e) {}
                                    try { origRemoveAttr.call(el, 'src'); } catch(e) {}
                                    try { origLoad.call(el); } catch(e) {}
                                    setTimeout(function() { el._suppressAudioError = false; }, 150);
                                    try {
                                        var vol = (el.muted ? 0 : (typeof el.volume === 'number' ? el.volume : 1));
                                        window.AndroidBridge.setRadioVolumeNative(vol);
                                        window.AndroidBridge.playRadioNative(url);
                                    } catch(e) {}
                                    emitMediaEvent(el, 'loadstart');
                                    emitMediaEvent(el, 'waiting');
                                    return true;
                                }

                                function stopNativeOnElement(el) {
                                    if (!el) return;
                                    if (el._nativeMode) {
                                        el._nativeMode = false;
                                        el._nativeUrl = '';
                                        el._nativePaused = true;
                                        try { window.AndroidBridge && window.AndroidBridge.stopRadioNative && window.AndroidBridge.stopRadioNative(); } catch(e) {}
                                    }
                                }

                                window._onNativeRadioState = function(state) {
                                    var el = window._activeNativeRadioEl;
                                    if (!el || !el._nativeMode) return;
                                    if (state === 'waiting') {
                                        emitMediaEvent(el, 'waiting');
                                    } else if (state === 'playing') {
                                        el._nativePaused = false;
                                        emitMediaEvent(el, 'canplay');
                                        emitMediaEvent(el, 'play');
                                        emitMediaEvent(el, 'playing');
                                    } else if (state === 'paused') {
                                        el._nativePaused = true;
                                        emitMediaEvent(el, 'pause');
                                    } else if (state === 'ended') {
                                        el._nativePaused = true;
                                        emitMediaEvent(el, 'ended');
                                    } else if (state === 'error') {
                                        el._nativePaused = true;
                                        emitMediaEvent(el, 'error');
                                    }
                                };

                                if (origSrcDesc && origSrcDesc.set && origSrcDesc.get) {
                                    Object.defineProperty(HTMLMediaElement.prototype, 'src', {
                                        configurable: true,
                                        enumerable: true,
                                        get: function() {
                                            if (this._nativeMode && this._nativeUrl) return this._nativeUrl;
                                            return origSrcDesc.get.call(this);
                                        },
                                        set: function(val) {
                                            var s = (val == null) ? '' : String(val);
                                            if (s === '' || s === 'about:blank') {
                                                stopNativeOnElement(this);
                                                return origSrcDesc.set.call(this, val);
                                            }
                                            if (/^https?:/i.test(s)) {
                                                this._lastHttpSrc = s;
                                                this._fallbackAttemptedFor = '';
                                            }
                                            if (this.tagName === 'AUDIO' && isNativePreferredUrl(s)) {
                                                startNativeOnElement(this, s);
                                                return;
                                            }
                                            stopNativeOnElement(this);
                                            return origSrcDesc.set.call(this, val);
                                        }
                                    });
                                }

                                if (origCurrentSrcDesc && origCurrentSrcDesc.get) {
                                    Object.defineProperty(HTMLMediaElement.prototype, 'currentSrc', {
                                        configurable: true,
                                        get: function() {
                                            if (this._nativeMode && this._nativeUrl) return this._nativeUrl;
                                            return origCurrentSrcDesc.get.call(this);
                                        }
                                    });
                                }

                                if (origPausedDesc && origPausedDesc.get) {
                                    Object.defineProperty(HTMLMediaElement.prototype, 'paused', {
                                        configurable: true,
                                        get: function() {
                                            if (this._nativeMode) return !!this._nativePaused;
                                            return origPausedDesc.get.call(this);
                                        }
                                    });
                                }

                                if (origReadyStateDesc && origReadyStateDesc.get) {
                                    Object.defineProperty(HTMLMediaElement.prototype, 'readyState', {
                                        configurable: true,
                                        get: function() {
                                            if (this._nativeMode) return this._nativePaused ? 2 : 4;
                                            return origReadyStateDesc.get.call(this);
                                        }
                                    });
                                }

                                if (origVolumeDesc && origVolumeDesc.set && origVolumeDesc.get) {
                                    Object.defineProperty(HTMLMediaElement.prototype, 'volume', {
                                        configurable: true,
                                        get: function() { return origVolumeDesc.get.call(this); },
                                        set: function(v) {
                                            origVolumeDesc.set.call(this, v);
                                            if (this._nativeMode && window.AndroidBridge && window.AndroidBridge.setRadioVolumeNative) {
                                                window.AndroidBridge.setRadioVolumeNative(this.muted ? 0 : Number(v));
                                            }
                                        }
                                    });
                                }

                                if (origMutedDesc && origMutedDesc.set && origMutedDesc.get) {
                                    Object.defineProperty(HTMLMediaElement.prototype, 'muted', {
                                        configurable: true,
                                        get: function() { return origMutedDesc.get.call(this); },
                                        set: function(m) {
                                            origMutedDesc.set.call(this, m);
                                            if (this._nativeMode && window.AndroidBridge && window.AndroidBridge.setRadioVolumeNative) {
                                                window.AndroidBridge.setRadioVolumeNative(m ? 0 : Number(this.volume));
                                            }
                                        }
                                    });
                                }

                                Element.prototype.setAttribute = function(name, value) {
                                    if (this.tagName === 'AUDIO' && String(name).toLowerCase() === 'src') {
                                        var s = value == null ? '' : String(value);
                                        if (/^https?:/i.test(s)) {
                                            this._lastHttpSrc = s;
                                            this._fallbackAttemptedFor = '';
                                        }
                                        if (isNativePreferredUrl(s)) {
                                            startNativeOnElement(this, s);
                                            return;
                                        }
                                        stopNativeOnElement(this);
                                    }
                                    return origSetAttr.call(this, name, value);
                                };

                                HTMLMediaElement.prototype.play = function() {
                                    var self = this;
                                    if (self._nativeMode && self._nativeUrl) {
                                        self._nativePaused = false;
                                        try { window.AndroidBridge.playRadioNative(self._nativeUrl); } catch(e) {}
                                        emitMediaEvent(self, 'play');
                                        return Promise.resolve();
                                    }
                                    var cur = (origSrcDesc && origSrcDesc.get ? origSrcDesc.get.call(self) : '') || (origCurrentSrcDesc && origCurrentSrcDesc.get ? origCurrentSrcDesc.get.call(self) : '');
                                    if (!cur && self.querySelector) {
                                        var srcChild = self.querySelector('source[src]');
                                        if (srcChild) cur = srcChild.getAttribute('src') || '';
                                    }
                                    if (cur && /^https?:/i.test(cur)) {
                                        self._lastHttpSrc = cur;
                                        if (self.tagName === 'AUDIO' && isNativePreferredUrl(cur)) {
                                            startNativeOnElement(self, cur);
                                            return Promise.resolve();
                                        }
                                    }
                                    var p = origPlay.apply(self, arguments);
                                    if (p && typeof p.catch === 'function') {
                                        return p.catch(function(err) {
                                            var fallbackUrl = self._lastHttpSrc || cur;
                                            if (self.tagName === 'AUDIO' && fallbackUrl && /^https?:/i.test(fallbackUrl) && self._fallbackAttemptedFor !== fallbackUrl && err && err.name !== 'AbortError') {
                                                self._fallbackAttemptedFor = fallbackUrl;
                                                startNativeOnElement(self, fallbackUrl);
                                                return Promise.resolve();
                                            }
                                            throw err;
                                        });
                                    }
                                    return p;
                                };

                                HTMLMediaElement.prototype.pause = function() {
                                    if (this._nativeMode) {
                                        this._nativePaused = true;
                                        try { window.AndroidBridge && window.AndroidBridge.pauseRadioNative && window.AndroidBridge.pauseRadioNative(); } catch(e) {}
                                        emitMediaEvent(this, 'pause');
                                    }
                                    return origPause.apply(this, arguments);
                                };

                                var OrigAudio = window.Audio;
                                if (OrigAudio && !OrigAudio._wdPatched) {
                                    window.Audio = function(srcUrl) {
                                        var a = new OrigAudio();
                                        if (srcUrl) a.src = srcUrl;
                                        return a;
                                    };
                                    window.Audio.prototype = OrigAudio.prototype;
                                    window.Audio._wdPatched = true;
                                }

                                function patchHls() {
                                    if (!window.Hls || window.Hls._wdPatched) return;
                                    var OrigHls = window.Hls;
                                    var WrappedHls = function(cfg) {
                                        var inst = new OrigHls(cfg);
                                        var mediaEl = null;
                                        var loadedUrl = '';
                                        var origLoadSource = inst.loadSource ? inst.loadSource.bind(inst) : function(){};
                                        var origAttachMedia = inst.attachMedia ? inst.attachMedia.bind(inst) : function(){};
                                        var origStopLoad = inst.stopLoad ? inst.stopLoad.bind(inst) : function(){};
                                        var origDestroy = inst.destroy ? inst.destroy.bind(inst) : function(){};
                                        inst.attachMedia = function(m) {
                                            mediaEl = m;
                                            if (m && loadedUrl && isNativePreferredUrl(loadedUrl)) {
                                                startNativeOnElement(m, loadedUrl);
                                                return;
                                            }
                                            return origAttachMedia(m);
                                        };
                                        inst.loadSource = function(u) {
                                            loadedUrl = u || '';
                                            if (loadedUrl && isNativePreferredUrl(loadedUrl)) {
                                                var target = mediaEl || document.querySelector('audio');
                                                if (target) {
                                                    startNativeOnElement(target, loadedUrl);
                                                    return;
                                                }
                                            }
                                            return origLoadSource(u);
                                        };
                                        inst.stopLoad = function() {
                                            if (mediaEl && mediaEl._nativeMode) stopNativeOnElement(mediaEl);
                                            return origStopLoad();
                                        };
                                        inst.destroy = function() {
                                            if (mediaEl && mediaEl._nativeMode) stopNativeOnElement(mediaEl);
                                            return origDestroy();
                                        };
                                        return inst;
                                    };
                                    Object.assign(WrappedHls, OrigHls);
                                    WrappedHls.prototype = OrigHls.prototype;
                                    WrappedHls._wdPatched = true;
                                    window.Hls = WrappedHls;
                                }
                                patchHls();

                                document.addEventListener('error', function(e) {
                                    var target = e && e.target;
                                    if (!target || target.tagName !== 'AUDIO' || target._suppressAudioError || target._nativeMode) return;
                                    var cur = target._lastHttpSrc || (origSrcDesc && origSrcDesc.get ? origSrcDesc.get.call(target) : '') || (origCurrentSrcDesc && origCurrentSrcDesc.get ? origCurrentSrcDesc.get.call(target) : '');
                                    if (cur && /^https?:/i.test(cur) && target._fallbackAttemptedFor !== cur) {
                                        target._fallbackAttemptedFor = cur;
                                        e.stopImmediatePropagation();
                                        e.preventDefault();
                                        startNativeOnElement(target, cur);
                                    }
                                }, true);

                                // If an audio element already started failing before onPageFinished ran:
                                document.querySelectorAll('audio').forEach(function(a) {
                                    var cur = (origSrcDesc && origSrcDesc.get ? origSrcDesc.get.call(a) : '') || (origCurrentSrcDesc && origCurrentSrcDesc.get ? origCurrentSrcDesc.get.call(a) : '');
                                    if (cur && /^https?:/i.test(cur)) {
                                        a._lastHttpSrc = cur;
                                        if (isNativePreferredUrl(cur) || (a.error && a._fallbackAttemptedFor !== cur)) {
                                            a._fallbackAttemptedFor = cur;
                                            startNativeOnElement(a, cur);
                                        }
                                    }
                                });
                            } catch(err) {
                                console.error('wdRadioHook error:', err);
                            }
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(radioAudioHook, null)

                    // Ordenar países en Radio: Todos los países primero, luego Spain, Mexico, Argentina, France, The United Kingdom y el resto
                    val radioCountryOrderHook = """
                        (function() {
                            try {
                                if (window.__wdCountryOrderInstalled) return;
                                window.__wdCountryOrderInstalled = true;

                                function normTxt(s) {
                                    return String(s || '')
                                        .normalize('NFD')
                                        .replace(/[\u0300-\u036f]/g, '')
                                        .toLowerCase()
                                        .trim();
                                }

                                function getCountryPriority(opt) {
                                    var t = normTxt(opt.textContent || opt.innerText || '');
                                    var v = normTxt(opt.value || '');
                                    if (
                                        t.indexOf('todos los paises') !== -1 ||
                                        t === 'todos' ||
                                        t === 'all countries' ||
                                        t === 'all' ||
                                        (v === '' && t.indexOf('pais') !== -1)
                                    ) return 0;
                                    if (t === 'spain' || t === 'espana' || v === 'spain' || v === 'es') return 1;
                                    if (t === 'mexico' || t === 'mejico' || v === 'mexico' || v === 'mx') return 2;
                                    if (t === 'argentina' || v === 'argentina' || v === 'ar') return 3;
                                    if (t === 'france' || t === 'francia' || v === 'france' || v === 'fr') return 4;
                                    if (
                                        t === 'the united kingdom' ||
                                        t === 'united kingdom' ||
                                        t === 'reino unido' ||
                                        v === 'the united kingdom' ||
                                        v === 'united kingdom' ||
                                        v === 'gb' ||
                                        v === 'uk'
                                    ) return 5;
                                    return 6;
                                }

                                function reorderSelect(sel) {
                                    if (!sel || sel.tagName !== 'SELECT') return;
                                    var opts = Array.prototype.slice.call(sel.options || []);
                                    if (opts.length < 3) return;
                                    var hasAll = opts.some(function(o) { return getCountryPriority(o) === 0; });
                                    var hasPriority = opts.some(function(o) {
                                        var p = getCountryPriority(o);
                                        return p >= 1 && p <= 5;
                                    });
                                    if (!hasAll && !hasPriority) return;

                                    var indexed = opts.map(function(opt, idx) {
                                        return { opt: opt, prio: getCountryPriority(opt), idx: idx };
                                    });
                                    indexed.sort(function(a, b) {
                                        if (a.prio !== b.prio) return a.prio - b.prio;
                                        return a.idx - b.idx;
                                    });

                                    var alreadyOrdered = indexed.every(function(item, pos) {
                                        return item.idx === pos;
                                    });
                                    if (alreadyOrdered) return;

                                    var prevValue = sel.value;
                                    var frag = document.createDocumentFragment();
                                    indexed.forEach(function(item) { frag.appendChild(item.opt); });
                                    sel.innerHTML = '';
                                    sel.appendChild(frag);
                                    if (prevValue !== undefined && prevValue !== null) {
                                        sel.value = prevValue;
                                    }
                                }

                                function applyCountryOrdering() {
                                    var selects = document.querySelectorAll('select');
                                    selects.forEach(reorderSelect);
                                }

                                applyCountryOrdering();
                                setTimeout(applyCountryOrdering, 300);
                                setTimeout(applyCountryOrdering, 1000);
                                setTimeout(applyCountryOrdering, 2500);

                                var obsTimer = null;
                                var observer = new MutationObserver(function() {
                                    if (obsTimer) return;
                                    obsTimer = setTimeout(function() {
                                        obsTimer = null;
                                        applyCountryOrdering();
                                    }, 120);
                                });
                                if (document.body) {
                                    observer.observe(document.body, { childList: true, subtree: true });
                                }
                            } catch(err) {
                                console.error('wdCountryOrder error:', err);
                            }
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(radioCountryOrderHook, null)

                    // Sincronización bidireccional del orden de emisoras/favoritos de Radio en WebDAV
                    val radioFavoritesOrderSyncHook = """
                        (function() {
                            try {
                                if (window.__wdRadioFavOrderSyncInstalled) return;
                                window.__wdRadioFavOrderSyncInstalled = true;

                                var pageHref = window.location.href.split('?')[0].split('#')[0];
                                var baseDir = pageHref.substring(0, pageHref.lastIndexOf('/') + 1);
                                var orderFileUrl = baseDir + 'radio_favoritos_order.json';
                                var discoveredFavUrl = null;
                                var pendingSyncTimer = null;
                                var isRestoringOrder = false;
                                var userModifiedLocally = false;
                                var cbSeq = 1;
                                var pendingBridgeCbs = {};

                                if (!window.onNativeWebdavResult) {
                                    window.onNativeWebdavResult = function(cbId, ok, status, body) {
                                        var fn = pendingBridgeCbs[cbId];
                                        if (fn) {
                                            delete pendingBridgeCbs[cbId];
                                            try { fn(ok, status, body); } catch(e) {}
                                        }
                                    };
                                } else {
                                    var prevNativeCb = window.onNativeWebdavResult;
                                    window.onNativeWebdavResult = function(cbId, ok, status, body) {
                                        var fn = pendingBridgeCbs[cbId];
                                        if (fn) {
                                            delete pendingBridgeCbs[cbId];
                                            try { fn(ok, status, body); } catch(e) {}
                                        } else {
                                            prevNativeCb(cbId, ok, status, body);
                                        }
                                    };
                                }

                                function nativeDav(method, targetUrl, headersObj, bodyStr) {
                                    return new Promise(function(resolve) {
                                        if (!window.AndroidBridge || !window.AndroidBridge.webdavRequest) {
                                            resolve({ ok: false, status: 0, body: '' });
                                            return;
                                        }
                                        var id = 'wdradio_' + (++cbSeq) + '_' + Date.now();
                                        pendingBridgeCbs[id] = function(ok, status, body) {
                                            resolve({ ok: !!ok, status: Number(status || 0), body: body || '' });
                                        };
                                        try {
                                            window.AndroidBridge.webdavRequest(
                                                id, method, targetUrl,
                                                JSON.stringify(headersObj || {}),
                                                bodyStr || '',
                                                '', ''
                                            );
                                        } catch(e) {
                                            delete pendingBridgeCbs[id];
                                            resolve({ ok: false, status: 0, body: '' });
                                        }
                                    });
                                }

                                function looksLikeFavUrl(u) {
                                    if (!u || typeof u !== 'string') return false;
                                    if (u.indexOf('radio_favoritos_order.json') !== -1) return false;
                                    return /fav/i.test(u) && /\.(json|txt)(\?|$)/i.test(u);
                                }

                                // Interceptar fetch y XHR para detectar archivos favoritos WebDAV y asegurar guardado real
                                if (window.fetch && !window.fetch.__wdFavPatched) {
                                    var origFetch = window.fetch.bind(window);
                                    window.fetch = function(input, init) {
                                        var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                                        var method = (init && init.method ? init.method : 'GET').toUpperCase();
                                        if (looksLikeFavUrl(reqUrl)) {
                                            discoveredFavUrl = reqUrl.split('?')[0];
                                        }
                                        return origFetch(input, init).then(function(resp) {
                                            if (looksLikeFavUrl(reqUrl) && (method === 'PUT' || method === 'POST')) {
                                                if (!resp.ok && init && typeof init.body === 'string') {
                                                    nativeDav(method, reqUrl, { 'Content-Type': 'application/json', 'Overwrite': 'T' }, init.body);
                                                }
                                                scheduleSaveToWebDav();
                                            }
                                            return resp;
                                        }).catch(function(err) {
                                            if (looksLikeFavUrl(reqUrl) && (method === 'PUT' || method === 'POST') && init && typeof init.body === 'string') {
                                                nativeDav(method, reqUrl, { 'Content-Type': 'application/json', 'Overwrite': 'T' }, init.body);
                                                scheduleSaveToWebDav();
                                            }
                                            throw err;
                                        });
                                    };
                                    window.fetch.__wdFavPatched = true;
                                }

                                if (window.XMLHttpRequest && !XMLHttpRequest.prototype.__wdFavPatched) {
                                    var origOpen = XMLHttpRequest.prototype.open;
                                    var origSend = XMLHttpRequest.prototype.send;
                                    XMLHttpRequest.prototype.open = function(m, u) {
                                        this.__wdMethod = String(m || 'GET').toUpperCase();
                                        this.__wdUrl = String(u || '');
                                        if (looksLikeFavUrl(this.__wdUrl)) {
                                            discoveredFavUrl = this.__wdUrl.split('?')[0];
                                        }
                                        return origOpen.apply(this, arguments);
                                    };
                                    XMLHttpRequest.prototype.send = function(body) {
                                        var self = this;
                                        if (looksLikeFavUrl(self.__wdUrl) && (self.__wdMethod === 'PUT' || self.__wdMethod === 'POST')) {
                                            self.addEventListener('loadend', function() {
                                                if ((self.status < 200 || self.status >= 300) && typeof body === 'string') {
                                                    nativeDav(self.__wdMethod, self.__wdUrl, { 'Content-Type': 'application/json', 'Overwrite': 'T' }, body);
                                                }
                                                scheduleSaveToWebDav();
                                            });
                                        }
                                        return origSend.apply(this, arguments);
                                    };
                                    XMLHttpRequest.prototype.__wdFavPatched = true;
                                }

                                function isRelevantStorageKey(k) {
                                    if (!k || k.indexOf('__wd_') === 0 || k.indexOf('wdmedia_') === 0) return false;
                                    return /fav|radio|station|emisora|order|orden|playlist/i.test(k);
                                }

                                var origSetItem = Storage.prototype.setItem;
                                if (!Storage.prototype.__wdFavPatched) {
                                    Storage.prototype.setItem = function(k, v) {
                                        var res = origSetItem.call(this, k, v);
                                        if (!isRestoringOrder && isRelevantStorageKey(String(k))) {
                                            userModifiedLocally = true;
                                            scheduleSaveToWebDav();
                                        }
                                        return res;
                                    };
                                    Storage.prototype.__wdFavPatched = true;
                                }

                                function findFavContainers() {
                                    var selectors = [
                                        '#favoritesList', '#favList', '#favoritos', '#favorites',
                                        '.favorites-list', '.fav-list', '[id*="fav" i]', '[class*="fav" i]'
                                    ];
                                    var out = [];
                                    selectors.forEach(function(sel) {
                                        try {
                                            document.querySelectorAll(sel).forEach(function(el) {
                                                if (!el || el.tagName === 'BUTTON' || el.tagName === 'SELECT' || el.tagName === 'OPTION') return;
                                                if (el.children && el.children.length >= 2 && out.indexOf(el) === -1) {
                                                    out.push(el);
                                                }
                                            });
                                        } catch(e) {}
                                    });
                                    return out;
                                }

                                function extractItemSignature(el) {
                                    if (!el) return '';
                                    var u = el.getAttribute('data-url') || el.getAttribute('data-src') || el.getAttribute('data-stream') || el.getAttribute('data-id') || '';
                                    if (!u) {
                                        var sub = el.querySelector('[data-url],[data-src],[data-stream]');
                                        if (sub) u = sub.getAttribute('data-url') || sub.getAttribute('data-src') || sub.getAttribute('data-stream') || '';
                                    }
                                    var nm = el.getAttribute('data-name') || el.getAttribute('data-title') || '';
                                    if (!nm) {
                                        var nameEl = el.querySelector('.name, .title, .station-name, .fav-name, strong, h3, h4, span');
                                        nm = nameEl ? (nameEl.textContent || '') : (el.textContent || '');
                                    }
                                    nm = nm.replace(/[▲▼↑↓✕×★☆🗑⬆⬇]/g, '').replace(/\s+/g, ' ').trim();
                                    return (u || nm).trim();
                                }

                                function extractDomOrder() {
                                    var containers = findFavContainers();
                                    for (var i = 0; i < containers.length; i++) {
                                        var items = Array.prototype.slice.call(containers[i].children || []);
                                        var sigs = items.map(extractItemSignature).filter(Boolean);
                                        if (sigs.length >= 2) return sigs;
                                    }
                                    return [];
                                }

                                function collectStorageSnapshot() {
                                    var snap = {};
                                    try {
                                        for (var i = 0; i < localStorage.length; i++) {
                                            var k = localStorage.key(i);
                                            if (isRelevantStorageKey(k)) {
                                                snap[k] = localStorage.getItem(k);
                                            }
                                        }
                                    } catch(e) {}
                                    return snap;
                                }

                                async function saveOrderToWebDav() {
                                    if (isRestoringOrder) return;
                                    var payload = {
                                        updatedAt: Date.now(),
                                        favFileUrl: discoveredFavUrl || null,
                                        storageKeys: collectStorageSnapshot(),
                                        domOrder: extractDomOrder()
                                    };
                                    var json = JSON.stringify(payload);
                                    try {
                                        await nativeDav('PUT', orderFileUrl, { 'Content-Type': 'application/json', 'Overwrite': 'T' }, json);
                                        // Si además se descubrió un archivo WebDAV de favoritos JSON y tenemos la clave en storage, sincronizarlo también
                                        if (discoveredFavUrl && /\.json$/i.test(discoveredFavUrl)) {
                                            var bestFavJson = null;
                                            Object.keys(payload.storageKeys).forEach(function(k) {
                                                if (/fav/i.test(k)) {
                                                    var val = payload.storageKeys[k];
                                                    try {
                                                        var p = JSON.parse(val);
                                                        if (Array.isArray(p)) bestFavJson = val;
                                                    } catch(e) {}
                                                }
                                            });
                                            if (bestFavJson) {
                                                await nativeDav('PUT', discoveredFavUrl, { 'Content-Type': 'application/json', 'Overwrite': 'T' }, bestFavJson);
                                            }
                                        }
                                    } catch(e) {}
                                }

                                function scheduleSaveToWebDav() {
                                    if (isRestoringOrder) return;
                                    clearTimeout(pendingSyncTimer);
                                    pendingSyncTimer = setTimeout(saveOrderToWebDav, 350);
                                }

                                function applyDomOrder(domOrder) {
                                    if (!Array.isArray(domOrder) || domOrder.length < 2) return false;
                                    var containers = findFavContainers();
                                    var appliedAny = false;
                                    containers.forEach(function(cont) {
                                        var kids = Array.prototype.slice.call(cont.children || []);
                                        if (kids.length < 2) return;
                                        var sigMap = new Map();
                                        kids.forEach(function(el) {
                                            var s = extractItemSignature(el);
                                            if (s && !sigMap.has(s)) sigMap.set(s, el);
                                        });
                                        var matched = 0;
                                        domOrder.forEach(function(s) { if (sigMap.has(s)) matched++; });
                                        if (matched >= 2) {
                                            var frag = document.createDocumentFragment();
                                            var used = new Set();
                                            domOrder.forEach(function(s) {
                                                var el = sigMap.get(s);
                                                if (el) {
                                                    frag.appendChild(el);
                                                    used.add(el);
                                                }
                                            });
                                            kids.forEach(function(el) {
                                                if (!used.has(el)) frag.appendChild(el);
                                            });
                                            cont.appendChild(frag);
                                            appliedAny = true;
                                        }
                                    });
                                    return appliedAny;
                                }

                                async function restoreOrderFromWebDav() {
                                    try {
                                        var res = await nativeDav('GET', orderFileUrl + '?_t=' + Date.now(), { 'Cache-Control': 'no-store' }, '');
                                        if (!res.ok || !res.body) return;
                                        var data = JSON.parse(res.body);
                                        if (!data || typeof data !== 'object') return;
                                        if (userModifiedLocally) return;

                                        isRestoringOrder = true;
                                        try {
                                            if (data.storageKeys && typeof data.storageKeys === 'object') {
                                                var changedStorage = false;
                                                Object.keys(data.storageKeys).forEach(function(k) {
                                                    if (!isRelevantStorageKey(k)) return;
                                                    var nextVal = data.storageKeys[k];
                                                    if (typeof nextVal === 'string' && localStorage.getItem(k) !== nextVal) {
                                                        origSetItem.call(localStorage, k, nextVal);
                                                        changedStorage = true;
                                                    }
                                                });
                                                if (changedStorage) {
                                                    try { window.dispatchEvent(new Event('storage')); } catch(e) {}
                                                }
                                            }
                                            if (Array.isArray(data.domOrder) && data.domOrder.length >= 2) {
                                                window.__wdCachedFavDomOrder = data.domOrder;
                                                window.__wdReapplyFavDomOrder = function() {
                                                    if (!userModifiedLocally && window.__wdCachedFavDomOrder) {
                                                        applyDomOrder(window.__wdCachedFavDomOrder);
                                                    }
                                                };
                                                applyDomOrder(data.domOrder);
                                                setTimeout(function() { if (!userModifiedLocally) applyDomOrder(data.domOrder); }, 450);
                                                setTimeout(function() { if (!userModifiedLocally) applyDomOrder(data.domOrder); }, 1300);
                                                setTimeout(function() { if (!userModifiedLocally) applyDomOrder(data.domOrder); }, 2500);
                                            }
                                        } finally {
                                            setTimeout(function() { isRestoringOrder = false; }, 1400);
                                        }
                                    } catch(e) {}
                                }

                                // Detectar reordenamiento manual (drag & drop, touch o botones subir/bajar/mover)
                                ['dragend', 'drop', 'touchend'].forEach(function(ev) {
                                    document.addEventListener(ev, function(e) {
                                        if (isRestoringOrder) return;
                                        var target = e && e.target;
                                        if (target && target.closest && target.closest('#favoritesList, #favList, .favorites-list, .fav-list, [id*="fav" i], [class*="fav" i]')) {
                                            userModifiedLocally = true;
                                            scheduleSaveToWebDav();
                                        }
                                    }, true);
                                });

                                document.addEventListener('click', function(e) {
                                    if (isRestoringOrder) return;
                                    var btn = e && e.target && e.target.closest ? e.target.closest('button, [role="button"], a, span, i') : null;
                                    if (!btn) return;
                                    var txt = (btn.textContent || '') + ' ' + (btn.className || '') + ' ' + (btn.title || '') + ' ' + (btn.getAttribute('aria-label') || '');
                                    if (/up|down|move|subir|bajar|orden|sort|drag|arriba|abajo|▲|▼|↑|↓|fav/i.test(txt)) {
                                        if (btn.closest('#favoritesList, #favList, .favorites-list, .fav-list, [id*="fav" i], [class*="fav" i]')) {
                                            userModifiedLocally = true;
                                            scheduleSaveToWebDav();
                                        }
                                    }
                                }, true);

                                var lastDomSig = '';
                                var favDomTimer = null;
                                var favObs = new MutationObserver(function() {
                                    if (isRestoringOrder || favDomTimer) return;
                                    favDomTimer = setTimeout(function() {
                                        favDomTimer = null;
                                        var sig = extractDomOrder().join('|');
                                        if (sig && lastDomSig && sig !== lastDomSig) {
                                            userModifiedLocally = true;
                                            scheduleSaveToWebDav();
                                        }
                                        if (sig) lastDomSig = sig;
                                    }, 250);
                                });
                                if (document.body) {
                                    favObs.observe(document.body, { childList: true, subtree: true });
                                }

                                restoreOrderFromWebDav();
                            } catch(err) {
                                console.error('wdRadioFavOrderSync error:', err);
                            }
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(radioFavoritesOrderSyncHook, null)

                    // Abrir directamente Favoritos al entrar en Radio y corregir desplegable de etiquetas fuera de pantalla
                    val radioAutoOpenFavoritesAndTagFixHook = """
                        (function() {
                            try {
                                if (!window.__wdRadioAutoFavInstalled) {
                                    window.__wdRadioAutoFavInstalled = true;

                                    var favOpened = false;
                                    var userTouchedNav = false;
                                    var lastAttemptAt = 0;

                                    function normTxt(s) {
                                        return String(s || '')
                                            .normalize('NFD')
                                            .replace(/[\u0300-\u036f]/g, '')
                                            .toLowerCase()
                                            .replace(/[^\w\s]/g, ' ')
                                            .replace(/\s+/g, ' ')
                                            .trim();
                                    }

                                    ['pointerdown', 'touchstart', 'keydown'].forEach(function(ev) {
                                        document.addEventListener(ev, function(e) {
                                            if (e && e.isTrusted) {
                                                userTouchedNav = true;
                                            }
                                        }, true);
                                    });

                                    function scoreFavCandidate(el) {
                                        if (!el || el.disabled) return -1;
                                        var tag = (el.tagName || '').toUpperCase();
                                        if (tag === 'INPUT' || tag === 'SELECT' || tag === 'TEXTAREA' || tag === 'OPTION' || tag === 'BODY' || tag === 'HTML' || tag === 'AUDIO' || tag === 'VIDEO') return -1;
                                        var cs = window.getComputedStyle(el);
                                        if (cs.display === 'none' || cs.visibility === 'hidden' || el.offsetParent === null && cs.position !== 'fixed') return -1;

                                        var inStationItem = el.closest && el.closest('.station, .station-card, .station-item, .radio-item, .channel, .channel-item, .channel-card, tr');
                                        var inNavBar = el.closest && el.closest('nav, header, .tabs, .tab-bar, .nav-tabs, .toolbar, .filters, .menu-bar, [role="tablist"]');
                                        if (inStationItem && !inNavBar) return -1;

                                        var txt = normTxt(el.innerText || el.textContent || '');
                                        var title = normTxt((el.title || '') + ' ' + (el.getAttribute('aria-label') || ''));
                                        var attrs = normTxt((el.id || '') + ' ' + (el.className || '') + ' ' + (el.getAttribute('data-tab') || '') + ' ' + (el.getAttribute('data-view') || '') + ' ' + (el.getAttribute('data-section') || '') + ' ' + (el.getAttribute('data-filter') || '') + ' ' + (el.getAttribute('onclick') || ''));

                                        if (/\b(anadir|agregar|add|quitar|remove|eliminar|borrar|delete|guardar|save|toggle|marcar|desmarcar)\b/.test(txt + ' ' + title)) return -1;

                                        var score = -1;
                                        if (txt === 'favoritos' || txt === 'favoritas' || txt === 'favorites' || txt === 'mis favoritos') {
                                            score = 100;
                                        } else if ((el.getAttribute('role') === 'tab' || /\btab\b/.test(el.className || '') || inNavBar) && (txt.indexOf('favorit') !== -1 || title.indexOf('favorit') !== -1 || /\bfav/.test(attrs))) {
                                            score = 90;
                                        } else if (/tabfav|favtab|showfav|openfav|verfav|loadfav|btnfav|favs|favoritos|favorites/.test(attrs)) {
                                            score = 80;
                                        } else if (txt.indexOf('favorit') === 0 || title.indexOf('favorit') === 0) {
                                            score = 65;
                                        }
                                        return score;
                                    }

                                    function isElActive(el) {
                                        if (!el) return false;
                                        if (el.classList && (el.classList.contains('active') || el.classList.contains('selected') || el.classList.contains('is-active') || el.classList.contains('current'))) return true;
                                        if (el.getAttribute('aria-selected') === 'true' || el.getAttribute('aria-pressed') === 'true') return true;
                                        return false;
                                    }

                                    function tryOpenFavorites() {
                                        if (favOpened || userTouchedNav) return;

                                        var nodes = document.querySelectorAll('button, a, [role="tab"], [role="button"], .tab, .tab-btn, .nav-item, .nav-btn, .view-btn, .filter-btn, li, div[onclick], span[onclick]');
                                        var bestEl = null;
                                        var bestScore = -1;
                                        for (var i = 0; i < nodes.length; i++) {
                                            var sc = scoreFavCandidate(nodes[i]);
                                            if (sc > bestScore) {
                                                bestScore = sc;
                                                bestEl = nodes[i];
                                            }
                                        }

                                        if (bestEl && bestScore >= 65) {
                                            if (isElActive(bestEl)) {
                                                favOpened = true;
                                                if (window.__wdReapplyFavDomOrder) setTimeout(window.__wdReapplyFavDomOrder, 200);
                                                return;
                                            }
                                            var now = Date.now();
                                            if (now - lastAttemptAt >= 350) {
                                                lastAttemptAt = now;
                                                try { bestEl.click(); } catch (e) {}
                                                setTimeout(function() {
                                                    if (isElActive(bestEl)) favOpened = true;
                                                    if (window.__wdReapplyFavDomOrder) window.__wdReapplyFavDomOrder();
                                                }, 250);
                                            }
                                            return;
                                        }

                                        // Fallback si el cambio a Favoritos está en un <select> de modo/lista (no el de países)
                                        var selects = document.querySelectorAll('select');
                                        for (var s = 0; s < selects.length; s++) {
                                            var sel = selects[s];
                                            var opts = sel.options || [];
                                            var isCountry = false;
                                            for (var k = 0; k < opts.length; k++) {
                                                var ot = normTxt(opts[k].textContent || '');
                                                if (ot.indexOf('todos los paises') !== -1 || ot === 'spain' || ot === 'espana') {
                                                    isCountry = true;
                                                    break;
                                                }
                                            }
                                            if (isCountry) continue;
                                            for (var j = 0; j < opts.length; j++) {
                                                var ot2 = normTxt(opts[j].textContent || '');
                                                var ov2 = normTxt(opts[j].value || '');
                                                if (ot2 === 'favoritos' || ot2 === 'favorites' || ov2 === 'fav' || ov2 === 'favs' || ov2 === 'favoritos' || ov2 === 'favorites') {
                                                    if (sel.selectedIndex === j) {
                                                        favOpened = true;
                                                        return;
                                                    }
                                                    sel.selectedIndex = j;
                                                    sel.dispatchEvent(new Event('change', { bubbles: true }));
                                                    favOpened = true;
                                                    if (window.__wdReapplyFavDomOrder) setTimeout(window.__wdReapplyFavDomOrder, 250);
                                                    return;
                                                }
                                            }
                                        }
                                    }

                                    [0, 150, 400, 800, 1400, 2200, 3200].forEach(function(ms) {
                                        setTimeout(tryOpenFavorites, ms);
                                    });

                                    var favStartObs = new MutationObserver(function() {
                                        if (favOpened || userTouchedNav) {
                                            favStartObs.disconnect();
                                            return;
                                        }
                                        tryOpenFavorites();
                                    });
                                    if (document.body) {
                                        favStartObs.observe(document.body, { childList: true, subtree: true });
                                        setTimeout(function() { try { favStartObs.disconnect(); } catch(e) {} }, 6000);
                                    }
                                }

                                if (!window.__wdRadioTagDropdownFixInstalled) {
                                    window.__wdRadioTagDropdownFixInstalled = true;

                                    if (!document.getElementById('wd-radio-tag-dropdown-fix-css')) {
                                        var css = document.createElement('style');
                                        css.id = 'wd-radio-tag-dropdown-fix-css';
                                        css.textContent =
                                            'html, body { max-width: 100vw !important; overflow-x: hidden !important; }' +
                                            '[data-wd-tag-fixed="1"] { box-sizing: border-box !important; overflow-y: auto !important; overflow-x: hidden !important; -webkit-overflow-scrolling: touch !important; }' +
                                            '[data-wd-tag-fixed="1"] * { max-width: 100% !important; box-sizing: border-box !important; }';
                                        (document.head || document.documentElement).appendChild(css);
                                    }

                                    var lastTriggerRect = null;
                                    var lastTriggerIsTag = false;
                                    var lastTriggerTs = 0;
                                    var checkTimer = null;

                                    function isTagRelatedElement(el) {
                                        if (!el) return false;
                                        var str = ((el.id || '') + ' ' + (el.className || '') + ' ' + (el.title || '') + ' ' + (el.getAttribute && (el.getAttribute('aria-label') || '') || '') + ' ' + (el.getAttribute && (el.getAttribute('data-action') || '') || '') + ' ' + (el.getAttribute && (el.getAttribute('onclick') || '') || '')).toLowerCase();
                                        if (/tag|etiqueta|genre|genero|label|categ|filtro|filter|chip/.test(str)) return true;
                                        var txt = (el.textContent || '').trim();
                                        if (txt.indexOf('\uD83C\uDFF7') !== -1) return true;
                                        if (el.querySelector && el.querySelector('[class*="tag" i], [class*="label" i], [id*="tag" i], path[d*="20.59"], path[d*="17.63"], path[d*="12 2l"]')) return true;
                                        return false;
                                    }

                                    function isClippedByAncestor(el, rect) {
                                        var p = el.parentElement;
                                        while (p && p !== document.body && p !== document.documentElement) {
                                            var pcs = window.getComputedStyle(p);
                                            var ov = pcs.overflow + ' ' + pcs.overflowX + ' ' + pcs.overflowY;
                                            if (/hidden|clip/.test(ov)) {
                                                var pr = p.getBoundingClientRect();
                                                if (rect.left < pr.left - 2 || rect.right > pr.right + 2 || rect.top < pr.top - 2 || rect.bottom > pr.bottom + 2) {
                                                    return true;
                                                }
                                            }
                                            p = p.parentElement;
                                        }
                                        return false;
                                    }

                                    function isVisibleElement(el) {
                                        if (!el || el.nodeType !== 1) return false;
                                        var cs = window.getComputedStyle(el);
                                        if (cs.display === 'none' || cs.visibility === 'hidden' || parseFloat(cs.opacity || '1') <= 0.05) return false;
                                        if (el.offsetParent === null && cs.position !== 'fixed') return false;
                                        var r = el.getBoundingClientRect();
                                        return r.width >= 30 && r.height >= 24;
                                    }

                                    function clampPopupElement(el) {
                                        if (!isVisibleElement(el)) return;
                                        var tag = (el.tagName || '').toUpperCase();
                                        if (tag === 'HTML' || tag === 'BODY' || tag === 'HEADER' || tag === 'FOOTER' || tag === 'MAIN' || tag === 'SELECT' || tag === 'OPTION' || tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'AUDIO' || tag === 'VIDEO') return;

                                        var vw = document.documentElement.clientWidth || window.innerWidth;
                                        var vh = document.documentElement.clientHeight || window.innerHeight;
                                        var cs = window.getComputedStyle(el);
                                        var r = el.getBoundingClientRect();

                                        // Ignorar fondos de pantalla completa o barras principales fijas que ya caben en pantalla
                                        if (r.width >= vw - 2 && r.height >= vh - 2 && r.left >= -2 && r.top >= -2) return;
                                        var idCls = ((el.id || '') + ' ' + (el.className || '')).toLowerCase();
                                        if ((tag === 'NAV' || /header|navbar|topbar|player-bar|bottom-bar|audio-bar/.test(idCls)) && r.left >= -2 && r.right <= vw + 2 && r.top >= -2 && r.bottom <= vh + 2) return;

                                        var looksLikeDropdown = /tag|etiqueta|genre|genero|dropdown|popover|popup|menu|picker|autocomplete|suggest|filter|categ|modal-list|select-list/.test(idCls + ' ' + (el.getAttribute('role') || '').toLowerCase());
                                        var isFloating = (cs.position === 'absolute' || cs.position === 'fixed');
                                        if (!looksLikeDropdown && !isFloating) return;

                                        var offscreen = (r.left < 6 || r.right > vw - 6 || r.top < 6 || r.bottom > vh - 6 || r.width > vw - 12 || r.height > vh - 16 || el.scrollWidth > el.clientWidth + 4);
                                        var clipped = isClippedByAncestor(el, r);
                                        var recentTagClick = lastTriggerIsTag && (Date.now() - lastTriggerTs) < 1500;
                                        var alreadyFixed = el.getAttribute('data-wd-tag-fixed') === '1';

                                        if (!offscreen && !clipped && !alreadyFixed && !(recentTagClick && looksLikeDropdown)) return;
                                        if (alreadyFixed && !offscreen && el.getAttribute('data-wd-last-trig') === String(lastTriggerTs) && el.getAttribute('data-wd-vw') === (vw + 'x' + vh)) {
                                            return;
                                        }

                                        el.setAttribute('data-wd-tag-fixed', '1');
                                        el.setAttribute('data-wd-last-trig', String(lastTriggerTs));
                                        el.setAttribute('data-wd-vw', vw + 'x' + vh);
                                        if (cs.display === 'flex' && (el.scrollWidth > vw - 16 || r.width > vw - 16)) {
                                            el.style.setProperty('flex-wrap', 'wrap', 'important');
                                        }
                                        el.style.setProperty('position', 'fixed', 'important');
                                        el.style.setProperty('z-index', '2147483000', 'important');
                                        el.style.setProperty('right', 'auto', 'important');
                                        el.style.setProperty('bottom', 'auto', 'important');
                                        el.style.setProperty('margin', '0', 'important');
                                        el.style.setProperty('transform', 'none', 'important');
                                        el.style.setProperty('box-sizing', 'border-box', 'important');
                                        el.style.setProperty('max-width', Math.max(160, vw - 16) + 'px', 'important');
                                        el.style.setProperty('max-height', Math.max(160, vh - 24) + 'px', 'important');
                                        el.style.setProperty('overflow-y', 'auto', 'important');
                                        el.style.setProperty('overflow-x', 'hidden', 'important');
                                        el.style.setProperty('pointer-events', 'auto', 'important');

                                        // Medir origen real de fixed (por si algún ancestro tiene transform/filter)
                                        el.style.setProperty('left', '0px', 'important');
                                        el.style.setProperty('top', '0px', 'important');
                                        var zr = el.getBoundingClientRect();
                                        if (zr.width > vw - 16) {
                                            el.style.setProperty('width', (vw - 16) + 'px', 'important');
                                            zr = el.getBoundingClientRect();
                                        }
                                        var originX = zr.left;
                                        var originY = zr.top;
                                        var w = Math.min(zr.width || 220, vw - 16);
                                        var h = Math.min(zr.height || 180, vh - 24);

                                        var targetLeft;
                                        var targetTop;
                                        if (lastTriggerRect && (Date.now() - lastTriggerTs) < 5000 && lastTriggerRect.width > 0) {
                                            var prefLeft = (lastTriggerRect.left > vw * 0.55)
                                                ? (lastTriggerRect.right - w)
                                                : lastTriggerRect.left;
                                            targetLeft = Math.max(8, Math.min(vw - w - 8, prefLeft));

                                            var spaceBelow = vh - lastTriggerRect.bottom - 12;
                                            var spaceAbove = lastTriggerRect.top - 12;
                                            if (h <= spaceBelow || spaceBelow >= spaceAbove) {
                                                targetTop = Math.max(8, Math.min(lastTriggerRect.bottom + 6, vh - h - 8));
                                                var maxHBelow = Math.max(140, vh - targetTop - 8);
                                                el.style.setProperty('max-height', maxHBelow + 'px', 'important');
                                            } else {
                                                var maxHAbove = Math.max(140, lastTriggerRect.top - 14);
                                                el.style.setProperty('max-height', maxHAbove + 'px', 'important');
                                                var usedH = Math.min(h, maxHAbove);
                                                targetTop = Math.max(8, lastTriggerRect.top - usedH - 6);
                                            }
                                        } else {
                                            targetLeft = Math.max(8, Math.min(vw - w - 8, (vw - w) / 2));
                                            targetTop = Math.max(8, Math.min(vh - h - 8, 64));
                                        }

                                        el.style.setProperty('left', Math.round(targetLeft - originX) + 'px', 'important');
                                        el.style.setProperty('top', Math.round(targetTop - originY) + 'px', 'important');
                                    }

                                    function scanAndFixDropdowns() {
                                        var candidates = document.querySelectorAll(
                                            '[data-wd-tag-fixed="1"], [id*="tag" i], [class*="tag" i], [id*="etiqueta" i], [class*="etiqueta" i], ' +
                                            '[id*="genre" i], [class*="genre" i], [class*="dropdown" i], [id*="dropdown" i], ' +
                                            '[class*="popover" i], [class*="popup" i], [role="menu"], [role="listbox"], ul[class*="menu" i], div[class*="menu" i]'
                                        );
                                        for (var i = 0; i < candidates.length; i++) {
                                            clampPopupElement(candidates[i]);
                                        }
                                        // También revisar cualquier contenedor flotante recién abierto tras pulsar un botón
                                        if ((Date.now() - lastTriggerTs) < 1200) {
                                            var allEls = document.querySelectorAll('div, ul, nav, section');
                                            for (var j = 0; j < allEls.length; j++) {
                                                var el = allEls[j];
                                                var pcs = window.getComputedStyle(el);
                                                if (pcs.position === 'absolute' || pcs.position === 'fixed') {
                                                    clampPopupElement(el);
                                                }
                                            }
                                        }
                                    }

                                    function scheduleDropdownFix() {
                                        if (checkTimer) clearTimeout(checkTimer);
                                        [16, 80, 220, 480].forEach(function(ms) {
                                            setTimeout(scanAndFixDropdowns, ms);
                                        });
                                    }

                                    function captureTrigger(e) {
                                        var t = e && e.target;
                                        var btn = t && t.closest ? t.closest('button, a, [role="button"], [onclick], .btn, .icon-btn, [class*="tag" i], [id*="tag" i], [title*="etiqueta" i], [title*="tag" i], [aria-label*="etiqueta" i], [aria-label*="tag" i]') : null;
                                        if (btn) {
                                            lastTriggerRect = btn.getBoundingClientRect();
                                            lastTriggerIsTag = isTagRelatedElement(btn) || isTagRelatedElement(t);
                                            lastTriggerTs = Date.now();
                                        } else if (t && t.getBoundingClientRect) {
                                            lastTriggerRect = t.getBoundingClientRect();
                                            lastTriggerIsTag = isTagRelatedElement(t);
                                            lastTriggerTs = Date.now();
                                        }
                                    }

                                    ['pointerdown', 'touchstart'].forEach(function(ev) {
                                        document.addEventListener(ev, captureTrigger, true);
                                    });

                                    document.addEventListener('click', function(e) {
                                        captureTrigger(e);
                                        scheduleDropdownFix();
                                    }, true);

                                    window.addEventListener('resize', scanAndFixDropdowns);
                                    window.addEventListener('orientationchange', function() {
                                        setTimeout(scanAndFixDropdowns, 150);
                                    });

                                    var tagObs = new MutationObserver(function(mutations) {
                                        var relevant = false;
                                        for (var m = 0; m < mutations.length; m++) {
                                            var mut = mutations[m];
                                            if (mut.type === 'childList') { relevant = true; break; }
                                            if (mut.type === 'attributes' && mut.attributeName !== 'data-wd-tag-fixed' && mut.attributeName !== 'data-wd-last-trig' && mut.attributeName !== 'data-wd-vw') {
                                                if (mut.target && mut.target.getAttribute && mut.target.getAttribute('data-wd-last-trig') !== String(lastTriggerTs)) {
                                                    relevant = true;
                                                    break;
                                                }
                                            }
                                        }
                                        if (relevant && ((Date.now() - lastTriggerTs) < 2000 || document.querySelector('[data-wd-tag-fixed="1"]'))) {
                                            scheduleDropdownFix();
                                        }
                                    });
                                    if (document.body) {
                                        tagObs.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['style', 'class', 'hidden'] });
                                    }
                                }
                            } catch (err) {
                                console.error('wdRadioAutoFavAndTagFix error:', err);
                            }
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(radioAutoOpenFavoritesAndTagFixHook, null)

                    if (isMobileMode) {
                        return
                    }
                }

                if (url != null && (url.contains("wdradiotvc.html") || url.contains("iptv", ignoreCase = true))) {
                    try {
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } catch (e: Exception) {}
                    // Inject responsive CSS and D-pad navigation for legacy/external IPTV
                    val iptvHelper = """
                        (function() {
                            try {
                                var meta = document.querySelector('meta[name="viewport"]');
                                if (!meta) {
                                    meta = document.createElement('meta');
                                    meta.name = 'viewport';
                                    document.head.appendChild(meta);
                                }
                                meta.content = 'width=device-width, initial-scale=1.0, maximum-scale=2.0, user-scalable=yes';
                                
                                var st = document.createElement('style');
                                st.id = 'iptv-custom-style';
                                st.innerHTML = 'body, html { overflow-x: hidden !important; background: #0a0a0a !important; color: #fff !important; width: 100vw !important; max-width: 100vw !important; margin: 0 !important; padding: 0 !important; } ' +
                                    'aside, .sidebar, .right-sidebar, #sidebar, .side-panel, [class*="sidebar"], [id*="sidebar"] { display: none !important; width: 0 !important; flex: none !important; } ' +
                                    'main, .content, #content, .container, .main-content, video, object, embed { width: 100% !important; max-width: 100% !important; flex: 1 1 100% !important; margin: 0 !important; padding: 0 !important; float: none !important; left: 0 !important; right: 0 !important; } ' +
                                    'button, a, input, select, video, [tabindex], .clickable { min-height: 44px !important; outline: none !important; } ' +
                                    '*:focus, .tv-focused { outline: 4px solid #0075eb !important; outline-offset: 2px !important; transform: scale(1.12) !important; box-shadow: 0 0 20px rgba(0, 117, 235, 0.9) !important; background-color: rgba(0, 117, 235, 0.35) !important; transition: transform 0.15s ease, outline 0.15s ease, box-shadow 0.15s ease !important; z-index: 9999999 !important; } ' +
                                    '.iptv-controls-visible { opacity: 1 !important; visibility: visible !important; display: flex !important; pointer-events: auto !important; transition: opacity 0.25s ease !important; }';
                                document.head.appendChild(st);

                                function cleanSidebar() {
                                    var allElements = document.querySelectorAll('div, aside, section, nav, ul');
                                    allElements.forEach(function(el) {
                                        var text = (el.innerText || '').toLowerCase();
                                        var rect = el.getBoundingClientRect();
                                        var style = window.getComputedStyle(el);
                                        if ((text.includes('lista de canales') || text.includes('filtrar') || text.includes('canal') || style.float === 'right' || (style.position === 'fixed' && rect.right >= window.innerWidth - 120)) && rect.width < 450 && rect.height > 100) {
                                            if (el.children.length < 25) {
                                                el.style.display = 'none';
                                            }
                                        }
                                    });

                                    var containers = document.querySelectorAll('.player-container, #player, video, .main-view, .video-container');
                                    containers.forEach(function(c) {
                                        c.style.width = '100vw';
                                        c.style.maxWidth = '100vw';
                                        c.style.left = '0';
                                        c.style.right = '0';
                                    });
                                }
                                setTimeout(cleanSidebar, 500);
                                setInterval(cleanSidebar, 3000);

                                var iptvHideTimer = null;
                                var areControlsCurrentlyVisible = true;

                                function getControlContainers() {
                                    return document.querySelectorAll('.vjs-control-bar, .controls, #controls, .player-controls, .bottom-bar, .top-bar, .ui-controls, [class*="control-bar"], [class*="controls"], [class*="player-bar"], [id*="controls"]');
                                }

                                function showIptvControls() {
                                    areControlsCurrentlyVisible = true;
                                    try {
                                        var evt = new MouseEvent('mousemove', { bubbles: true, cancelable: true, clientX: 300, clientY: 300, view: window });
                                        document.dispatchEvent(evt);
                                        window.dispatchEvent(evt);
                                        var v = document.querySelector('video');
                                        if (v) {
                                            v.dispatchEvent(evt);
                                            v.dispatchEvent(new MouseEvent('pointermove', { bubbles: true, cancelable: true, clientX: 300, clientY: 300 }));
                                        }
                                    } catch(e) {}

                                    var containers = getControlContainers();
                                    containers.forEach(function(c) {
                                        c.classList.remove('vjs-user-inactive', 'hide', 'hidden', 'fade-out');
                                        c.classList.add('vjs-user-active', 'iptv-controls-visible');
                                        c.style.opacity = '1';
                                        c.style.visibility = 'visible';
                                        c.style.pointerEvents = 'auto';
                                    });

                                    clearTimeout(iptvHideTimer);
                                    iptvHideTimer = setTimeout(function() {
                                        var v = document.querySelector('video');
                                        if (v && !v.paused) {
                                            hideIptvControls();
                                        }
                                    }, 6000);
                                }

                                function hideIptvControls() {
                                    areControlsCurrentlyVisible = false;
                                    var containers = getControlContainers();
                                    containers.forEach(function(c) {
                                        c.classList.remove('iptv-controls-visible', 'vjs-user-active');
                                        c.classList.add('vjs-user-inactive');
                                        c.style.opacity = '0';
                                        c.style.pointerEvents = 'none';
                                    });
                                    document.querySelectorAll('.tv-focused').forEach(function(el) { el.classList.remove('tv-focused'); });
                                }

                                function getFocusableElements() {
                                    var raw = Array.from(document.querySelectorAll('button, a, input, select, [tabindex], video, div[onclick], span[onclick], [class*="btn"], [class*="button"], [class*="icon"], svg'))
                                        .filter(function(el) {
                                            var style = window.getComputedStyle(el);
                                            if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') return false;
                                            var rect = el.getBoundingClientRect();
                                            return rect.width > 10 && rect.height > 10;
                                        });

                                    var inControls = raw.filter(function(el) {
                                        return el.closest('.vjs-control-bar, .controls, #controls, .player-controls, .bottom-bar, .top-bar, [class*="control"]') !== null;
                                    });

                                    return inControls.length > 0 ? inControls : raw;
                                }

                                window.navigateTv = function(dir) {
                                    if (!areControlsCurrentlyVisible) {
                                        showIptvControls();
                                        var focusables = getFocusableElements();
                                        if (focusables.length > 0) {
                                            document.querySelectorAll('.tv-focused').forEach(function(el) { el.classList.remove('tv-focused'); });
                                            focusables[0].classList.add('tv-focused');
                                            try { focusables[0].focus(); } catch(e){}
                                        }
                                        return;
                                    }

                                    showIptvControls();

                                    var focusables = getFocusableElements();
                                    if (focusables.length === 0) return;

                                    var current = document.querySelector('.tv-focused') || document.activeElement;
                                    var currentIndex = focusables.indexOf(current);

                                    if (currentIndex === -1) {
                                        currentIndex = 0;
                                    } else {
                                        if (dir === 'ArrowRight' || dir === 'ArrowDown') {
                                            currentIndex = (currentIndex + 1) % focusables.length;
                                        } else if (dir === 'ArrowLeft' || dir === 'ArrowUp') {
                                            currentIndex = (currentIndex - 1 + focusables.length) % focusables.length;
                                        }
                                    }

                                    document.querySelectorAll('.tv-focused').forEach(function(el) { el.classList.remove('tv-focused'); });
                                    var nextEl = focusables[currentIndex];
                                    nextEl.classList.add('tv-focused');
                                    try { nextEl.focus(); } catch(e){}
                                    try { nextEl.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'nearest' }); } catch(e){}
                                };

                                window.clickFocusedTv = function() {
                                    showIptvControls();
                                    var el = document.querySelector('.tv-focused') || document.activeElement;
                                    if (el) {
                                        if (typeof el.click === 'function') {
                                            el.click();
                                        }
                                        try { el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window })); } catch(e){}
                                        try { el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch(e){}
                                        try { el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true })); } catch(e){}
                                    }
                                };

                                setTimeout(function() {
                                    showIptvControls();
                                    var focusables = getFocusableElements();
                                    if (focusables.length > 0) {
                                        focusables[0].classList.add('tv-focused');
                                        focusables[0].focus();
                                    }
                                }, 800);
                            } catch(e){}
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(iptvHelper, null)
                } else if (url != null && (url.contains("index.html") || url.contains("peliculas-hq.html") || url.contains("wdmediamanager.html"))) {
                    val prefs = getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
                    val mode = prefs.getString("app_version_mode", "tv")
                    if (mode.equals("mobile", ignoreCase = true)) {
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    } else if (url.contains("index.html")) {
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    } else {
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                }

                webView.evaluateJavascript("if (window.initSpatialNavigation) { window.initSpatialNavigation(); }", null)
            }
        }

        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.requestFocus()
    }

    private fun handleUrlScheme(url: String): Boolean {
        if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://")) {
            return false // Let WebView load WebDAV, HTTP and assets
        }

        // Handle intent:// URIs generated by wdMedia
        if (url.startsWith("intent:")) {
            try {
                val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                enrichWithSubtitles(intent, intent.dataString)

                if (isIntentResolvable(intent)) {
                    startActivity(intent)
                    return true
                } else {
                    // Fallback to generic ACTION_VIEW
                    val data = intent.data
                    val type = intent.type
                    if (data != null) {
                        launchGenericPlayer(data.toString(), type ?: "video/*")
                        return true
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Error al abrir reproductor", Toast.LENGTH_SHORT).show()
            }
            return true
        }

        // Handle custom protocol schemes like vlc://, mpv://, nova://
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        if (scheme == "vlc" || scheme == "mpv" || scheme == "nova") {
            val rawPath = url.substringAfter("://")
            val mediaUrl = if (!rawPath.startsWith("http")) "http://$rawPath" else rawPath
            launchPlayerByPackage(mediaUrl, getPackageForScheme(scheme), "video/*")
            return true
        }

        return false
    }

    private fun getPackageForScheme(scheme: String): String {
        return when (scheme) {
            "vlc" -> "org.videolan.vlc"
            "mpv" -> "is.xyz.mpv"
            "nova" -> "org.courville.nova"
            else -> ""
        }
    }

    fun launchPlayerByPackage(mediaUrl: String, packageName: String, mimeType: String, resumePosition: Long = 0L) {
        val uri = Uri.parse(mediaUrl)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndTypeAndNormalize(uri, mimeType)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (resumePosition > 0L) {
                putExtra("position", resumePosition)
                putExtra("from_start", false)
            }
        }

        if (packageName.isNotEmpty()) {
            intent.setPackage(packageName)
        }

        enrichWithSubtitles(intent, mediaUrl)

        try {
            if (isIntentResolvable(intent)) {
                startActivity(intent)
            } else {
                // If requested player is not installed, open generic chooser
                launchGenericPlayer(mediaUrl, mimeType)
            }
        } catch (e: ActivityNotFoundException) {
            launchGenericPlayer(mediaUrl, mimeType)
        }
    }

    private fun launchGenericPlayer(mediaUrl: String, mimeType: String) {
        val uri = Uri.parse(mediaUrl)
        val genericIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndTypeAndNormalize(uri, mimeType)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        enrichWithSubtitles(genericIntent, mediaUrl)
        try {
            val chooser = Intent.createChooser(genericIntent, "Reproducir con...")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(this, "No se encontró ningún reproductor externo", Toast.LENGTH_LONG).show()
        }
    }

    private fun enrichWithSubtitles(intent: Intent, mediaUrl: String?) {
        if (mediaUrl == null) return
        val lastDot = mediaUrl.lastIndexOf('.')
        if (lastDot > 0) {
            val base = mediaUrl.substring(0, lastDot)
            val subUris = listOf(".srt", ".vtt", ".ass", ".ssa").map { ext -> Uri.parse("$base$ext") }.toTypedArray()
            val subUrls = listOf(".srt", ".vtt", ".ass", ".ssa").map { ext -> "$base$ext" }.toTypedArray()

            // VLC subtitle parameters
            intent.putExtra("subtitles_location", subUrls[0])
            intent.putExtra("subs", subUris[0])

            // MPV subtitle parameters
            intent.putExtra("subs", subUris[0])
            intent.putExtra("subs.enable", subUris)

            // Nova Video Player subtitle parameters
            intent.putExtra("subs", subUris[0])
            intent.putExtra("subs.enable", subUris)

            // MX Player subtitle parameters
            intent.putExtra("subs", subUris)
            intent.putExtra("subs.enable", subUris)
            intent.putExtra("subs.name", arrayOf("Subtítulo (SRT)", "Subtítulo (VTT)", "Subtítulo (ASS)", "Subtítulo (SSA)"))
        }
    }

    private fun isIntentResolvable(intent: Intent): Boolean {
        val resolved = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        return resolved.isNotEmpty()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                handleBackButton()
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    webView.evaluateJavascript("window.navigateTv && window.navigateTv('ArrowLeft');", null)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    webView.evaluateJavascript("window.navigateTv && window.navigateTv('ArrowRight');", null)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    webView.evaluateJavascript("window.navigateTv && window.navigateTv('ArrowUp');", null)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    webView.evaluateJavascript("window.navigateTv && window.navigateTv('ArrowDown');", null)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    webView.evaluateJavascript("""
                        (function() {
                            if (typeof window.clickFocusedTv === 'function') {
                                window.clickFocusedTv();
                                return;
                            }
                            var el = document.querySelector('.tv-focused') || document.activeElement;
                            if (el) {
                                if (typeof el.click === 'function') {
                                    el.click();
                                } else {
                                    try { el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window })); } catch(e){}
                                }
                            }
                        })();
                    """.trimIndent(), null)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleBackButton() {
        if (customView != null) {
            webView.webChromeClient?.onHideCustomView()
            return
        }
        val currentUrl = webView.url ?: ""
        if (currentUrl.contains("tv.html")) {
            val js = "(function() { return (typeof window.goBack === 'function') ? window.goBack() : false; })();"
            webView.evaluateJavascript(js) { res ->
                val handled = res?.replace("\"", "")?.trim() == "true"
                if (!handled) {
                    runOnUiThread {
                        webView.loadUrl("file:///android_asset/index.html")
                    }
                }
            }
            return
        }
        if (currentUrl.contains("wdmediamanager.html")) {
            val js = "(function() { return (typeof window.handleManagerBack === 'function') ? window.handleManagerBack() : false; })();"
            webView.evaluateJavascript(js) { res ->
                val handled = res?.replace("\"", "")?.trim() == "true"
                if (!handled) {
                    runOnUiThread {
                        webView.loadUrl("file:///android_asset/peliculas-hq.html")
                    }
                }
            }
            return
        }
        if (currentUrl.contains("peliculas-hq.html")) {
            val js = "(function() { return (typeof window.handleHqBack === 'function') ? window.handleHqBack() : false; })();"
            webView.evaluateJavascript(js) { res ->
                val handled = res?.replace("\"", "")?.trim() == "true"
                if (!handled) {
                    runOnUiThread {
                        webView.loadUrl("file:///android_asset/index.html")
                    }
                }
            }
            return
        }
        if (currentUrl.contains("wdradiotvc.html") || currentUrl.contains("peliculas-dir-mobile.html") || currentUrl.contains("wdmedia.html") || currentUrl.contains("musica.html") || currentUrl.contains("reproduciendo-mpv.html") || currentUrl.contains("peliculas-grandes") || currentUrl.contains("youtube.html") || (currentUrl.contains("iptv", ignoreCase = true) && !currentUrl.contains("index.html"))) {
            if (currentUrl.contains("wdradiotvc.html")) {
                stopNativeRadio()
            }
            runOnUiThread {
                webView.loadUrl("file:///android_asset/index.html")
            }
            return
        }
        val jsCode = """
            (function() {
                try {
                    if (typeof window.handleTvBack === 'function') {
                        var res = window.handleTvBack();
                        if (res === true) return true;
                    }
                    var dv = document.getElementById('details-view');
                    if (dv && window.getComputedStyle(dv).display !== 'none') {
                        var bb = document.getElementById('btn-back');
                        if (bb) { bb.click(); return true; }
                        if (typeof returnToGalleryFromDetails === 'function') { returnToGalleryFromDetails(); return true; }
                    }
                    var gv = document.getElementById('gallery-view');
                    if (gv && window.getComputedStyle(gv).display !== 'none') {
                        if (typeof returnToHome === 'function') { returnToHome(); return true; }
                    }
                } catch(e) {
                    console.error('Back handling error:', e);
                }
                return false;
            })()
        """.trimIndent()

        webView.evaluateJavascript(jsCode) { result ->
            val handled = result?.replace("\"", "")?.trim() == "true"
            if (!handled) {
                runOnUiThread {
                    if (webView.canGoBack()) {
                        webView.goBack()
                    } else {
                        finish()
                    }
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Remote control media key handling
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                handleBackButton()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                webView.evaluateJavascript("document.getElementById('matPlayButton')?.click() || document.getElementById('playPauseBtn')?.click();", null)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                webView.evaluateJavascript("document.getElementById('matAudioPlayer')?.play() || document.getElementById('mainVideo')?.play();", null)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                webView.evaluateJavascript("document.getElementById('matAudioPlayer')?.pause() || document.getElementById('mainVideo')?.pause();", null)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                webView.evaluateJavascript("document.getElementById('matSkipForwardButton')?.click();", null)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                webView.evaluateJavascript("document.getElementById('matSkipBackButton')?.click();", null)
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                webView.evaluateJavascript("document.getElementById('openExtensionsBtn')?.click();", null)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hideSystemUI() {
        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onStart() {
        super.onStart()
        DiagnosticLogger.onActivityStarted("MainActivity")
    }

    override fun onResume() {
        super.onResume()
        DiagnosticLogger.onActivityResumed("MainActivity")
        isScreenTurnedOff = false
        hideSystemUI()
        if (isWebViewPausedByLifecycle) {
            webView.onResume()
            isWebViewPausedByLifecycle = false
        }
        val remSec = SleepTimerManager.getRemainingSeconds()
        val presetMin = SleepTimerManager.getSelectedMinutes()
        webView.evaluateJavascript("""
            if (window.onAppResume) window.onAppResume();
            if (window.refreshLatestPlaysDirectly) window.refreshLatestPlaysDirectly();
            if (window.onSleepTimerTick) window.onSleepTimerTick($remSec, $presetMin);
        """.trimIndent(), null)
    }

    override fun onPause() {
        DiagnosticLogger.onActivityPaused()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isInteractive = pm?.isInteractive ?: true
        val radioActive = radioExoPlayer?.playWhenReady == true || radioExoPlayer?.isPlaying == true
        val hasActiveMedia = radioActive || isWebMediaPlaying
        if (hasActiveMedia || !isInteractive || isScreenTurnedOff) {
            // Mantener WebView activo para que radio/TV/películas no se detengan al apagar la pantalla
            if (hasActiveMedia) {
                val title = activeWebMediaTitle.ifBlank { if (radioActive) "Radio en vivo" else "Reproducción activa" }
                PlaybackKeepAliveService.start(this, title)
            }
        } else {
            webView.onPause()
            isWebViewPausedByLifecycle = true
        }
        super.onPause()
    }

    override fun onStop() {
        DiagnosticLogger.onActivityStopped()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        DiagnosticLogger.onTrimMemory(level)
    }

    override fun onDestroy() {
        SleepTimerManager.unregisterListener(sleepTimerListener)
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (_: Exception) {}
        mainHandler.removeCallbacksAndMessages(null)
        localMediaSyncEngine.cancelSync()
        stopNativeRadio()
        PlaybackKeepAliveService.stop(this)
        rootContainer.removeAllViews()
        webView.destroy()
        super.onDestroy()
    }

    private fun notifyRadioJsState(state: String) {
        runOnUiThread {
            try {
                val quoted = JSONObject.quote(state)
                webView.evaluateJavascript("window._onNativeRadioState && window._onNativeRadioState($quoted);", null)
            } catch (e: Exception) {}
        }
    }

    private fun resolveRadioUrlAndType(rawUrl: String): Pair<String, Boolean> {
        val trimmed = rawUrl.trim()
        if (trimmed.contains(".m3u8", ignoreCase = true)) {
            return Pair(trimmed, true)
        }
        val basePath = trimmed.substringBefore('?').substringBefore('#').lowercase(java.util.Locale.ROOT)
        if (basePath.endsWith(".pls") || basePath.endsWith(".m3u")) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(trimmed).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 6000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "VLC/3.0.20 LibVLC/3.0.20")
                }
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val extracted = if (basePath.endsWith(".pls")) {
                        Regex("""(?im)^File\d+\s*=\s*(https?://\S+)""").find(body)?.groupValues?.get(1)?.trim()
                    } else {
                        body.lineSequence().map { it.trim() }.firstOrNull {
                            it.isNotEmpty() && !it.startsWith("#") && (it.startsWith("http://", true) || it.startsWith("https://", true))
                        }
                    }
                    if (!extracted.isNullOrBlank()) {
                        return Pair(extracted, extracted.contains(".m3u8", ignoreCase = true))
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                try { conn?.disconnect() } catch (e: Exception) {}
            }
        }
        return Pair(trimmed, false)
    }

    private fun probeFinalStreamInfo(url: String, userAgent: String): Pair<String, Boolean> {
        var current = url
        var isHls = current.contains(".m3u8", ignoreCase = true)
        var hops = 0
        while (hops < 5) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6000
                    readTimeout = 6000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept", "*/*")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    if (!loc.isNullOrBlank()) {
                        current = URL(URL(current), loc).toString()
                        if (current.contains(".m3u8", ignoreCase = true)) isHls = true
                        hops++
                        continue
                    }
                }
                val ct = (conn.contentType ?: "").lowercase(java.util.Locale.ROOT)
                if (ct.contains("mpegurl") || current.contains(".m3u8", ignoreCase = true)) {
                    isHls = true
                }
                break
            } catch (e: Exception) {
                break
            } finally {
                try { conn?.disconnect() } catch (e: Exception) {}
            }
        }
        return Pair(current, isHls)
    }

    @OptIn(UnstableApi::class)
    private fun startRadioExoPlayer(
        streamUrl: String,
        isHls: Boolean,
        userAgent: String,
        canRetry: Boolean
    ) {
        try {
            radioExoPlayer?.release()
            radioExoPlayer = null

            val httpDataSourceFactory = DefaultHttpDataSource.Factory()
                .setUserAgent(userAgent)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(15000)

            val renderersFactory = DefaultRenderersFactory(this)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                .setEnableDecoderFallback(true)

            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build()

            val player = ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(DefaultMediaSourceFactory(httpDataSourceFactory))
                .build()
            player.setAudioAttributes(audioAttributes, true)
            player.setWakeMode(C.WAKE_MODE_NETWORK)
            player.volume = currentRadioVolume

            val mediaItemBuilder = MediaItem.Builder().setUri(Uri.parse(streamUrl))
            if (isHls || streamUrl.contains(".m3u8", ignoreCase = true)) {
                mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            player.setMediaItem(mediaItemBuilder.build())

            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_BUFFERING -> notifyRadioJsState("waiting")
                        Player.STATE_READY -> {
                            if (player.isPlaying || player.playWhenReady) {
                                notifyRadioJsState("playing")
                                PlaybackKeepAliveService.start(this@MainActivity, "Radio en vivo")
                            }
                        }
                        Player.STATE_ENDED -> {
                            notifyRadioJsState("ended")
                            if (!isWebMediaPlaying) PlaybackKeepAliveService.stop(this@MainActivity)
                        }
                        Player.STATE_IDLE -> {}
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    notifyRadioJsState(if (isPlaying) "playing" else "paused")
                    if (isPlaying) {
                        PlaybackKeepAliveService.start(this@MainActivity, "Radio en vivo")
                    } else if (!isWebMediaPlaying && player.playbackState != Player.STATE_BUFFERING && !player.playWhenReady) {
                        PlaybackKeepAliveService.stop(this@MainActivity)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (canRetry) {
                        DiagnosticLogger.logWarn("RADIO_EXO", "Reintentando stream con Chrome UA tras ${error.errorCodeName}")
                        val chromeUa = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36"
                        radioJob?.cancel()
                        radioJob = lifecycleScope.launch(Dispatchers.IO + DiagnosticLogger.coroutineExceptionHandler("RADIO_RETRY")) {
                            val (probedUrl, probedHls) = probeFinalStreamInfo(streamUrl, chromeUa)
                            withContext(Dispatchers.Main) {
                                startRadioExoPlayer(probedUrl, probedHls || isHls, chromeUa, false)
                            }
                        }
                    } else {
                        DiagnosticLogger.logError("RADIO_EXO", "Error definitivo reproduciendo radio (${error.errorCodeName})", error)
                        notifyRadioJsState("error")
                        if (!isWebMediaPlaying) PlaybackKeepAliveService.stop(this@MainActivity)
                    }
                }
            })

            radioExoPlayer = player
            player.prepare()
            player.playWhenReady = true
            PlaybackKeepAliveService.start(this, "Radio en vivo")
        } catch (e: Exception) {
            DiagnosticLogger.logError("RADIO_EXO", "Excepción iniciando ExoPlayer de radio", e)
            e.printStackTrace()
            notifyRadioJsState("error")
        }
    }

    private fun playNativeRadio(url: String) {
        if (url.isBlank()) return
        runOnUiThread {
            if (radioExoPlayer != null && url == currentRadioUrl) {
                radioExoPlayer?.playWhenReady = true
                radioExoPlayer?.play()
                PlaybackKeepAliveService.start(this, "Radio en vivo")
                if (radioExoPlayer?.playbackState == Player.STATE_READY) {
                    notifyRadioJsState("playing")
                }
                return@runOnUiThread
            }
            currentRadioUrl = url
            notifyRadioJsState("waiting")
            PlaybackKeepAliveService.start(this, "Radio en vivo")
            radioJob?.cancel()
            val opStart = DiagnosticLogger.logOpStart("RADIO_PLAY", "Iniciando emisora nativa")
            radioJob = lifecycleScope.launch(Dispatchers.IO + DiagnosticLogger.coroutineExceptionHandler("RADIO_PLAY")) {
                val (resolvedUrl, isHls) = resolveRadioUrlAndType(url)
                withContext(Dispatchers.Main) {
                    if (currentRadioUrl == url) {
                        DiagnosticLogger.logOpEnd("RADIO_PLAY", opStart, "isHls=$isHls")
                        startRadioExoPlayer(resolvedUrl, isHls, "VLC/3.0.20 LibVLC/3.0.20", true)
                    }
                }
            }
        }
    }

    private fun pauseNativeRadio() {
        runOnUiThread {
            try {
                radioExoPlayer?.playWhenReady = false
                radioExoPlayer?.pause()
                notifyRadioJsState("paused")
                if (!isWebMediaPlaying) {
                    PlaybackKeepAliveService.stop(this)
                }
            } catch (e: Exception) {}
        }
    }

    private fun stopNativeRadio() {
        radioJob?.cancel()
        radioJob = null
        currentRadioUrl = ""
        runOnUiThread {
            try {
                radioExoPlayer?.stop()
                radioExoPlayer?.release()
                radioExoPlayer = null
                if (!isWebMediaPlaying) {
                    PlaybackKeepAliveService.stop(this)
                }
            } catch (e: Exception) {}
        }
    }

    private fun setNativeRadioVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        currentRadioVolume = clamped
        runOnUiThread {
            try {
                radioExoPlayer?.volume = clamped
            } catch (e: Exception) {}
        }
    }

    inner class AndroidTVBridge(private val context: Context) {
        private var lastLaunchTime = 0L

        @JavascriptInterface
        fun saveSshConfig(server: String, port: String, user: String, pass: String, keyPath: String, keyContent: String, terminalEnabled: Boolean, command: String) {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putString("ssh_server", server)
                .putString("ssh_port", port)
                .putString("ssh_user", user)
                .putString("ssh_pass", CryptoUtils.encrypt(pass))
                .putString("ssh_key_path", keyPath)
                .putBoolean("ssh_terminal_enabled", terminalEnabled)
                .putString("ssh_command", command)
                .apply()

            if (keyContent.isNotBlank()) {
                try {
                    val sshDir = File(context.filesDir, ".ssh")
                    if (!sshDir.exists()) sshDir.mkdirs()
                    val keyFile = File(sshDir, "id_rsa")
                    keyFile.writeText(keyContent)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            runOnUiThread {
                Toast.makeText(context, "Configuración SSH guardada", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun saveSshConfig(server: String, port: String, user: String, pass: String, keyPath: String, keyContent: String, terminalEnabled: Boolean) {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            val currentCommand = prefs.getString("ssh_command", "") ?: ""
            saveSshConfig(server, port, user, pass, keyPath, keyContent, terminalEnabled, currentCommand)
        }

        @JavascriptInterface
        fun saveSshConfig(server: String, port: String, user: String, pass: String, keyPath: String, keyContent: String) {
            saveSshConfig(server, port, user, pass, keyPath, keyContent, false)
        }

        @JavascriptInterface
        fun saveSshConfig(server: String, port: String, command: String) {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            val savedUser = prefs.getString("ssh_user", "") ?: ""
            val savedPass = prefs.getString("ssh_pass", "") ?: ""
            val savedKeyPath = prefs.getString("ssh_key_path", "") ?: ""
            val terminalEnabled = prefs.getBoolean("ssh_terminal_enabled", false)
            saveSshConfig(server, port, savedUser, savedPass, savedKeyPath, "", terminalEnabled, command)
        }

        @JavascriptInterface
        fun executeSshCommand() {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            val serverConfig = prefs.getString("ssh_server", "") ?: ""
            val portStr = prefs.getString("ssh_port", "22") ?: "22"
            val savedUser = prefs.getString("ssh_user", "") ?: ""
            val savedPass = CryptoUtils.decrypt(prefs.getString("ssh_pass", "") ?: "")
            val command = prefs.getString("ssh_command", "") ?: ""

            if (serverConfig.isBlank()) {
                runOnUiThread {
                    Toast.makeText(context, "Configura el Servidor SSH en ajustes primero", Toast.LENGTH_LONG).show()
                }
                return
            }
            if (command.isBlank()) {
                runOnUiThread {
                    Toast.makeText(context, "Configura el Comando SSH en ajustes primero", Toast.LENGTH_LONG).show()
                }
                return
            }

            var username = savedUser.ifBlank { "root" }
            var host = serverConfig
            if (serverConfig.contains("@")) {
                val parts = serverConfig.split("@", limit = 2)
                if (savedUser.isBlank()) username = parts[0]
                host = parts[1]
            }
            val port = portStr.toIntOrNull() ?: 22

            val sshOpStart = DiagnosticLogger.logOpStart("SSH_EXEC", "host=$host:$port")
            lifecycleScope.launch(Dispatchers.IO + DiagnosticLogger.coroutineExceptionHandler("SSH_EXEC")) {
                try {
                    val jsch = JSch()
                    val sshDir = File(filesDir, ".ssh")
                    if (!sshDir.exists()) sshDir.mkdirs()
                    val keyFile = File(sshDir, "id_rsa")
                    if (keyFile.exists() && keyFile.length() > 0) {
                        try {
                            jsch.addIdentity(keyFile.absolutePath)
                        } catch (e: Exception) {
                            DiagnosticLogger.logWarn("SSH_KEY", "No se pudo cargar id_rsa: ${e.message}")
                            e.printStackTrace()
                        }
                    }

                    val session = jsch.getSession(username, host, port)
                    if (savedPass.isNotBlank()) {
                        session.setPassword(savedPass)
                    }
                    session.setConfig("StrictHostKeyChecking", "no")
                    session.connect(10000)

                    val channel = session.openChannel("exec") as ChannelExec
                    channel.setCommand(command)
                    channel.connect(10000)

                    val reader = BufferedReader(InputStreamReader(channel.inputStream))
                    val output = StringBuilder()
                    var line: String? = reader.readLine()
                    while (line != null) {
                        output.append(line).append("\n")
                        val escapedLine = JSONObject.quote(line)
                        withContext(Dispatchers.Main) {
                            webView.evaluateJavascript("window.onSshOutput && window.onSshOutput($escapedLine);", null)
                        }
                        line = reader.readLine()
                    }
                    channel.disconnect()
                    session.disconnect()
                    DiagnosticLogger.logOpEnd("SSH_EXEC", sshOpStart, "exit=OK")

                    withContext(Dispatchers.Main) {
                        val finalRes = output.toString()
                        val escapedRes = JSONObject.quote(finalRes)
                        webView.evaluateJavascript("window.onSshFinished && window.onSshFinished(true, $escapedRes);", null)
                        Toast.makeText(context, "SSH Ejecutado OK", Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    DiagnosticLogger.logOpError("SSH_EXEC", sshOpStart, e, "host=$host:$port")
                    e.printStackTrace()
                    withContext(Dispatchers.Main) {
                        val err = e.message ?: "Error desconocido"
                        val escapedErr = JSONObject.quote(err)
                        webView.evaluateJavascript("window.onSshFinished && window.onSshFinished(false, $escapedErr);", null)
                        Toast.makeText(context, "Error SSH: $err", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        @JavascriptInterface
        fun openInternalPlayer(
            url: String,
            title: String,
            posterUrl: String,
            resumePosition: Long = 0L,
            customPlayerJsonUrl: String = "",
            availableSubtitlesJson: String = "",
            selectedSubtitleUrl: String = ""
        ) {
            runOnUiThread {
                val now = SystemClock.elapsedRealtime()
                if (now - lastLaunchTime < 1000L) {
                    return@runOnUiThread
                }
                lastLaunchTime = now
                try {
                    val uri = Uri.parse(url)
                    val baseUrl = "${uri.scheme}://${uri.authority}"
                    val playerJsonUrl = if (customPlayerJsonUrl.isNotBlank()) {
                        customPlayerJsonUrl
                    } else when {
                        url.contains("TG_Series", ignoreCase = true) || url.contains("series", ignoreCase = true) -> "$baseUrl/db/player_series.json"
                        url.contains("TG_Peliculas", ignoreCase = true) || url.contains("pelicula", ignoreCase = true) -> "$baseUrl/db/player_peliculas.json"
                        else -> "$baseUrl/db/player_media.json"
                    }
                    val intent = Intent(context, InternalPlayerActivity::class.java).apply {
                        putExtra("video_url", url)
                        putExtra("title", title)
                        putExtra("poster_url", posterUrl)
                        putExtra("resume_position", resumePosition)
                        putExtra("player_json_url", playerJsonUrl)
                        if (availableSubtitlesJson.isNotBlank()) {
                            putExtra("available_subtitles_json", availableSubtitlesJson)
                        }
                        if (selectedSubtitleUrl.isNotBlank()) {
                            putExtra("selected_subtitle_url", selectedSubtitleUrl)
                        }
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    context.startActivity(intent)
                } catch (e: Exception) {
                    e.printStackTrace()
                    showToast("Error al iniciar Player Interno: ${e.message}")
                }
            }
        }

        @JavascriptInterface
        fun openInternalPlayer(url: String, title: String, posterUrl: String, resumePosition: Long, customPlayerJsonUrl: String) {
            openInternalPlayer(url, title, posterUrl, resumePosition, customPlayerJsonUrl, "", "")
        }

        @JavascriptInterface
        fun openInternalPlayer(url: String, title: String, posterUrl: String) {
            openInternalPlayer(url, title, posterUrl, 0L, "", "", "")
        }

        @JavascriptInterface
        fun isFireTV(): Boolean {
            return isFireTVDevice()
        }

        @JavascriptInterface
        fun saveLastChannelJson(url: String, jsonBody: String, authUser: String, authPass: String) {
            if (jsonBody.isBlank()) return
            WebDavClientHelper.saveLastChannelAsync(
                context = context.applicationContext,
                rawUrl = url,
                jsonBody = jsonBody,
                authUser = authUser,
                authPass = authPass
            ) { ok, status ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        try {
                            webView.evaluateJavascript(
                                "window.onLastChannelSaved && window.onLastChannelSaved($ok, $status);",
                                null
                            )
                        } catch (_: Exception) {}
                    }
                }
            }
        }

        private fun resolveLastChannelTargetUrl(rawUrl: String): String {
            return WebDavClientHelper.resolveLastChannelTargetUrl(context, rawUrl)
        }

        @JavascriptInterface
        fun playRadioNative(url: String) {
            playNativeRadio(url)
        }

        @JavascriptInterface
        fun pauseRadioNative() {
            pauseNativeRadio()
        }

        @JavascriptInterface
        fun stopRadioNative() {
            stopNativeRadio()
        }

        @JavascriptInterface
        fun setRadioVolumeNative(volume: Float) {
            setNativeRadioVolume(volume)
        }

        @JavascriptInterface
        fun openInternalPlayerLive(
            url: String,
            title: String,
            posterUrl: String,
            channelsJson: String
        ) {
            openInternalPlayerLive(url, title, posterUrl, channelsJson, "", "", "", "")
        }

        @JavascriptInterface
        fun openInternalPlayerLive(
            url: String,
            title: String,
            posterUrl: String,
            channelsJson: String,
            lastChannelUrl: String,
            zapMetaJson: String,
            authUser: String,
            authPass: String
        ) {
            val resolvedLastUrl = resolveLastChannelTargetUrl(lastChannelUrl)
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            val resolvedUser = authUser.ifBlank { prefs.getString("iptv_server_user", "").orEmpty() }
            val resolvedPass = authPass.ifBlank { CryptoUtils.decrypt(prefs.getString("iptv_server_pass", "").orEmpty()) }
            runOnUiThread {
                val now = SystemClock.elapsedRealtime()
                if (now - lastLaunchTime < 800L) {
                    return@runOnUiThread
                }
                lastLaunchTime = now
                try {
                    val intent = Intent(context, InternalPlayerActivity::class.java).apply {
                        putExtra("video_url", url)
                        putExtra("title", title)
                        putExtra("poster_url", posterUrl)
                        putExtra("is_live", true)
                        putExtra("start_at_percentage", 0f)
                        putExtra("preview_list_json", channelsJson)
                        if (resolvedLastUrl.isNotBlank()) putExtra("last_channel_url", resolvedLastUrl)
                        if (zapMetaJson.isNotBlank()) putExtra("zap_meta_json", zapMetaJson)
                        if (resolvedUser.isNotBlank()) putExtra("auth_user", resolvedUser)
                        if (resolvedPass.isNotBlank()) putExtra("auth_pass", resolvedPass)
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    context.startActivity(intent)
                } catch (e: Exception) {
                    e.printStackTrace()
                    showToast("Error al iniciar reproductor nativo: ${e.message}")
                }
            }
        }

        @JavascriptInterface
        fun openInternalPlayerPreview(
            url: String,
            title: String,
            posterUrl: String,
            customPlayerJsonUrl: String,
            previewListJson: String,
            startPercentage: Float,
            playTxtUrl: String = "",
            watchLaterUrl: String = ""
        ) {
            runOnUiThread {
                try {
                    val uri = Uri.parse(url)
                    val baseUrl = "${uri.scheme}://${uri.authority}"
                    val actualPlayTxt = if (playTxtUrl.isNotBlank()) playTxtUrl else "$baseUrl/db/play.txt"
                    val actualWatchLater = if (watchLaterUrl.isNotBlank()) watchLaterUrl else when {
                        url.contains("TG_Series", ignoreCase = true) || url.contains("series", ignoreCase = true) -> "$baseUrl/db/ver_mas_tarde-series.txt"
                        url.contains("TG_Peliculas", ignoreCase = true) || url.contains("pelicula", ignoreCase = true) -> "$baseUrl/db/ver_mas_tarde-peliculas"
                        else -> "$baseUrl/db/ver_mas_tarde-media.txt"
                    }
                    val intent = Intent(context, InternalPlayerActivity::class.java).apply {
                        putExtra("video_url", url)
                        putExtra("title", title)
                        putExtra("poster_url", posterUrl)
                        putExtra("resume_position", 0L)
                        putExtra("player_json_url", customPlayerJsonUrl)
                        putExtra("is_preview_mode", true)
                        putExtra("start_at_percentage", startPercentage)
                        putExtra("preview_list_json", previewListJson)
                        putExtra("play_txt_url", actualPlayTxt)
                        putExtra("watch_later_url", actualWatchLater)
                        val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
                        putExtra("auth_user", prefs.getString("server_user", "") ?: "")
                        putExtra("auth_pass", CryptoUtils.decrypt(prefs.getString("server_pass", "") ?: ""))
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    context.startActivity(intent)
                } catch (e: Exception) {
                    e.printStackTrace()
                    showToast("Error al iniciar Previsualización: ${e.message}")
                }
            }
        }

        @JavascriptInterface
        fun saveServerCredentials(host: String, port: String, user: String, pass: String) {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putString("server_host", host)
                .putString("server_port", port)
                .putString("server_user", user)
                .putString("server_pass", CryptoUtils.encrypt(pass))
                .apply()
        }

        @JavascriptInterface
        fun getDecryptedServerPass(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return CryptoUtils.decrypt(prefs.getString("server_pass", "") ?: "")
        }

        @JavascriptInterface
        fun getDecryptedSshPass(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return CryptoUtils.decrypt(prefs.getString("ssh_pass", "") ?: "")
        }

        @JavascriptInterface
        fun saveIptvCredentials(url: String, user: String, pass: String) {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putString("iptv_server_url", url)
                .putString("iptv_server_user", user)
                .putString("iptv_server_pass", CryptoUtils.encrypt(pass))
                .apply()
        }

        @JavascriptInterface
        fun getDecryptedIptvPass(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return CryptoUtils.decrypt(prefs.getString("iptv_server_pass", "") ?: "")
        }

        @JavascriptInterface
        fun getIptvServerUrl(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return prefs.getString("iptv_server_url", "") ?: ""
        }

        @JavascriptInterface
        fun getIptvServerUser(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return prefs.getString("iptv_server_user", "") ?: ""
        }

        @JavascriptInterface
        fun getServerHost(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return prefs.getString("server_host", "192.168.1.116")?.ifBlank { "192.168.1.116" } ?: "192.168.1.116"
        }

        @JavascriptInterface
        fun saveHqServerCredentials(url: String, user: String, pass: String) {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putString("hq_server_url", url.ifBlank { "http://192.168.1.116:55055" })
                .putString("hq_server_user", user)
                .putString("hq_server_pass", CryptoUtils.encrypt(pass))
                .apply()
        }

        @JavascriptInterface
        fun getHqServerUrl(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return prefs.getString("hq_server_url", "http://192.168.1.116:55055")?.ifBlank { "http://192.168.1.116:55055" } ?: "http://192.168.1.116:55055"
        }

        @JavascriptInterface
        fun getHqServerUser(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return prefs.getString("hq_server_user", "") ?: ""
        }

        @JavascriptInterface
        fun getDecryptedHqServerPass(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return CryptoUtils.decrypt(prefs.getString("hq_server_pass", "") ?: "")
        }

        @JavascriptInterface
        fun openInternalPlayerWithAuth(
            url: String,
            title: String,
            posterUrl: String,
            resumePosition: Long,
            customPlayerJsonUrl: String,
            availableSubtitlesJson: String,
            selectedSubtitleUrl: String,
            authUser: String,
            authPass: String
        ) {
            runOnUiThread {
                val now = SystemClock.elapsedRealtime()
                if (now - lastLaunchTime < 1000L) return@runOnUiThread
                lastLaunchTime = now
                try {
                    val intent = Intent(context, InternalPlayerActivity::class.java).apply {
                        putExtra("video_url", url)
                        putExtra("title", title)
                        putExtra("poster_url", posterUrl)
                        putExtra("resume_position", resumePosition)
                        putExtra("player_json_url", customPlayerJsonUrl)
                        if (availableSubtitlesJson.isNotBlank()) putExtra("available_subtitles_json", availableSubtitlesJson)
                        if (selectedSubtitleUrl.isNotBlank()) putExtra("selected_subtitle_url", selectedSubtitleUrl)
                        if (authUser.isNotBlank()) putExtra("auth_user", authUser)
                        if (authPass.isNotBlank()) putExtra("auth_pass", authPass)
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    context.startActivity(intent)
                } catch (e: Exception) {
                    DiagnosticLogger.logError("HQ_PLAYER", "Error iniciando player con auth", e)
                    showToast("Error al iniciar Player Interno: ${e.message}")
                }
            }
        }

        @JavascriptInterface
        fun webdavRequest(
            callbackId: String,
            method: String,
            url: String,
            headersJson: String,
            bodyText: String,
            authUser: String,
            authPass: String
        ) {
            lifecycleScope.launch(Dispatchers.IO) {
                var ok = false
                var status = 0
                var textResult = ""
                try {
                    val headersMap = mutableMapOf<String, String>()
                    var contentType = "application/xml; charset=utf-8"
                    if (headersJson.isNotBlank()) {
                        try {
                            val obj = JSONObject(headersJson)
                            val keys = obj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val v = obj.optString(k, "")
                                if (k.equals("Content-Type", ignoreCase = true) && v.isNotBlank()) {
                                    contentType = v
                                } else if (v.isNotBlank()) {
                                    headersMap[k] = v
                                }
                            }
                        } catch (_: Exception) {}
                    }
                    val res = WebDavClientHelper.executeWithAuthFallback(
                        context = context,
                        method = method,
                        rawUrl = url,
                        headers = headersMap,
                        bodyText = bodyText,
                        contentType = contentType,
                        explicitUser = authUser,
                        explicitPass = authPass
                    )
                    ok = res.first
                    status = res.second
                    textResult = res.third
                } catch (e: Exception) {
                    status = 0
                    ok = false
                    textResult = e.message ?: "Error de red WebDAV"
                    DiagnosticLogger.logWarn("WEBDAV_REQ", "Error $method $url: ${e.message}")
                }
                val cbJson = JSONObject.quote(callbackId)
                val bodyJson = JSONObject.quote(textResult)
                withContext(Dispatchers.Main) {
                    webView.evaluateJavascript(
                        "window.onNativeWebdavResult && window.onNativeWebdavResult($cbJson, $ok, $status, $bodyJson);",
                        null
                    )
                }
            }
        }

        @JavascriptInterface
        fun checkServerReachable(host: String, port: String, callbackId: String) {
            val cleanHost = host.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .substringBefore("/")
                .substringBefore(":")
            val portInt = port.trim().toIntOrNull() ?: 200
            lifecycleScope.launch(Dispatchers.IO) {
                var reachable = false
                if (cleanHost.isNotBlank()) {
                    try {
                        Socket().use { socket ->
                            socket.connect(InetSocketAddress(cleanHost, portInt), 2200)
                            reachable = true
                        }
                    } catch (_: Exception) {
                        reachable = false
                    }
                    if (!reachable && portInt != 80) {
                        try {
                            Socket().use { socket ->
                                socket.connect(InetSocketAddress(cleanHost, 80), 1800)
                                reachable = true
                            }
                        } catch (_: Exception) {}
                    }
                }
                val cbJson = JSONObject.quote(callbackId)
                withContext(Dispatchers.Main) {
                    webView.evaluateJavascript(
                        "window.onServerReachableResult && window.onServerReachableResult($cbJson, $reachable);",
                        null
                    )
                }
            }
        }

        @JavascriptInterface
        fun setWebMediaActive(active: Boolean, title: String) {
            isWebMediaPlaying = active
            if (active && title.isNotBlank()) {
                activeWebMediaTitle = title
            }
            val radioActive = radioExoPlayer?.playWhenReady == true || radioExoPlayer?.isPlaying == true
            if (active || radioActive) {
                val notifTitle = title.ifBlank { activeWebMediaTitle.ifBlank { "Reproducción activa" } }
                PlaybackKeepAliveService.start(context, notifTitle)
            } else {
                activeWebMediaTitle = ""
                PlaybackKeepAliveService.stop(context)
            }
        }

        @JavascriptInterface
        fun setSleepTimer(minutes: Int) {
            SleepTimerManager.startTimer(context, minutes)
            runOnUiThread {
                val rem = SleepTimerManager.getRemainingSeconds()
                webView.evaluateJavascript("window.onSleepTimerTick && window.onSleepTimerTick($rem, $minutes);", null)
            }
        }

        @JavascriptInterface
        fun cancelSleepTimer() {
            SleepTimerManager.cancelTimer(context)
            runOnUiThread {
                webView.evaluateJavascript("window.onSleepTimerTick && window.onSleepTimerTick(0, 0);", null)
            }
        }

        @JavascriptInterface
        fun getSleepTimerRemainingSeconds(): Long {
            return SleepTimerManager.getRemainingSeconds()
        }

        @JavascriptInterface
        fun getSleepTimerPresetMinutes(): Int {
            return SleepTimerManager.getSelectedMinutes()
        }

        @JavascriptInterface
        fun mirrorUrlToWebDav(
            callbackId: String,
            sourceUrl: String,
            targetUrl: String,
            contentType: String,
            authUser: String,
            authPass: String
        ) {
            lifecycleScope.launch(Dispatchers.IO) {
                var ok = false
                var status = 0
                var msg = ""
                try {
                    val srcReq = Request.Builder().url(sourceUrl).get().build()
                    val bytes = webdavHttpClient.newCall(srcReq).execute().use { srcResp ->
                        if (!srcResp.isSuccessful) {
                            throw IllegalStateException("HTTP ${srcResp.code} descargando origen")
                        }
                        val cType = srcResp.header("Content-Type").orEmpty()
                        if (cType.contains("text/html", ignoreCase = true)) {
                            throw IllegalStateException("La respuesta origen es HTML")
                        }
                        srcResp.body?.bytes() ?: ByteArray(0)
                    }
                    if (bytes.isEmpty()) {
                        throw IllegalStateException("Imagen vacía")
                    }
                    val mediaType = contentType.ifBlank { "image/jpeg" }.toMediaTypeOrNull()
                    val putBuilder = Request.Builder()
                        .url(targetUrl)
                        .put(bytes.toRequestBody(mediaType))
                    if (authUser.isNotBlank() || authPass.isNotBlank()) {
                        putBuilder.header("Authorization", Credentials.basic(authUser, authPass, Charsets.UTF_8))
                    }
                    webdavHttpClient.newCall(putBuilder.build()).execute().use { dstResp ->
                        status = dstResp.code
                        ok = dstResp.isSuccessful
                        if (!ok) {
                            msg = "PUT HTTP $status"
                        }
                    }
                } catch (e: Exception) {
                    ok = false
                    msg = e.message ?: "Error descargando/subiendo imagen"
                    DiagnosticLogger.logWarn("WEBDAV_MIRROR", "Error $sourceUrl -> $targetUrl: $msg")
                }
                val cbJson = JSONObject.quote(callbackId)
                val msgJson = JSONObject.quote(msg)
                withContext(Dispatchers.Main) {
                    webView.evaluateJavascript(
                        "window.onNativeWebdavResult && window.onNativeWebdavResult($cbJson, $ok, $status, $msgJson);",
                        null
                    )
                }
            }
        }

        @JavascriptInterface
        fun openInternalPlayerPreview(
            url: String,
            title: String,
            posterUrl: String,
            customPlayerJsonUrl: String,
            previewListJson: String,
            startPercentage: Float
        ) {
            openInternalPlayerPreview(url, title, posterUrl, customPlayerJsonUrl, previewListJson, startPercentage, "", "")
        }

        @JavascriptInterface
        fun openExternalPlayer(url: String, mode: String, mimeType: String, resumePosition: Long = 0L) {
            runOnUiThread {
                if (mode.equals("interno", ignoreCase = true) || mode.equals("internal", ignoreCase = true)) {
                    val title = url.substringAfterLast("/")
                    openInternalPlayer(url, title, "", resumePosition)
                    return@runOnUiThread
                }
                val pkg = when (mode.lowercase()) {
                    "vlc" -> "org.videolan.vlc"
                    "mpv" -> "is.xyz.mpv"
                    "nova" -> "org.courville.nova"
                    else -> ""
                }
                launchPlayerByPackage(url, pkg, mimeType, resumePosition)
            }
        }

        @JavascriptInterface
        fun openExternalPlayer(url: String, mode: String, mimeType: String) {
            openExternalPlayer(url, mode, mimeType, 0L)
        }

        @JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun downloadFile(url: String, fileName: String) {
            runOnUiThread {
                try {
                    val rawName = if (fileName.isNotBlank()) fileName.substringAfterLast("/") else url.substringAfterLast("/")
                    val cleanName = try {
                        URLDecoder.decode(rawName, "UTF-8").replace("[^a-zA-Z0-9._-]".toRegex(), "_")
                    } catch (e: Exception) {
                        rawName.replace("[^a-zA-Z0-9._-]".toRegex(), "_")
                    }
                    val uri = Uri.parse(url)
                    val request = DownloadManager.Request(uri).apply {
                        setTitle("Descargando $cleanName")
                        setDescription("wdMedia")
                        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, cleanName)
                        setAllowedOverMetered(true)
                        setAllowedOverRoaming(true)
                    }
                    val downloadManager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    downloadManager.enqueue(request)
                    Toast.makeText(context, "Iniciando descarga: $cleanName\nGuardado en carpeta Descargas", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    e.printStackTrace()
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    } catch (ex: Exception) {
                        Toast.makeText(context, "Error al descargar: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        @JavascriptInterface
        fun getFileSizeAsync(url: String, callbackId: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                var size = -1L
                try {
                    val connection = URL(url).openConnection() as HttpURLConnection
                    connection.requestMethod = "HEAD"
                    connection.connectTimeout = 3000
                    connection.readTimeout = 3000
                    size = connection.contentLengthLong
                    connection.disconnect()
                } catch (e: Exception) {}
                withContext(Dispatchers.Main) {
                    webView.evaluateJavascript("if (window.onFileSizeReceived) { window.onFileSizeReceived('$callbackId', $size); }", null)
                }
            }
        }

        @JavascriptInterface
        fun setAppOrientation(mode: String) {
            runOnUiThread {
                try {
                    val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
                    prefs.edit().putString("app_version_mode", mode).apply()
                    if (mode.equals("mobile", ignoreCase = true)) {
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    } else {
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        @JavascriptInterface
        fun saveSelectedPlayer(player: String) {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            prefs.edit().putString("selected_player", player).apply()
        }

        @JavascriptInterface
        fun getSelectedPlayer(): String {
            val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
            return prefs.getString("selected_player", "interno") ?: "interno"
        }

        @JavascriptInterface
        fun isAndroidTv(): Boolean {
            val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager
            return uiModeManager?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        }

        private fun getLocalSubnetPrefix(): String {
            try {
                val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
                for (intf in interfaces) {
                    val addrs = Collections.list(intf.inetAddresses)
                    for (addr in addrs) {
                        if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                            val hostAddress = addr.hostAddress ?: continue
                            val parts = hostAddress.split(".")
                            if (parts.size == 4) {
                                return "${parts[0]}.${parts[1]}.${parts[2]}."
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            return "192.168.1."
        }

        @JavascriptInterface
        fun scanRealCastDevices() {
            lifecycleScope.launch(Dispatchers.IO) {
                val foundDevices = ConcurrentHashMap<String, JSONObject>()

                // 1. SSDP Multicast Probe (Chromecast, Roku, Fire TV, UPnP/DLNA)
                var multicastLock: WifiManager.MulticastLock? = null
                var datagramSocket: DatagramSocket? = null
                try {
                    val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    multicastLock = wifiManager?.createMulticastLock("wdmedia_multicast")?.apply {
                        setReferenceCounted(true)
                        acquire()
                    }
                    val ssdpMsg = "M-SEARCH * HTTP/1.1\r\n" +
                            "HOST: 239.255.255.250:1900\r\n" +
                            "MAN: \"ssdp:discover\"\r\n" +
                            "MX: 2\r\n" +
                            "ST: ssdp:all\r\n\r\n"
                    val ssdpData = ssdpMsg.toByteArray()
                    val socket = DatagramSocket()
                    datagramSocket = socket
                    socket.soTimeout = 1200
                    val packet = DatagramPacket(
                        ssdpData,
                        ssdpData.size,
                        InetAddress.getByName("239.255.255.250"),
                        1900
                    )
                    socket.send(packet)

                    val buffer = ByteArray(2048)
                    val startTime = System.currentTimeMillis()
                    while (System.currentTimeMillis() - startTime < 1200) {
                        try {
                            val receivePacket = DatagramPacket(buffer, buffer.size)
                            socket.receive(receivePacket)
                            val response = String(receivePacket.data, 0, receivePacket.length)
                            val responderIp = receivePacket.address.hostAddress ?: continue

                            var devType = "Dispositivo de Red"
                            if (response.contains("google", ignoreCase = true) || response.contains("cast", ignoreCase = true)) {
                                devType = "Chromecast"
                            } else if (response.contains("android", ignoreCase = true)) {
                                devType = "Android TV"
                            } else if (response.contains("amazon", ignoreCase = true) || response.contains("fire", ignoreCase = true)) {
                                devType = "Fire TV"
                            } else if (response.contains("roku", ignoreCase = true)) {
                                devType = "Roku"
                            }

                            if (!foundDevices.containsKey(responderIp)) {
                                val obj = JSONObject().apply {
                                    put("ip", responderIp)
                                    put("name", "$devType ($responderIp)")
                                    put("type", devType)
                                    put("port", 8008)
                                }
                                foundDevices[responderIp] = obj
                            }
                        } catch (e: Exception) {
                            break
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                } finally {
                    try { datagramSocket?.close() } catch (e: Exception) {}
                    try { multicastLock?.release() } catch (e: Exception) {}
                }

                // 2. Concurrently probe ports 8008 (Chromecast/DIAL), 8060 (Roku), 5555/8080 (Android TV / Fire TV)
                val prefix = getLocalSubnetPrefix()
                val executor = Executors.newFixedThreadPool(30)
                try {
                    for (i in 1..254) {
                        val targetIp = "$prefix$i"
                        executor.execute {
                            var port8008Open = false
                            try {
                                Socket().use { s ->
                                    s.connect(InetSocketAddress(targetIp, 8008), 220)
                                    port8008Open = true
                                }
                            } catch (e: Exception) {}

                            if (port8008Open) {
                                var deviceName = "Chromecast ($targetIp)"
                                var deviceType = "Chromecast"
                                var conn: HttpURLConnection? = null
                                try {
                                    val url = URL("http://$targetIp:8008/setup/eureka_info?params=name,device_info")
                                    conn = url.openConnection() as HttpURLConnection
                                    conn.connectTimeout = 600
                                    conn.readTimeout = 600
                                    if (conn.responseCode == 200) {
                                        val reader = BufferedReader(InputStreamReader(conn.inputStream))
                                        val content = reader.readText()
                                        reader.close()
                                        val json = JSONObject(content)
                                        if (json.has("name")) {
                                            deviceName = json.getString("name")
                                        }
                                        if (json.has("device_info")) {
                                            val dInfo = json.getJSONObject("device_info")
                                            if (dInfo.has("model_name")) {
                                                deviceType = dInfo.getString("model_name")
                                            }
                                        }
                                    }
                                } catch (e: Exception) {
                                } finally {
                                    try { conn?.disconnect() } catch (e: Exception) {}
                                }

                                val devObj = JSONObject().apply {
                                    put("ip", targetIp)
                                    put("name", deviceName)
                                    put("type", deviceType)
                                    put("port", 8008)
                                }
                                foundDevices[targetIp] = devObj
                            } else {
                                var port8060Open = false
                                try {
                                    Socket().use { s ->
                                        s.connect(InetSocketAddress(targetIp, 8060), 200)
                                        port8060Open = true
                                    }
                                } catch (e: Exception) {}

                                if (port8060Open) {
                                    val devObj = JSONObject().apply {
                                        put("ip", targetIp)
                                        put("name", "Roku TV ($targetIp)")
                                        put("type", "Roku")
                                        put("port", 8060)
                                    }
                                    foundDevices[targetIp] = devObj
                                } else {
                                    var port5555Open = false
                                    try {
                                        Socket().use { s ->
                                            s.connect(InetSocketAddress(targetIp, 5555), 200)
                                            port5555Open = true
                                        }
                                    } catch (e: Exception) {}

                                    if (port5555Open) {
                                        val devObj = JSONObject().apply {
                                            put("ip", targetIp)
                                            put("name", "Android TV / Fire TV ($targetIp)")
                                            put("type", "Android TV")
                                            put("port", 5555)
                                        }
                                        foundDevices[targetIp] = devObj
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    executor.shutdown()
                    try {
                        if (!executor.awaitTermination(3500, TimeUnit.MILLISECONDS)) {
                            executor.shutdownNow()
                        }
                    } catch (e: Exception) {
                        executor.shutdownNow()
                    }
                }

                val resultArray = JSONArray()
                for (dev in foundDevices.values) {
                    resultArray.put(dev)
                }

                withContext(Dispatchers.Main) {
                    val jsonStr = JSONObject.quote(resultArray.toString())
                    webView.evaluateJavascript("window.onRealCastDevicesFound && window.onRealCastDevicesFound($jsonStr);", null)
                }
            }
        }

        @JavascriptInterface
        fun castVideoToDevice(url: String, ip: String, deviceType: String, title: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val dialUrl = URL("http://$ip:8008/apps/DefaultMediaReceiver")
                    val conn = dialUrl.openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 1500
                    conn.readTimeout = 1500
                    conn.doOutput = true
                    val postData = "url=" + java.net.URLEncoder.encode(url, "UTF-8")
                    conn.outputStream.use { os ->
                        os.write(postData.toByteArray())
                    }
                    conn.responseCode
                    conn.disconnect()
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                withContext(Dispatchers.Main) {
                    showToast("Transmitiendo \"$title\" a $ip ($deviceType)")
                }
            }
        }

        @JavascriptInterface
        fun sendToExternalCastApp(videoUrl: String, targetType: String, customPackage: String, customAction: String, title: String, posterUrl: String) {
            runOnUiThread {
                try {
                    val targetPkg = when (targetType.lowercase()) {
                        "webvideocaster" -> "com.instantbits.cast.webvideo"
                        "casttotv" -> "cast.video.screenmirroring.casttotv"
                        "custom" -> customPackage.trim().ifBlank { "com.wdmedia.receiver" }
                        else -> ""
                    }

                    val action = if (targetType.lowercase() == "custom" && customAction.isNotBlank()) customAction else Intent.ACTION_VIEW

                    val intent = Intent(action).apply {
                        setDataAndType(Uri.parse(videoUrl), "video/*")
                        putExtra("title", title)
                        putExtra("android.intent.extra.TITLE", title)
                        putExtra("poster", posterUrl)
                        putExtra("poster_url", posterUrl)
                        putExtra("video_url", videoUrl)
                        putExtra("secure_uri", videoUrl)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }

                    if (targetPkg.isNotBlank()) {
                        if (isPackageInstalled(targetPkg)) {
                            intent.setPackage(targetPkg)
                            context.startActivity(intent)
                            showToast("Enviando video a $targetPkg...")
                            return@runOnUiThread
                        } else {
                            showToast("La aplicación ($targetPkg) no está instalada. Abriendo selector...")
                        }
                    }

                    val chooser = Intent.createChooser(intent, "Transmitir video con...")
                    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(chooser)
                } catch (e: Exception) {
                    e.printStackTrace()
                    showToast("Error al enviar video: ${e.message}")
                }
            }
        }

        private fun isPackageInstalled(packageName: String): Boolean {
            return try {
                context.packageManager.getPackageInfo(packageName, 0)
                true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }
        }

        @JavascriptInterface
        fun isLogsEnabled(): Boolean = DiagnosticLogger.isEnabled()

        @JavascriptInterface
        fun setLogsEnabled(enabled: Boolean) {
            DiagnosticLogger.setEnabled(enabled)
        }

        @JavascriptInterface
        fun getDiagnosticLogStatus(): String = DiagnosticLogger.getStatusJson()

        @JavascriptInterface
        fun copyDiagnosticLogsToClipboard(): String = DiagnosticLogger.copyLogsToClipboard(context)

        @JavascriptInterface
        fun clearDiagnosticLogs(): Boolean = DiagnosticLogger.clearLogs()

        @JavascriptInterface
        fun logDiagnosticEvent(level: String, tag: String, message: String) {
            when (level.uppercase(java.util.Locale.ROOT)) {
                "ERROR" -> DiagnosticLogger.logError(tag, message)
                "WARN" -> DiagnosticLogger.logWarn(tag, message)
                else -> DiagnosticLogger.logInfo(tag, message)
            }
        }

        @JavascriptInterface
        fun logPerfEvent(tag: String, durationMs: Long, detail: String) {
            DiagnosticLogger.logPerf(tag, durationMs, detail)
        }

        @JavascriptInterface
        fun setDiagnosticContext(screen: String, action: String, operation: String) {
            DiagnosticLogger.updateContext(
                screen = screen.takeIf { it.isNotBlank() },
                action = action.takeIf { it.isNotBlank() },
                operation = operation.takeIf { it.isNotBlank() }
            )
        }

        @JavascriptInterface
        fun copyTextToClipboard(label: String, text: String): Boolean {
            return try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(label.ifBlank { "wdMedia" }, text))
                true
            } catch (e: Exception) {
                DiagnosticLogger.logError("CLIPBOARD", "Error copiando texto al portapapeles", e)
                false
            }
        }

        @JavascriptInterface
        fun exportJsonToFile(filename: String, jsonContent: String): Boolean {
            return try {
                val safeName = filename.ifBlank { "wdmedia_parametros.json" }
                runOnUiThread {
                    pendingExportJsonText = jsonContent
                    createJsonFileLauncher.launch(safeName)
                }
                true
            } catch (e: Exception) {
                DiagnosticLogger.logError("EXPORT_JSON", "Error abriendo selector de archivo JSON", e)
                false
            }
        }

        @JavascriptInterface
        fun hasLocalStoragePermission(): Boolean {
            return hasLocalMediaPermission()
        }

        @JavascriptInterface
        fun requestLocalStoragePermission() {
            runOnUiThread {
                if (hasLocalMediaPermission()) {
                    webView.evaluateJavascript(
                        "window.onLocalStoragePermissionResult && window.onLocalStoragePermissionResult(true);",
                        null
                    )
                } else {
                    try {
                        requestLocalMediaPermissionLauncher.launch(requiredLocalMediaPermissions())
                    } catch (e: Exception) {
                        DiagnosticLogger.logError("LOCAL_PERM", "Error solicitando permisos de almacenamiento", e)
                        webView.evaluateJavascript(
                            "window.onLocalStoragePermissionResult && window.onLocalStoragePermissionResult(false);",
                            null
                        )
                    }
                }
            }
        }

        @JavascriptInterface
        fun loadLocalStorageSnapshotAsync(
            callbackId: String,
            filterType: String,
            folderPath: String,
            limit: Int,
            offset: Int
        ) {
            lifecycleScope.launch(Dispatchers.IO) {
                val json = try {
                    localMediaRepo.getSnapshotJson(filterType, folderPath, limit, offset)
                } catch (e: Exception) {
                    DiagnosticLogger.logError("LOCAL_SQLITE_READ", "Error leyendo índice local", e)
                    JSONObject().apply {
                        put("error", e.message ?: "Error leyendo índice SQLite")
                        put("folders", JSONArray())
                        put("tracks", JSONArray())
                    }.toString()
                }
                val cbQuoted = JSONObject.quote(callbackId)
                val payloadQuoted = JSONObject.quote(json)
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        webView.evaluateJavascript(
                            "window.onLocalStorageData && window.onLocalStorageData($cbQuoted, $payloadQuoted);",
                            null
                        )
                    }
                }
            }
        }

        @JavascriptInterface
        fun searchLocalStorageAsync(callbackId: String, query: String, filterType: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                val json = try {
                    localMediaRepo.searchJson(query, filterType, 140)
                } catch (e: Exception) {
                    DiagnosticLogger.logError("LOCAL_SQLITE_SEARCH", "Error buscando en índice local", e)
                    JSONObject().apply {
                        put("query", query)
                        put("folders", JSONArray())
                        put("tracks", JSONArray())
                    }.toString()
                }
                val cbQuoted = JSONObject.quote(callbackId)
                val payloadQuoted = JSONObject.quote(json)
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        webView.evaluateJavascript(
                            "window.onLocalStorageData && window.onLocalStorageData($cbQuoted, $payloadQuoted);",
                            null
                        )
                    }
                }
            }
        }

        @JavascriptInterface
        fun isLocalIncrementalSyncRunning(): Boolean {
            return localMediaSyncEngine.isRunning()
        }

        @JavascriptInterface
        fun cancelLocalIncrementalSync() {
            localMediaSyncEngine.cancelSync()
        }

        @JavascriptInterface
        fun startLocalIncrementalSync(forceFull: Boolean): Boolean {
            if (!hasLocalMediaPermission()) {
                requestLocalStoragePermission()
                return false
            }
            return localMediaSyncEngine.startIncrementalSync(
                forceFull = forceFull,
                listener = object : LocalMediaSyncEngine.SyncListener {
                    override fun onProgress(progressJson: String) {
                        val quoted = JSONObject.quote(progressJson)
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                webView.evaluateJavascript(
                                    "window.onLocalIndexProgress && window.onLocalIndexProgress($quoted);",
                                    null
                                )
                            }
                        }
                    }

                    override fun onPartialBatch(batchJson: String) {
                        val quoted = JSONObject.quote(batchJson)
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                webView.evaluateJavascript(
                                    "window.onLocalIndexPartialBatch && window.onLocalIndexPartialBatch($quoted);",
                                    null
                                )
                            }
                        }
                    }

                    override fun onCompleted(summaryJson: String) {
                        val quoted = JSONObject.quote(summaryJson)
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                webView.evaluateJavascript(
                                    "window.onLocalIndexCompleted && window.onLocalIndexCompleted($quoted);",
                                    null
                                )
                            }
                        }
                    }

                    override fun onError(message: String) {
                        val quoted = JSONObject.quote(message)
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                webView.evaluateJavascript(
                                    "window.onLocalIndexError && window.onLocalIndexError($quoted);",
                                    null
                                )
                            }
                        }
                    }
                }
            )
        }

        @JavascriptInterface
        fun openLocalMediaFile(
            filePath: String,
            contentUri: String,
            mediaType: String,
            title: String,
            coverUrl: String,
            mode: String
        ) {
            runOnUiThread {
                val now = SystemClock.elapsedRealtime()
                if (now - lastLaunchTime < 650L) return@runOnUiThread
                lastLaunchTime = now

                val resolvedInternalTarget = when {
                    filePath.isNotBlank() && File(filePath).exists() -> Uri.fromFile(File(filePath)).toString()
                    contentUri.isNotBlank() -> contentUri
                    else -> filePath
                }

                if (mode.equals("interno", ignoreCase = true) || mode.equals("internal", ignoreCase = true)) {
                    try {
                        val intent = Intent(context, InternalPlayerActivity::class.java).apply {
                            putExtra("video_url", resolvedInternalTarget)
                            putExtra("title", title.ifBlank { File(filePath).nameWithoutExtension })
                            putExtra("poster_url", coverUrl)
                            putExtra("resume_position", 0L)
                            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        DiagnosticLogger.logError("LOCAL_PLAYER", "Error abriendo archivo local", e)
                        showToast("Error al abrir archivo local: ${e.message}")
                    }
                    return@runOnUiThread
                }

                // Reproductor externo: usar content:// URI o FileProvider para evitar FileUriExposedException
                val externalUri: Uri = when {
                    contentUri.startsWith("content://") -> Uri.parse(contentUri)
                    filePath.isNotBlank() && File(filePath).exists() -> {
                        try {
                            androidx.core.content.FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                File(filePath)
                            )
                        } catch (_: Exception) {
                            Uri.fromFile(File(filePath))
                        }
                    }
                    else -> Uri.parse(resolvedInternalTarget)
                }

                val pkg = when (mode.lowercase()) {
                    "vlc" -> "org.videolan.vlc"
                    "mpv" -> "is.xyz.mpv"
                    "nova" -> "org.courville.nova"
                    else -> ""
                }
                val mime = if (mediaType == "audio") "audio/*" else "video/*"
                val extIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndTypeAndNormalize(externalUri, mime)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (pkg.isNotEmpty()) setPackage(pkg)
                }
                try {
                    if (isIntentResolvable(extIntent)) {
                        context.startActivity(extIntent)
                    } else {
                        val chooser = Intent.createChooser(
                            Intent(Intent.ACTION_VIEW).apply {
                                setDataAndTypeAndNormalize(externalUri, mime)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            },
                            "Reproducir con..."
                        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        context.startActivity(chooser)
                    }
                } catch (e: Exception) {
                    showToast("No se pudo abrir el reproductor externo")
                }
            }
        }
    }
}
