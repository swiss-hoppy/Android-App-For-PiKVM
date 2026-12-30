/*
 * FakePiKvm.kt: a stand-in PiKVM for the tests of the app. It is never part of
 * the app.
 *
 * It is an HTTPS server on this computer with a self-signed certificate. It
 * answers the app's requests as PiKVM's own program does (read in the source of
 * kvmd 4.246), as far as the app looks at the answers. It is no proof that a
 * real PiKVM answers the same.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * The stand-in. A test says what the NAS's screen shows, and reads what the app has sent. With [alsoSends] it sends
 * this certificate behind its own one: every server can send one whose key it does not have.
 */
class FakePiKvm(alsoSends: X509Certificate? = null) : AutoCloseable {
    /** One request of the app, its path with the parameters. */
    data class Sent(val method: String, val path: String, val body: String, val contentType: String?, val login: Pair<String, String>?)

    /** Everything the app has sent, in this order. */
    val sent = CopyOnWriteArrayList<Sent>()

    /** Only the requests that do something on the NAS: the power button and the keyboard. */
    val actions: List<Sent> get() = sent.filter { it.method == "POST" }

    /** Called for each request before it is answered: a test lets the screen change here. */
    @Volatile var onRequest: (Sent) -> Unit = {}

    /** The requests that are carried out, but whose answer gets lost: the connection ends instead. */
    @Volatile var losesTheAnswerTo: (Sent) -> Boolean = { false }

    /** The requests that never get an answer, while the connection stays. */
    @Volatile var keepsWaiting: (Sent) -> Boolean = { false }

    /** The requests that are refused, each with its HTTP status. */
    @Volatile var refuses: (Sent) -> Int? = { null }

    /** The text on the NAS's screen; null: the NAS sends no picture. */
    @Volatile var screen: String? = ""

    /** The text in the middle of the screen as PiKVM reads it alone, if it differs from [screen]. */
    @Volatile var middle: String? = null

    /** The size of the picture. */
    @Volatile var screenSize: Pair<Int, Int> = 1024 to 768

    /** The NAS's power light; null: PiKVM's power control is switched off. */
    @Volatile var powerLight: Boolean? = false

    /** The user name and the password that PiKVM asks for; null: its login is switched off. */
    @Volatile var login: Pair<String, String>? = null
    @Volatile var keyboardLayouts = listOf("de", "en-us")
    @Volatile var ocrEnabled = true
    @Volatile var ocrLanguages = listOf("eng", "osd")

    private val videoSessions = CopyOnWriteArrayList<WebSocket>()

    private val held = HeldCertificate.Builder().commonName("localhost").build()
    private val server = MockWebServer().apply {
        val behind = listOfNotNull(alsoSends).toTypedArray()
        useHttps(HandshakeCertificates.Builder().heldCertificate(held, *behind).build().sslSocketFactory(), false)
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        start()
    }

    val certificate: X509Certificate = held.certificate

    /** The SHA-256 of the certificate as the app saves it: 64 small hex digits. */
    val fingerprint: String = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    val address: String = "https://localhost:${server.port}"

    /** Settings that fit this PiKVM, unless the test asks for another fingerprint or an extra text. */
    fun config(fingerprint: String = this.fingerprint, extraText: String = "") = AppConfig(address, fingerprint, extraText)

    /** Ends the video sessions that are open, as PiKVM does when it restarts, and gives the app time to notice it. */
    fun endVideoSessions() {
        for (session in videoSessions) session.close(1001, "restart")
        videoSessions.clear()
        Thread.sleep(300)
    }

    override fun close() = server.shutdown()

    private fun answer(request: RecordedRequest): MockResponse {
        val given = request.getHeader("X-KVMD-User")?.let { it to request.getHeader("X-KVMD-Passwd").orEmpty() }
        val entry = Sent(request.method.orEmpty(), request.path.orEmpty(), request.body.clone().readUtf8(), request.getHeader("Content-Type"), given)
        sent += entry
        onRequest(entry)
        if (losesTheAnswerTo(entry)) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        if (keepsWaiting(entry)) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        if (login != null && given != login) return refused(if (given == null) 401 else 403)
        refuses(entry)?.let { return refused(it) }
        val text = screen
        return when ("${entry.method} ${entry.path.substringBefore('?')}") {
            "GET /api/auth/check" -> done()
            "GET /api/hid/keymaps" -> done(
                JSONObject().put("keymaps", JSONObject().put("default", "en-us").put("available", JSONArray(keyboardLayouts)))
            )
            "GET /api/streamer/ocr" -> done(
                JSONObject().put("ocr", JSONObject().put("enabled", ocrEnabled)
                    .put("langs", JSONObject().put("default", JSONArray(listOf("eng"))).put("available", JSONArray(ocrLanguages))))
            )
            "GET /api/atx" -> done(
                JSONObject().put("enabled", powerLight != null).put("busy", false)
                    .put("leds", JSONObject().put("power", powerLight == true).put("hdd", false))
            )
            "GET /api/ws" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    videoSessions += webSocket
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }
            })
            "GET /api/streamer/snapshot" -> when {
                text == null -> refused(503)
                entry.path.contains("ocr=true") -> MockResponse().setHeader("Content-Type", "text/plain")
                    .setBody(if (entry.path.contains("&ocr_left=")) middle ?: text else text)
                else -> MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(picture()))
            }
            "POST /api/atx/power" -> if (powerLight == null) refused(400) else done()
            "POST /api/hid/print", "POST /api/hid/events/send_key", "POST /api/hid/events/send_shortcut" -> done()
            else -> refused(404)
        }
    }

    /** PiKVM's answer when all is well. */
    private fun done(result: JSONObject = JSONObject()): MockResponse = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(JSONObject().put("ok", true).put("result", result).toString())

    private fun refused(status: Int): MockResponse = MockResponse().setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody(JSONObject().put("ok", false).put("result", JSONObject().put("error", "SomeError")).toString())

    /** The beginning and the end of a JPEG picture of this size; nothing looks at what would be between. */
    private fun picture(): ByteArray {
        val (width, height) = screenSize
        return intArrayOf(
            0xFF, 0xD8,
            0xFF, 0xC0, 0, 17, 8, height shr 8, height and 0xFF, width shr 8, width and 0xFF, 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1,
            0xFF, 0xD9
        ).map { it.toByte() }.toByteArray()
    }
}

/** A clock for the tests: its pauses take no time, they only move it on. */
class TestClock : RunClock() {
    private val time = AtomicLong(1_000_000L)

    override fun now(): Long = time.get()
    override fun pause(ms: Long) {
        time.addAndGet(ms)
    }
}
