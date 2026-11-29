package com.example

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

object WebDavClientHelper {

    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val backgroundSyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastChannelMutex = Mutex()
    private val latestLastChannelSeq = AtomicLong(0L)
    private val random = SecureRandom()

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    private fun sanitizeHost(rawHost: String?): String {
        val cleaned = rawHost.orEmpty().trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
        return cleaned.ifBlank { "192.168.1.116" }
    }

    fun resolveLastChannelTargetUrl(context: Context, rawUrl: String): String {
        val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
        val serverHost = sanitizeHost(prefs.getString("server_host", "192.168.1.116"))
        val normalized = normalizeUrl(rawUrl)
        if (normalized.isBlank()) {
            val configured = normalizeUrl(prefs.getString("iptv_server_url", "").orEmpty())
            if (configured.isBlank()) {
                return "http://$serverHost/dav/web/wdtv/last_channel.json"
            }
            return resolveLastChannelTargetUrl(context, configured)
        }
        val noQuery = normalized.substringBefore("?").substringBefore("#")
        if (noQuery.endsWith("last_channel.json", ignoreCase = true)) {
            return noQuery
        }
        if (noQuery.matches(Regex(".*\\.(txt|m3u8?|json)$", RegexOption.IGNORE_CASE))) {
            val parent = noQuery.substringBeforeLast("/", "")
            return if (parent.isNotBlank()) "$parent/last_channel.json" else "http://$serverHost/dav/web/wdtv/last_channel.json"
        }
        return if (noQuery.endsWith("/")) "${noQuery}last_channel.json" else "$noQuery/last_channel.json"
    }

    data class CredPair(val user: String, val pass: String)

    private fun buildCandidateCredentials(
        context: Context,
        explicitUser: String,
        explicitPass: String,
        targetUrl: String
    ): List<CredPair> {
        val list = mutableListOf<CredPair>()
        fun addUnique(u: String, p: String) {
            val cu = u.trim()
            if (cu.isBlank() && p.isBlank()) return
            if (list.none { it.user == cu && it.pass == p }) {
                list.add(CredPair(cu, p))
            }
        }

        addUnique(explicitUser, explicitPass)
        val prefs = context.getSharedPreferences("wdmedia_prefs", Context.MODE_PRIVATE)
        val iptvU = prefs.getString("iptv_server_user", "").orEmpty()
        val iptvP = CryptoUtils.decrypt(prefs.getString("iptv_server_pass", "").orEmpty())
        addUnique(iptvU, iptvP)

        val hqUrl = prefs.getString("hq_server_url", "").orEmpty()
        val hqU = prefs.getString("hq_server_user", "").orEmpty()
        val hqP = CryptoUtils.decrypt(prefs.getString("hq_server_pass", "").orEmpty())
        if (hqUrl.isNotBlank() && targetUrl.contains(normalizeUrl(hqUrl).substringAfter("://").substringBefore("/"), ignoreCase = true)) {
            addUnique(hqU, hqP)
        }

        val mainU = prefs.getString("server_user", "").orEmpty()
        val mainP = CryptoUtils.decrypt(prefs.getString("server_pass", "").orEmpty())
        addUnique(mainU, mainP)

        // Intentar sin credenciales como respaldo solo si no había ninguna configurada o al final
        list.add(CredPair("", ""))
        return list
    }

