/*
 * PiKvmClient.kt: everything the app asks of PiKVM (its REST API and its
 * WebSocket, over HTTPS), and CertificateReader, which reads PiKVM's certificate
 * for the settings page.
 *
 * PiKVM is trusted by the saved fingerprint of its certificate, and gets its
 * login with each request. The passphrase goes out in one request that is never
 * repeated.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Minimal PiKVM REST + WebSocket client. The exact leaf certificate is pinned on every connection. [password] belongs
 * to the user name in the settings; without a user name the app connects without a login.
 */
class PiKvmClient(
    private val config: AppConfig,
    private val password: String = ""
) {
    private val pin = config.normalizedPin()
    private val tls = createPinnedTls(pin)

    // The video session that is open now, or null.
    private val videoSession = AtomicReference<WebSocket?>(null)

    // What Cancel may break off: the request that only reads something and runs now, and a video session that is just
    // being opened. The request with the passphrase never stands here.
    @Volatile private var reading: HttpsURLConnection? = null
    @Volatile private var opening: WebSocket? = null

    // After Cancel nothing that only reads is tried again.
    @Volatile private var brokenOff = false

    /** Is a video session open? Without one PiKVM's picture can be an old one, and the app neither reads nor types. */
    val videoSessionOpen: Boolean get() = videoSession.get() != null

    /** Cancel: breaks off what only reads something. A request that types or presses is never broken off. */
    fun breakOff() {
        brokenOff = true
        reading?.disconnect()
        opening?.cancel()
    }

    /**
     * Stops with a message unless PiKVM lets the app in, knows the en-us keyboard, has OCR with English and controls the
     * NAS's power button. Returns whether PiKVM sees the NAS's power light on.
     */
    fun checkConnectionAndFeatures(): Boolean {
        request("GET", "/api/auth/check")

        val keymaps = JSONObject(request("GET", "/api/hid/keymaps"))
            .optJSONObject("result")
            ?.optJSONObject("keymaps")
            ?.optJSONArray("available")
        val hasUsLayout = keymaps != null && (0 until keymaps.length()).any { keymaps.optString(it) == "en-us" }
        if (!hasUsLayout) throw IOException("PiKVM does not report the en-us keyboard layout as available.")

        val ocr = JSONObject(request("GET", "/api/streamer/ocr"))
            .optJSONObject("result")
            ?.optJSONObject("ocr")
            ?: throw IOException("PiKVM did not return OCR service information.")
        if (!ocr.optBoolean("enabled", false)) {
            throw IOException("PiKVM OCR is disabled. Enable the OCR service on PiKVM before using automatic LUKS detection.")
        }
        val languages = ocr.optJSONObject("langs")?.optJSONArray("available")
        val hasEnglish = languages != null && (0 until languages.length()).any { languages.optString(it) == "eng" }
        if (!hasEnglish) throw IOException("PiKVM OCR is enabled but English OCR data (eng) is not installed.")
        return powerLedOn()
            ?: throw IOException("PiKVM's power control (ATX) is switched off in its configuration, so the app can neither press the NAS's power button nor see its power light.")
    }

    /**
     * PiKVM normally starts its video streamer when a WebSocket client connects.
     * Keep this stream=1 session open while polling the snapshot/OCR endpoint.
     */
    fun openVideoSession(): AutoCloseable {
        val okClient = OkHttpClient.Builder()
            .sslSocketFactory(tls.socketFactory, tls.trustManager)
            .hostnameVerifier { _, _ -> true }
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(10, TimeUnit.SECONDS)
            .build()

        val opened = AtomicBoolean(false)
        val failure = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        val wsUrl = config.baseUrl.trimEnd('/')
            .replaceFirst(Regex("^https://", RegexOption.IGNORE_CASE), "wss://") + "/api/ws?stream=1"
        val request = Request.Builder()
            .url(wsUrl)
            .apply { for ((name, value) in login()) header(name, value) }
            .build()

        val socket = okClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.set(true)
                videoSession.set(webSocket)
                latch.countDown()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                // Drain PiKVM state/event messages; video itself is fetched through the snapshot API.
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                videoSession.compareAndSet(webSocket, null)
                failure.set(response?.let { "PiKVM opened no video session: ${statusText(it.code)}" }
                    ?: "PiKVM video WebSocket failed: ${textOf(t)}")
                latch.countDown()
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                // PiKVM ends the session, for example because it restarts.
                videoSession.compareAndSet(webSocket, null)
                webSocket.close(1000, null)
            }
        })

        opening = socket
        val connected = try {
            latch.await(12, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            socket.cancel()
            okClient.dispatcher.executorService.shutdown()
            Thread.currentThread().interrupt()
            throw IOException("Interrupted while opening the PiKVM video session")
        } finally {
            opening = null
        }
        if (!connected || !opened.get()) {
            socket.cancel()
            okClient.dispatcher.executorService.shutdown()
            throw IOException(failure.get() ?: "Timed out opening PiKVM's video session")
        }

        return AutoCloseable {
            videoSession.compareAndSet(socket, null)
            socket.close(1000, "NAS startup sequence complete")
            okClient.dispatcher.executorService.shutdown()
            okClient.connectionPool.evictAll()
        }
    }

    /** Opens a short video session and returns what PiKVM sees, as a text for the user. */
    fun readScreenOnce(extraMarker: String, clock: RunClock = RunClock()): String = openVideoSession().use {
        clock.pause(1_000L)
        ScreenScanner(this, extraMarker).firstScan(clock) { if (brokenOff) throw InterruptedException("Cancelled.") }.report()
    }

    /** PiKVM's "on" action: a short press of the NAS's power button, only if its power light is off. */
    fun powerOn() {
        request("POST", "/api/atx/power?action=on")
    }

    /** The NAS power LED as PiKVM sees it, or null if PiKVM's ATX control is disabled. */
    fun powerLedOn(): Boolean? {
        val result = JSONObject(request("GET", "/api/atx")).optJSONObject("result") ?: return null
        if (!result.optBoolean("enabled", false)) return null
        return result.optJSONObject("leds")?.optBoolean("power")
    }

    /** Short power-button press, only if the NAS is on (PiKVM's "off" action). Linux treats it as a normal shutdown request. */
    fun pressPowerShort() {
        request("POST", "/api/atx/power?action=off")
    }

    /** Size of the current video frame, or null when PiKVM has no video signal. */
    fun frameSize(): Pair<Int, Int>? {
        val jpeg = try {
            requestBytes("/api/streamer/snapshot")
        } catch (e: HttpStatusException) {
            if (e.statusCode == 503) return null else throw e
        }
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        return options.outWidth to options.outHeight
    }

    /**
     * Returns null when PiKVM reports that no snapshot is available yet; an empty string is a valid blank OCR frame.
     * [region] is left, top, right, bottom in pixels; PiKVM crops to it (then enlarges 2x) before OCR.
     */
    fun readOcr(region: IntArray? = null): String? {
        if (!videoSessionOpen) throw IOException("PiKVM video session ended; refusing to use a possibly stale OCR frame.")
        val crop = region?.let { "&ocr_left=${it[0]}&ocr_top=${it[1]}&ocr_right=${it[2]}&ocr_bottom=${it[3]}" } ?: ""
        val text = try {
            request(
                method = "GET",
                path = "/api/streamer/snapshot?ocr=true&ocr_langs=eng$crop",
                readTimeoutMs = 40_000
            )
        } catch (e: HttpStatusException) {
            if (e.statusCode == 503) null else throw e
        }
        if (!videoSessionOpen) throw IOException("PiKVM video session ended while reading OCR.")
        return text
    }

    /**
     * Types the passphrase on the NAS's keyboard, without Enter: one request that is never repeated. PiKVM answers after
     * the last key, so a long passphrase gets more time.
     */
    fun typeLuksPassphrase(passphrase: String) {
        if (!videoSessionOpen) throw NotSentException("PiKVM's video session is not open any more; refusing to send the LUKS passphrase.")
        // PiKVM reads the literal request body as text; do not URL-encode special characters.
        request(
            method = "POST",
            path = "/api/hid/print?keymap=en-us&slow=true&delay=0.02",
            body = passphrase.toByteArray(Charsets.UTF_8),
            contentType = "text/plain; charset=utf-8",
            readTimeoutMs = 12_000 + typingTimeMs(passphrase)
        )
    }

    /**
     * Presses Ctrl+U on the NAS's keyboard, which empties the line of the prompt. (Only GRUB's own prompt takes no notice
     * of it.) False: this PiKVM is older than version 4.79 and cannot press two keys with one request.
     */
    fun emptyLine(): Boolean {
        try {
            request("POST", "/api/hid/events/send_shortcut?keys=ControlLeft,KeyU")
        } catch (e: HttpStatusException) {
            if (e.statusCode == 404) return false else throw e
        }
        return true
    }

    /** Presses Enter on the NAS's keyboard. */
    fun pressEnter() {
        if (!videoSessionOpen) throw NotSentException("PiKVM's video session is not open any more; refusing to press Enter.")
        // With no state parameter, PiKVM emits both key-down and key-up events.
        request("POST", "/api/hid/events/send_key?key=Enter")
    }

    /** One GET request whose answer is not text: the picture of the screen. */
    private fun requestBytes(path: String): ByteArray {
        val connection = (URL(config.baseUrl.trimEnd('/') + path).openConnection() as HttpsURLConnection)
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 15_000
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.sslSocketFactory = tls.socketFactory
            connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            for ((name, value) in login()) connection.setRequestProperty(name, value)
            reading = connection
            val code = connection.responseCode
            if (code !in 200..299) throw HttpStatusException(code, statusText(code))
            return connection.inputStream.use { it.readBytes() }
        } finally {
            reading = null
            connection.disconnect()
        }
    }

    /**
     * One request to PiKVM. Any status but 2xx ends in an [HttpStatusException], no connection in a [NotSentException].
     * Each POST types or presses something, so it has a body of fixed length, an empty one if there is nothing to send:
     * without it the HTTP library may send the request again by itself when the answer gets lost.
     */
    private fun request(
        method: String,
        path: String,
        body: ByteArray? = if (method == "POST") ByteArray(0) else null,
        contentType: String? = null,
        readTimeoutMs: Int = 12_000
    ): String {
        val connection = (URL(config.baseUrl.trimEnd('/') + path).openConnection() as HttpsURLConnection)
        try {
            connection.requestMethod = method
            connection.connectTimeout = 8_000
            connection.readTimeout = readTimeoutMs
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.sslSocketFactory = tls.socketFactory
            // The exact certificate is pinned above; PiKVM's self-signed certificate may not have an IP SAN.
            connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            connection.setRequestProperty("Accept", "application/json, text/plain, */*")
            for ((name, value) in login()) connection.setRequestProperty(name, value)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                connection.setFixedLengthStreamingMode(body.size)
            }
            if (method == "GET") reading = connection
            try {
                connection.connect()
            } catch (e: IOException) {
                throw NotSentException("No connection to PiKVM: ${textOf(e)}", e)
            }
            if (body != null) connection.outputStream.use { it.write(body) }
            val responseCode = connection.responseCode
            val stream = if (responseCode in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (responseCode !in 200..299) throw HttpStatusException(responseCode, statusText(responseCode))
            return response
        } finally {
            reading = null
            connection.disconnect()
        }
    }

    /**
     * The login as PiKVM takes it with each request; empty without a user name. The HTTP libraries put a value that they
     * refuse into the text of their error, so a password with such a character stops here, before they see it.
     */
    private fun login(): Map<String, String> {
        if (config.pikvmUser.isEmpty()) return emptyMap()
        if (password.any { it !in ' '..'~' }) {
            throw IOException("The saved PiKVM password has characters that PiKVM does not take. Enter it again in Settings.")
        }
        return mapOf("X-KVMD-User" to config.pikvmUser, "X-KVMD-Passwd" to password)
    }

    /** What PiKVM means with a status other than 2xx. */
    private fun statusText(code: Int): String = when {
        code == 401 || (code == 403 && config.pikvmUser.isEmpty()) ->
            "PiKVM asks for a login. Enter its user name and password in Settings."
        code == 403 ->
            "PiKVM refuses the login. Enter its user name and password again in Settings. (The app cannot log in to a PiKVM that also asks for a one-time code.)"
        else -> "PiKVM returned HTTP $code"
    }

    /** TLS that accepts one certificate only: the one with this SHA-256 fingerprint. */
    private fun createPinnedTls(expectedSha256: String): PinnedTls {
        val trustManager = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificates are not accepted")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) throw CertificateException("PiKVM supplied no TLS certificate")
                val actual = MessageDigest.getInstance("SHA-256")
                    .digest(chain[0].encoded)
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    throw CertificateException("PiKVM TLS certificate fingerprint does not match the saved pin")
                }
            }
        }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        return PinnedTls(context.socketFactory, trustManager)
    }
}

