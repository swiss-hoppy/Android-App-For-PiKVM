/*
 * AppConfigTest.kt: what the user may type into the settings and what the app
 * makes of it, and the secrets as they are packed for encryption.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppConfigTest {
    private val pin = "0123456789abcdef".repeat(4)
    private val hostKey = "SHA256:" + "Ab+/".repeat(10) + "xyz"
    private val complete = AppConfig("https://192.168.1.50", pin, "", "192.168.1.20", "somebody", hostKey)

    @Test
    fun anAddressBecomesItsHostAndPort() {
        val forms = mapOf(
            "192.168.1.50" to "https://192.168.1.50",
            " https://192.168.1.50/ " to "https://192.168.1.50",
            "https://pikvm.example/kvm/" to "https://pikvm.example",
            "https://192.168.1.50:443" to "https://192.168.1.50",
            "192.168.1.50:8443" to "https://192.168.1.50:8443",
            "HTTPS://pikvm" to "https://pikvm"
        )
        for ((typed, address) in forms) assertEquals(typed, address, AppConfig.normalizeBaseUrl(typed))
    }

    @Test
    fun anAddressWithoutTlsOrWithALoginIsRefused() {
        for (typed in listOf("", "  ", "http://192.168.1.50", "ftp://192.168.1.50", "https://", "https://admin:admin@192.168.1.50",
            "https:/192.168.1.50", "https:192.168.1.50", "https://192.168.1.50:0", "https://192.168.1.50:70000")) {
            assertNull(typed, AppConfig.normalizeBaseUrl(typed))
            assertTrue(typed, complete.copy(baseUrl = typed).validate().orEmpty().startsWith("PiKVM address:"))
        }
    }

    @Test
    fun aFingerprintMayBeTypedInOtherForms() {
        val capitals = pin.uppercase()
        val forms = listOf(
            pin,
            capitals.chunked(2).joinToString(":"),
            " " + capitals.chunked(4).joinToString(" ") + "\n",
            pin.replace('0', 'O')
        )
        for (typed in forms) {
            assertEquals(typed, pin, complete.copy(certificateSha256 = typed).normalizedPin())
            assertNull(typed, complete.copy(certificateSha256 = typed).validate())
        }
    }

    @Test
    fun aFingerprintOfAnotherLengthIsRefused() {
        val message = complete.copy(certificateSha256 = pin.dropLast(1)).validate().orEmpty()
        assertTrue(message, message.startsWith("Certificate fingerprint: found 63 of the 64"))
        assertTrue(complete.copy(certificateSha256 = pin + "0").validate().orEmpty().contains("found 65"))
        assertTrue(complete.copy(certificateSha256 = "").validate().orEmpty().contains("found 0"))
    }

    @Test
    fun theSettingsForStopNasAreAllThereOrAllEmpty() {
        assertNull(complete.validate())
        assertTrue(complete.shutdownConfigured)
        val none = AppConfig("https://192.168.1.50", pin, "")
        assertNull(none.validate())
        assertFalse(none.shutdownConfigured)

        val mistakes = mapOf(
            complete.copy(nasSshTarget = "") to "NAS address for shutdown:",
            complete.copy(nasSshTarget = "192.168.1.20:99999") to "NAS address for shutdown:",
            complete.copy(nasSshTarget = "me:secret@192.168.1.20") to "NAS address for shutdown: leave the password out of it.",
            complete.copy(nasSshUser = "") to "NAS username for shutdown:",
            complete.copy(nasSshUser = "two words") to "NAS username for shutdown:",
            complete.copy(nasSshHostKey = "") to "NAS SSH host key:",
            complete.copy(nasSshHostKey = hostKey.dropLast(1)) to "NAS SSH host key:"
        )
        for ((settings, message) in mistakes) {
            assertTrue("$settings: ${settings.validate()}", settings.validate().orEmpty().startsWith(message))
        }
        for (address in listOf("ssh://me@192.168.1.20", "me@192.168.1.20:2222")) assertNull(address, complete.copy(nasSshTarget = address).validate())
    }

    @Test
    fun thePackedSecretsKeepEveryCharacter() {
        val secrets = PiKvmSecrets("quote \" backslash \\ slash / ü € \uD83D\uDD11 ", " other\tone", "third & last")
        assertEquals(secrets, PiKvmSecrets.decode(secrets.encode()))
    }

    /** Up to 2026-12_01 the app saved a line break that was pasted along. */
    @Test
    fun aLineBreakAtTheEndOfASavedPasswordIsCutOff() {
        val saved = """{"luksPassphrase":"one ${'$'}\n","nasPassword":"two\r\n"}"""
        assertEquals(PiKvmSecrets("one ${'$'}", "two"), PiKvmSecrets.decode(saved.toByteArray()))
    }

    @Test
    fun whatPiKvmCannotTypeIsNotSaved() {
        assertNull(PiKvmSecrets("every sign: !\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~", "grün", "").validate(""))
        assertNull(PiKvmSecrets("one", "", "two").validate("admin"))
        val mistakes = listOf(
            Triple(PiKvmSecrets(""), "", "Enter the LUKS passphrase."),
            Triple(PiKvmSecrets("grün"), "", "LUKS passphrase: it has a character that PiKVM cannot type"),
            Triple(PiKvmSecrets("one\ntwo"), "", "LUKS passphrase: it has a character that PiKVM cannot type"),
            Triple(PiKvmSecrets("x".repeat(1025)), "", "LUKS passphrase: PiKVM types 1024 characters at most."),
            Triple(PiKvmSecrets("one", "two\nthree"), "", "NAS login password:"),
            Triple(PiKvmSecrets("one", "", "two"), "", "PiKVM user name:"),
            Triple(PiKvmSecrets("one"), "admin", "PiKVM password: enter the password"),
            Triple(PiKvmSecrets("one", "", " two"), "admin", "PiKVM password: PiKVM takes only"),
            Triple(PiKvmSecrets("one", "", "grün"), "admin", "PiKVM password: PiKVM takes only")
        )
        for ((secrets, user, message) in mistakes) {
            val answer = secrets.validate(user).orEmpty()
            assertTrue(answer, answer.startsWith(message))
            assertFalse("no part of a secret", answer.contains("grün"))
        }
    }

    /** A passphrase that has worked until now goes on working, although it could not be saved any more. */
    @Test
    fun aSavedPassphraseIsRefusedOnlyIfPiKvmTypesAnotherOne() {
        for (works in listOf("one", "it\u2019s \u201cfine\u201d", "a\tb")) assertTrue(works, PiKvmSecrets.canBeTyped(works))
        for (fails in listOf("", "grün", "one\ntwo", "x".repeat(1025))) assertFalse(fails, PiKvmSecrets.canBeTyped(fails))
    }

    @Test
    fun theUserNameOfPiKvmIsOneThatPiKvmKnows() {
        for (name in listOf("", "admin", "a", "nas-start", "_me", "me@home.example")) assertNull(name, complete.copy(pikvmUser = name).validate())
        for (name in listOf("Admin", "two words", "1st", "end.", "jürg", "a".repeat(129))) {
            assertTrue(name, complete.copy(pikvmUser = name).validate().orEmpty().startsWith("PiKVM user name:"))
        }
    }

    /** After an update the app must read what an older version has saved. */
    @Test
    fun theNamesInThePackedSecretsAreFixed() {
        val packed = JSONObject(String(PiKvmSecrets("one", "two").encode(), Charsets.UTF_8))
        assertEquals("one", packed.getString("luksPassphrase"))
        assertEquals("two", packed.getString("nasPassword"))

        // As Android writes them ("/" as "\/"), and without the password for Stop NAS.
        assertEquals(PiKvmSecrets("a/b", "c"), PiKvmSecrets.decode("""{"luksPassphrase":"a\/b","nasPassword":"c"}""".toByteArray()))
        assertEquals(PiKvmSecrets("a/b", ""), PiKvmSecrets.decode("""{"luksPassphrase":"a\/b"}""".toByteArray()))
    }

    @Test
    fun withoutAPasswordOfItsOwnStopNasTakesThePassphrase() {
        assertEquals("one", PiKvmSecrets("one").effectiveNasPassword)
        assertEquals("two", PiKvmSecrets("one", "two").effectiveNasPassword)
    }
}