    private fun md5Hex(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    private fun parseDigestParams(header: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val raw = header.removePrefix("Digest").removePrefix("digest").trim()
        val regex = Regex("""(\w+)\s*=\s*(?:"([^"]*)"|([^,\s]+))""")
        for (match in regex.findAll(raw)) {
            val key = match.groupValues[1].lowercase(Locale.ROOT)
            val valStr = match.groupValues[2].ifEmpty { match.groupValues[3] }
            map[key] = valStr
        }
        return map
    }

    private fun buildDigestAuthHeader(
        method: String,
        requestUri: String,
        user: String,
        pass: String,
        wwwAuthHeader: String
    ): String? {
        if (!wwwAuthHeader.trim().startsWith("Digest", ignoreCase = true)) return null
        val params = parseDigestParams(wwwAuthHeader)
        val realm = params["realm"] ?: return null
        val nonce = params["nonce"] ?: return null
        val qopRaw = params["qop"] ?: ""
        val qop = qopRaw.split(",").map { it.trim() }.firstOrNull { it == "auth" }
        val opaque = params["opaque"]
        val algorithm = params["algorithm"] ?: "MD5"

        val ha1Raw = md5Hex("$user:$realm:$pass")
        val ha1 = if (algorithm.equals("MD5-sess", ignoreCase = true)) {
            val cnonceTmp = "%08x".format(random.nextInt())
            md5Hex("$ha1Raw:$nonce:$cnonceTmp")
        } else {
            ha1Raw
        }
        val ha2 = md5Hex("${method.uppercase(Locale.ROOT)}:$requestUri")

        val nc = "00000001"
        val cnonce = "%08x".format(random.nextInt())
        val response = if (qop != null) {
            md5Hex("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
        } else {
            md5Hex("$ha1:$nonce:$ha2")
        }

        val sb = StringBuilder()
        sb.append("Digest username=\"").append(user).append("\", ")
        sb.append("realm=\"").append(realm).append("\", ")
        sb.append("nonce=\"").append(nonce).append("\", ")
        sb.append("uri=\"").append(requestUri).append("\", ")
        if (qop != null) {
            sb.append("qop=").append(qop).append(", ")
            sb.append("nc=").append(nc).append(", ")
            sb.append("cnonce=\"").append(cnonce).append("\", ")
        }
        sb.append("response=\"").append(response).append("\"")
        if (!opaque.isNullOrBlank()) {
            sb.append(", opaque=\"").append(opaque).append("\"")
        }
        return sb.toString()
    }

    private fun attachCookieIfAny(reqBuilder: Request.Builder, url: String) {
        try {
            val cookie = CookieManager.getInstance().getCookie(url)
            if (!cookie.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookie)
            }
        } catch (_: Exception) {}
    }

    private fun executeSingleRequest(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        contentType: String?,
        cred: CredPair,
        digestChallenge: String? = null
    ): Triple<Int, String, String?> {
        val m = method.uppercase(Locale.ROOT)
        val reqBuilder = Request.Builder().url(url)
        headers.forEach { (k, v) ->
            if (!k.equals("Content-Type", ignoreCase = true) && !k.equals("Authorization", ignoreCase = true) && v.isNotBlank()) {
                reqBuilder.header(k, v)
            }
        }
        attachCookieIfAny(reqBuilder, url)

        if (digestChallenge != null && (cred.user.isNotBlank() || cred.pass.isNotBlank())) {
            val parsedUri = Uri.parse(url)
            val pathWithQuery = (parsedUri.encodedPath ?: "/") + (parsedUri.encodedQuery?.let { "?$it" } ?: "")
            val digestHeader = buildDigestAuthHeader(m, pathWithQuery, cred.user, cred.pass, digestChallenge)
            if (digestHeader != null) {
                reqBuilder.header("Authorization", digestHeader)
            }
        } else if (cred.user.isNotBlank() || cred.pass.isNotBlank()) {
            reqBuilder.header("Authorization", Credentials.basic(cred.user, cred.pass, Charsets.UTF_8))
        }

        val reqBody = when (m) {
            "GET", "HEAD", "DELETE", "MKCOL", "MOVE" -> null
            "PROPFIND" -> if (bodyBytes == null || bodyBytes.isEmpty()) null else bodyBytes.toRequestBody(contentType?.toMediaTypeOrNull())
            else -> (bodyBytes ?: ByteArray(0)).toRequestBody(contentType?.toMediaTypeOrNull())
        }
        reqBuilder.method(m, reqBody)

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val code = resp.code
            val wwwAuth = resp.header("WWW-Authenticate")
            val text = if (m == "HEAD") "" else (resp.body?.string() ?: "")
            return Triple(code, text, wwwAuth)
        }
    }

