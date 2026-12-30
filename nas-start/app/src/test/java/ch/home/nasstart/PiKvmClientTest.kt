/*
 * PiKvmClientTest.kt: the app's requests to PiKVM against a stand-in (FakePiKvm):
 * only the PiKVM with the saved certificate gets one, and each does what its
 * function says.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class PiKvmClientTest {
    @get:Rule
    val limit: Timeout = Timeout.seconds(60)

    private val kvm = FakePiKvm()
    private val client = PiKvmClient(kvm.config())

    @After
    fun stop() = kvm.close()

    /** The message of the exception that [action] ends with, and of those behind it. */
    private fun messagesOf(action: () -> Unit): String {
        val error = assertThrows(IOException::class.java) { action() }
        return generateSequence<Throwable>(error) { it.cause }.joinToString(" / ") { "${it.javaClass.simpleName}: ${it.message}" }
    }

    @Test
    fun aPiKvmWithAnotherCertificateGetsNoRequest() {
        val other = PiKvmClient(kvm.config(fingerprint = "0".repeat(64)))
        val requests = listOf<() -> Unit>(
            { other.checkConnectionAndFeatures() }, { other.powerOn() }, { other.pressPowerShort() }, { other.frameSize() }
        )
        for (request in requests) {
            val messages = messagesOf(request)
            assertTrue(messages, messages.contains("fingerprint does not match the saved pin"))
        }
        val messages = messagesOf { other.readScreenOnce("", TestClock()) }
        // Java puts a word of its own before the reason.
        assertTrue(messages, Regex("PiKVM video WebSocket failed: .*fingerprint does not match the saved pin").containsMatchIn(messages))
        assertEquals(emptyList<FakePiKvm.Sent>(), kvm.sent)
    }

    /** A server proves only for its own certificate, the first one it sends, that it has the key. */
    @Test
    fun anotherCertificateInTheChainDoesNotCount() {
        FakePiKvm(alsoSends = kvm.certificate).use { impostor ->
            val messages = messagesOf { PiKvmClient(impostor.config(fingerprint = kvm.fingerprint)).powerOn() }
            assertTrue(messages, messages.contains("fingerprint does not match the saved pin"))
            assertEquals(emptyList<FakePiKvm.Sent>(), impostor.sent)
        }
    }

    @Test
    fun theFingerprintIsReadWithoutARequest() {
        val read = CertificateReader.readSha256(kvm.address)
        assertEquals(kvm.fingerprint.uppercase().chunked(2).joinToString(":"), read)
        assertEquals(kvm.fingerprint, kvm.config(fingerprint = read).normalizedPin())
        assertEquals(emptyList<FakePiKvm.Sent>(), kvm.sent)
    }

    @Test
    fun theConnectionTestOnlyAsks() {
        client.checkConnectionAndFeatures()
        assertEquals(listOf("/api/auth/check", "/api/hid/keymaps", "/api/streamer/ocr", "/api/atx"), kvm.sent.map { it.path })
        assertEquals(emptyList<FakePiKvm.Sent>(), kvm.actions)
    }

    @Test
    fun theConnectionTestNamesWhatIsMissing() {
        kvm.powerLight = null
        assertTrue(messagesOf { client.checkConnectionAndFeatures() }.contains("PiKVM's power control (ATX) is switched off"))
        kvm.ocrLanguages = listOf("deu")
        assertTrue(messagesOf { client.checkConnectionAndFeatures() }.contains("English OCR data (eng) is not installed"))
        kvm.ocrEnabled = false
        assertTrue(messagesOf { client.checkConnectionAndFeatures() }.contains("PiKVM OCR is disabled"))
        kvm.keyboardLayouts = listOf("de")
        assertTrue(messagesOf { client.checkConnectionAndFeatures() }.contains("does not report the en-us keyboard layout"))
        kvm.login = "admin" to "the right & one"
        assertTrue(messagesOf { client.checkConnectionAndFeatures() }.contains("PiKVM asks for a login."))
    }

    @Test
    fun theLoginGoesWithEachRequest() {
        val login = "admin" to "the right & one"
        kvm.login = login
        kvm.screen = "Please unlock disk sda3_crypt: "
        val known = PiKvmClient(kvm.config().copy(pikvmUser = "admin"), "the right & one")
        known.checkConnectionAndFeatures()
        known.openVideoSession().use {
            known.frameSize()
            known.readOcr()
            known.emptyLine()
            known.typeLuksPassphrase("secret")
            known.pressEnter()
        }
        assertEquals(setOf(login), kvm.sent.map { it.login }.toSet())

        val wrong = PiKvmClient(kvm.config().copy(pikvmUser = "admin"), "a wrong one")
        val messages = messagesOf { wrong.checkConnectionAndFeatures() } + messagesOf { wrong.openVideoSession() }
        assertEquals(messages, 2, messages.split("PiKVM refuses the login.").size - 1)
        assertFalse(messages, messages.contains("a wrong one"))
    }

    /** The HTTP libraries put a value that they refuse into the text of their error. */
    @Test
    fun aPasswordThatCannotBeSentIsInNoMessage() {
        val other = PiKvmClient(kvm.config().copy(pikvmUser = "admin"), "one\ntwo")
        val messages = messagesOf { other.powerOn() } + messagesOf { other.openVideoSession() }
        assertFalse(messages, messages.contains("two"))
        assertEquals(emptyList<FakePiKvm.Sent>(), kvm.sent)
    }

    /** Only then the app may say that nothing was pressed or typed. */
    @Test
    fun theAppKnowsWhetherPiKvmCanHaveGotARequest() {
        kvm.losesTheAnswerTo = { true }
        val lost = assertThrows(IOException::class.java) { client.powerOn() }
        assertFalse(lost.toString(), lost is NotSentException || lost is HttpStatusException)
        kvm.close()
        assertThrows(NotSentException::class.java) { client.powerOn() }
    }

    @Test
    fun cancelBreaksOffARequestThatOnlyReads() {
        kvm.keepsWaiting = { it.path == "/api/hid/keymaps" }
        val over = AtomicBoolean(false)
        thread {
            while (!over.get()) {
                client.breakOff()
                Thread.sleep(100)
            }
        }
        val begun = System.nanoTime()
        assertThrows(Exception::class.java) { client.checkConnectionAndFeatures() }
        over.set(true)
        assertTrue("before PiKVM's time is over", System.nanoTime() - begun < 8_000_000_000L)
    }

    /** A server that takes the connection and says nothing. */
    @Test
    fun theFingerprintIsNotWaitedForWithoutAnEnd() {
        ServerSocket(0).use { silent ->
            val message = messagesOf { CertificateReader.readSha256("https://localhost:${silent.localPort}", limitMs = 1_000L) }
            assertTrue(message, message.contains("It did not finish the connection within 1 seconds."))
        }
    }

    @Test
    fun thePassphraseIsSentAsItIs() {
        val passphrase = "a b&c=d+e%20\"\\/?#~^`|<>"
        client.openVideoSession().use { client.typeLuksPassphrase(passphrase) }
        val typed = kvm.actions.single()
        assertEquals("/api/hid/print?keymap=en-us&slow=true&delay=0.02", typed.path)
        assertEquals(passphrase, typed.body)
        assertEquals("text/plain; charset=utf-8", typed.contentType)
    }

    @Test
    fun withoutAVideoSessionNothingIsTypedOrRead() {
        for (session in listOf("not yet opened", "closed again")) {
            if (session == "closed again") client.openVideoSession().close()
            assertTrue(session, messagesOf { client.typeLuksPassphrase("secret") }.contains("refusing to send the LUKS passphrase"))
            assertTrue(session, messagesOf { client.pressEnter() }.contains("refusing to press Enter"))
            assertTrue(session, messagesOf { client.readOcr() }.contains("video session ended"))
        }
        assertEquals(emptyList<FakePiKvm.Sent>(), kvm.actions)
    }

    @Test
    fun theMiddleOfTheScreenIsReadIfTheWholeOneSaysNothing() {
        val prompt = "Please unlock disk sda3_crypt: "
        val ocr = "/api/streamer/snapshot?ocr=true&ocr_langs=eng"
        val middle = "$ocr&ocr_left=384&ocr_top=540&ocr_right=1536&ocr_bottom=993"
        kvm.screenSize = 1920 to 1080
        kvm.middle = prompt
        client.openVideoSession().use {
            kvm.screen = "GRUB loading"
            assertEquals(ScreenScanner.Result(1920 to 1080, prompt, true, ""), ScreenScanner(client, "").scan())
            // A login on the whole screen: whatever stands in the middle of it is no prompt.
            kvm.screen = "nas login: "
            assertEquals(ScreenScanner.Result(1920 to 1080, "nas login: ", false, ""), ScreenScanner(client, "").scan())
        }
        assertEquals(
            listOf("/api/streamer/snapshot", ocr, middle, "/api/streamer/snapshot", ocr),
            kvm.sent.map { it.path }.filter { it.startsWith("/api/streamer/") }
        )
    }

    /** "Show what PiKVM reads". */
    @Test
    fun showingTheScreenPressesNothing() {
        kvm.screen = "Please unlock disk sda3_crypt: "
        val report = client.readScreenOnce("", TestClock())
        assertTrue(report, report.contains("sda3_crypt") && report.endsWith("This looks like the unlock prompt."))
        assertEquals(emptyList<FakePiKvm.Sent>(), kvm.actions)
    }

    /** Cancel during "Show what PiKVM reads": what was broken off is not tried again. */
    @Test
    fun cancelEndsTheReadingOfTheScreen() {
        kvm.keepsWaiting = { it.path == "/api/streamer/snapshot" }
        val over = AtomicBoolean(false)
        thread {
            while (!over.get()) {
                if (kvm.sent.any { it.path == "/api/streamer/snapshot" }) client.breakOff()
                Thread.sleep(100)
            }
        }
        val error = assertThrows(Exception::class.java) { client.readScreenOnce("", TestClock()) }
        over.set(true)
        assertEquals("Cancelled.", error.message)
    }

    @Test
    fun withoutAPictureThereIsNoPrompt() {
        kvm.screen = null
        client.openVideoSession().use {
            assertNull(client.frameSize())
            assertNull(client.readOcr())
            assertEquals(ScreenScanner.Result(null, "", false, ""), ScreenScanner(client, "").scan())
        }
    }

    @Test
    fun thePowerLightAndThePowerButton() {
        assertEquals(false, client.powerLedOn())
        kvm.powerLight = true
        assertEquals(true, client.powerLedOn())
        client.pressPowerShort()
        kvm.powerLight = null
        assertNull("PiKVM's power control is switched off", client.powerLedOn())
        assertTrue(messagesOf { client.powerOn() }.contains("PiKVM returned HTTP 400"))
        assertEquals(listOf("/api/atx/power?action=off", "/api/atx/power?action=on"), kvm.actions.map { it.path })
    }
}