/** How long PiKVM can need at most to type this text: up to four key events for each character, with a pause at each. */
fun typingTimeMs(text: String): Int = text.length * 120

/**
 * Reads the PiKVM certificate fingerprint for the setup screen. Only the TLS handshake happens:
 * no request, password or passphrase is sent. The user compares the result with PiKVM's own before saving.
 */
object CertificateReader {
    /** The SHA-256 fingerprint of the certificate that answers at this address, whichever it is. */
    fun readSha256(baseUrl: String, limitMs: Long = 20_000L): String {
        val url = URL(AppConfig.normalizeBaseUrl(baseUrl) ?: throw IOException("Enter the PiKVM address first."))
        val captured = AtomicReference<X509Certificate?>(null)
        val capture = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificates are not accepted")
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                captured.set(chain?.firstOrNull())
            }
        }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(capture), SecureRandom())
        val port = if (url.port == -1) 443 else url.port
        val socket = context.socketFactory.createSocket() as javax.net.ssl.SSLSocket
        val tooSlow = AtomicBoolean(false)
        try {
            // soTimeout counts anew for each part of the answer. The time for all of them together has a limit of its own.
            withTimeLimit(limitMs, stop = { tooSlow.set(true); runCatching { socket.close() } }) {
                socket.connect(java.net.InetSocketAddress(url.host, port), 8_000)
                socket.soTimeout = 8_000
                socket.startHandshake()
            }
        } catch (e: IOException) {
            if (tooSlow.get()) throw IOException("It did not finish the connection within ${limitMs / 1000} seconds. Is it really PiKVM that answers at this address?")
            throw e
        } finally {
            runCatching { socket.close() }
        }
        val cert = captured.get() ?: throw IOException("PiKVM did not present a certificate.")
        return MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            .joinToString(":") { "%02X".format(it.toInt() and 0xff) }
    }
}

/** The pinned TLS in the two forms that HttpsURLConnection and OkHttp take. */
private data class PinnedTls(
    val socketFactory: javax.net.ssl.SSLSocketFactory,
    val trustManager: X509TrustManager
)

/** PiKVM answered, but with another status than 2xx. */
class HttpStatusException(val statusCode: Int, message: String) : IOException(message)

/** The request did not go out at all: what it should do was certainly not done. */
class NotSentException(message: String, cause: Throwable? = null) : IOException(message, cause)