    private fun ensureParentCollections(targetUrl: String, cred: CredPair) {
        try {
            val uri = Uri.parse(targetUrl)
            val base = "${uri.scheme}://${uri.authority}"
            val segments = uri.pathSegments
            if (segments.size <= 1) return
            val sb = StringBuilder(base)
            for (i in 0 until segments.size - 1) {
                sb.append("/").append(Uri.encode(segments[i]))
                val dirUrl = sb.toString() + "/"
                try {
                    val (code, _, wwwAuth) = executeSingleRequest("MKCOL", dirUrl, emptyMap(), null, null, cred, null)
                    if (code == 401 && wwwAuth != null && wwwAuth.contains("Digest", ignoreCase = true) && (cred.user.isNotBlank() || cred.pass.isNotBlank())) {
                        executeSingleRequest("MKCOL", dirUrl, emptyMap(), null, null, cred, wwwAuth)
                    }
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    fun executeWithAuthFallback(
        context: Context,
        method: String,
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        bodyText: String? = null,
        contentType: String? = null,
        explicitUser: String = "",
        explicitPass: String = ""
    ): Triple<Boolean, Int, String> {
        val url = normalizeUrl(rawUrl)
        if (url.isBlank()) return Triple(false, 0, "URL vacía")
        val bodyBytes = bodyText?.toByteArray(Charsets.UTF_8)
        val candidates = buildCandidateCredentials(context, explicitUser, explicitPass, url)

        var lastCode = 0
        var lastBody = ""
        for (cred in candidates) {
            try {
                var (code, body, wwwAuth) = executeSingleRequest(
                    method, url, headers, bodyBytes, contentType, cred, null
                )
                if (code == 401 && wwwAuth != null && wwwAuth.contains("Digest", ignoreCase = true) && (cred.user.isNotBlank() || cred.pass.isNotBlank())) {
                    val digestRes = executeSingleRequest(
                        method, url, headers, bodyBytes, contentType, cred, wwwAuth
                    )
                    code = digestRes.first
                    body = digestRes.second
                }
                lastCode = code
                lastBody = body
                if (code in 200..299 || code == 207) {
                    return Triple(true, code, body)
                }
                if (code != 401 && code != 403) {
                    // No es fallo de credenciales; devolvemos resultado real para que el llamador decida fallback (405/409/404)
                    return Triple(false, code, body)
                }
            } catch (e: Exception) {
                lastBody = e.message ?: "Error de red"
            }
        }
        return Triple(false, lastCode, lastBody)
    }

    fun saveLastChannelAsync(
        context: Context,
        rawUrl: String,
        jsonBody: String,
        authUser: String,
        authPass: String,
        onComplete: ((Boolean, Int) -> Unit)? = null
    ) {
        if (jsonBody.isBlank()) {
            onComplete?.invoke(false, 0)
            return
        }
        val appCtx = context.applicationContext
        val mySeq = latestLastChannelSeq.incrementAndGet()
        backgroundSyncScope.launch(DiagnosticLogger.coroutineExceptionHandler("IPTV_LAST_CH")) {
            val res = saveLastChannelJson(
                context = appCtx,
                rawUrl = rawUrl,
                jsonBody = jsonBody,
                authUser = authUser,
                authPass = authPass,
                requestSeq = mySeq
            )
            onComplete?.invoke(res.first, res.second)
        }
    }

    suspend fun saveLastChannelJson(
        context: Context,
        rawUrl: String,
        jsonBody: String,
        authUser: String,
        authPass: String,
        requestSeq: Long = -1L
    ): Pair<Boolean, Int> = withContext(NonCancellable) {
        lastChannelMutex.withLock {
            if (requestSeq > 0L && requestSeq < latestLastChannelSeq.get()) {
                return@withLock Pair(true, 200)
            }
            val appCtx = context.applicationContext
            val targetUrl = resolveLastChannelTargetUrl(appCtx, rawUrl)
            if (targetUrl.isBlank() || jsonBody.isBlank()) return@withLock Pair(false, 0)

            val headers = mapOf("Overwrite" to "T")
            var res = executeWithAuthFallback(
                context = appCtx,
                method = "PUT",
                rawUrl = targetUrl,
                headers = headers,
                bodyText = jsonBody,
                contentType = "application/json; charset=utf-8",
                explicitUser = authUser,
                explicitPass = authPass
            )

            // Algunos servidores WebDAV rechazan cabecera Overwrite en PUT (400 / 412): reintentar PUT estándar
            if (!res.first && (res.second == 400 || res.second == 412)) {
                res = executeWithAuthFallback(
                    context = appCtx,
                    method = "PUT",
                    rawUrl = targetUrl,
                    headers = emptyMap(),
                    bodyText = jsonBody,
                    contentType = "application/json; charset=utf-8",
                    explicitUser = authUser,
                    explicitPass = authPass
                )
            }

            // Si falta el directorio padre (409 Conflict o 404 Not Found), crear carpeta padre con MKCOL y reintentar
            if (!res.first && (res.second == 409 || res.second == 404)) {
                val candidates = buildCandidateCredentials(appCtx, authUser, authPass, targetUrl)
                for (c in candidates.take(2)) {
                    ensureParentCollections(targetUrl, c)
                }
                res = executeWithAuthFallback(
                    context = appCtx,
                    method = "PUT",
                    rawUrl = targetUrl,
                    headers = headers,
                    bodyText = jsonBody,
                    contentType = "application/json; charset=utf-8",
                    explicitUser = authUser,
                    explicitPass = authPass
                )
            }

            // Si el servidor no soporta PUT (405 Method Not Allowed / 501 Not Implemented), reintentar con POST
            if (!res.first && (res.second == 405 || res.second == 501)) {
                res = executeWithAuthFallback(
                    context = appCtx,
                    method = "POST",
                    rawUrl = targetUrl,
                    headers = emptyMap(),
                    bodyText = jsonBody,
                    contentType = "application/json; charset=utf-8",
                    explicitUser = authUser,
                    explicitPass = authPass
                )
            }

            if (!res.first) {
                DiagnosticLogger.logWarn("IPTV_LAST_CH", "Fallo guardando last_channel.json HTTP ${res.second} en $targetUrl: ${res.third.take(160)}")
            } else {
                DiagnosticLogger.logInfo("IPTV_LAST_CH", "Guardado last_channel.json OK (HTTP ${res.second}) en $targetUrl")
            }
            return@withLock Pair(res.first, res.second)
        }
    }
}
