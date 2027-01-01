/*
 * AppUpdateTest.kt: looking for a new version and its download, against a
 * stand-in for GitHub: an HTTPS server on this computer that answers in the form
 * of GitHub's REST API, as far as the app reads it. Android's installer needs a
 * phone.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import android.content.pm.PackageInstaller
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.concurrent.thread

class AppUpdateTest {
    @get:Rule
    val limit: Timeout = Timeout.seconds(60)

    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val github = MockWebServer().apply {
        useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
        start()
    }
    private val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
    private val page = ReleasePage(
        latest = address("/latest"), files = address("/download"),
        client = OkHttpClient.Builder().sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager).build()
    )
    private val apk = ByteArray(300_000) { (it * 7).toByte() }
    private val wanted = NewVersion("2027-01_01", apk.size.toLong(), sha256(apk))

    @After
    fun stop() = github.shutdown()

    private fun address(path: String) = github.url(path).toString()

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The description of a release, in the form in which GitHub gives it. */
    private fun release(tag: String = "v2027-01_01", name: String = "NASStart-2027-01_01.apk", size: Long = 8_780_188, digest: String? = "sha256:" + "a".repeat(64)) =
        """{"tag_name": "$tag", "draft": false, "assets": [{"name": "LICENSE", "size": 1, "digest": "sha256:${"b".repeat(64)}"},
            {"name": "$name", "size": $size, "digest": ${digest?.let { "\"$it\"" }}, "browser_download_url": "https://example.org/other.apk"}]}"""

    private fun answer(text: String) = github.enqueue(MockResponse().setBody(text))

    private fun messageOf(action: () -> Unit): String = textOf(assertThrows(IOException::class.java) { action() })

    @Test
    fun `a newer version is found with its size and its SHA-256`() {
        answer(release())
        assertEquals(NewVersion("2027-01_01", 8_780_188, "a".repeat(64)), page.newest("2026-12_08"))
        assertEquals(9L, NewVersion("2027-01_01", 8_780_188, "").megabytes)
    }

    @Test
    fun `the same version and an older one are none`() {
        for (installed in listOf("2027-01_01", "2027-01_01-debug", "2027-01_02", "2027-02_01", "2028-01_01")) {
            answer(release())
            assertNull(installed, page.newest(installed))
        }
        for (installed in listOf("2026-12_31", "2026-12_31-debug", "2025-01_02")) {
            answer(release())
            assertEquals(installed, "2027-01_01", page.newest(installed)?.version)
        }
    }

    @Test
    fun `the question to GitHub says nothing about the user or the phone`() {
        answer(release())
        page.newest("2026-12_08")
        val sent = github.takeRequest()
        assertEquals("GET /latest", "${sent.method} ${sent.path}")
        assertEquals("NAS-Start", sent.getHeader("User-Agent"))
        val names = sent.headers.names().map { it.lowercase() }.filter { !it.startsWith(":") }
        assertEquals(emptyList<String>(), names - setOf("user-agent", "host", "connection", "accept-encoding"))
        assertEquals(0L, sent.bodySize)
    }

    @Test
    fun `a file that cannot be checked is not offered`() {
        for (text in listOf(
            release(digest = null), release(digest = "sha256:1234"), release(digest = "md5:" + "a".repeat(64)),
            release(size = 0), release(size = 5_000_000_000), release(name = "NASStart.apk"), """{"tag_name": "v2027-01_01"}"""
        )) {
            answer(text)
            assertTrue(text, "cannot be checked" in messageOf { page.newest("2026-12_08") })
        }
    }

    @Test
    fun `an answer that is not understood ends with a message`() {
        for (text in listOf("", "<html>", "[]", "{}", release(tag = "v2.0"), release(tag = "v2027-01_01/../x"))) {
            answer(text)
            assertTrue(text, "understands" in messageOf { page.newest("2026-12_08") })
        }
        answer(" ".repeat(1_000_001))
        assertTrue("longer" in messageOf { page.newest("2026-12_08") })
    }

    @Test
    fun `each refusal of GitHub has its message`() {
        github.enqueue(MockResponse().setResponseCode(403))
        assertTrue("in an hour" in messageOf { page.newest("2026-12_08") })
        github.enqueue(MockResponse().setResponseCode(404))
        assertTrue("404" in messageOf { page.newest("2026-12_08") })
    }

    @Test
    fun `without the Internet and with a certificate nobody vouches for there is no answer`() {
        answer(release())
        assertTrue("cannot be reached" in messageOf { ReleasePage(latest = address("/latest")).newest("2026-12_08") })
        github.shutdown()
        assertTrue("cannot be reached" in messageOf { page.newest("2026-12_08") })
    }

    @Test
    fun `the file is fetched from the release, also over another address, and arrives unchanged`() {
        github.enqueue(MockResponse().setResponseCode(302).setHeader("Location", address("/elsewhere")))
        github.enqueue(MockResponse().setBody(Buffer().write(apk)))
        val target = ByteArrayOutputStream()
        val percents = mutableListOf<Int>()
        page.download(wanted, target) { percents += it }
        assertArrayEquals(apk, target.toByteArray())
        assertEquals("/download/v2027-01_01/NASStart-2027-01_01.apk", github.takeRequest().path)
        assertEquals("/elsewhere", github.takeRequest().path)
        assertEquals(100, percents.last())
        assertEquals(percents.distinct().sorted(), percents)
    }

    @Test
    fun `an address without TLS is not followed`() {
        val open = MockWebServer().apply { start() }
        github.enqueue(MockResponse().setResponseCode(302).setHeader("Location", open.url("/x").toString()))
        assertTrue("302" in messageOf { page.download(wanted, ByteArrayOutputStream()) {} })
        assertEquals(0, open.requestCount)
        open.shutdown()
    }

    @Test
    fun `another file, a shorter one and a longer one are refused`() {
        val other = apk.copyOf().also { it[150_000] = 1 }
        for (bytes in listOf(other, apk.copyOf(299_999), apk + 1)) {
            github.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val target = ByteArrayOutputStream()
            assertTrue("not the one" in messageOf { page.download(wanted, target) {} })
            assertTrue(target.size() <= apk.size)
        }
    }

    @Test
    fun `a connection that breaks off ends the download`() {
        github.enqueue(MockResponse().setBody(Buffer().write(apk)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertTrue("broke off" in messageOf { page.download(wanted, ByteArrayOutputStream()) {} })
    }

    @Test
    fun `Cancel ends a request that gets no answer`() {
        github.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        thread(isDaemon = true) {
            github.takeRequest()
            page.breakOff()
        }
        messageOf { page.newest("2026-12_08") }
    }

    /** The texts are Android's own: PackageInstallerSession and PackageManager.installStatusToString, in Android 9 and 15. */
    @Test
    fun `only the user's own Cancel needs no reason`() {
        val aborted = PackageInstaller.STATUS_FAILURE_ABORTED
        val unchanged = "The new version was not installed. The app is unchanged."
        assertEquals(unchanged, InstallAnswer.notInstalled(aborted, "INSTALL_FAILED_ABORTED: User rejected permissions"))
        assertEquals(unchanged, InstallAnswer.notInstalled(aborted, null))
        for ((status, reason) in listOf(
            aborted to "INSTALL_FAILED_VERIFICATION_FAILURE: Install not allowed",
            aborted to "INSTALL_FAILED_ABORTED: Session was abandoned",
            PackageInstaller.STATUS_FAILURE_CONFLICT to "INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match"
        )) assertTrue(reason, InstallAnswer.notInstalled(status, reason).endsWith("The app is unchanged. Android says: $reason"))
        assertTrue(InstallAnswer.notInstalled(PackageInstaller.STATUS_FAILURE, null).endsWith("Android says: status 1"))
    }
}
