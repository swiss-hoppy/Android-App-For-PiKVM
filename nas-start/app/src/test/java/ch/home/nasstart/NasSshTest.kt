/*
 * NasSshTest.kt: "Stop NAS" against a stand-in NAS (FakeNas): the password goes
 * only to the NAS with the saved host key, and to sudo on its standard input.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread

class NasSshTest {
    @get:Rule
    val limit: Timeout = Timeout.seconds(60)

    private val shutdownCommand = "sudo -S -p '' systemctl poweroff"

    /** The message that [action] ends with. */
    private fun messageOf(action: () -> Unit): String = assertThrows(IOException::class.java) { action() }.message.orEmpty()

    @Test
    fun theAddressOfTheNasMayHaveAPort() {
        val forms = mapOf(
            "192.168.1.20" to ("192.168.1.20" to 22),
            " 192.168.1.20:2222 " to ("192.168.1.20" to 2222),
            "ssh://somebody@nas.example:2222/" to ("nas.example" to 2222),
            "somebody@nas" to ("nas" to 22),
            "fd00::20" to ("fd00::20" to 22),
            "[fd00::20]:2222" to ("fd00::20" to 2222)
        )
        for ((typed, target) in forms) assertEquals(typed, target, NasSsh.parseTarget(typed))
        for (typed in listOf("", "  ", "nas:", "nas:ssh", "nas:0", "nas:65536", "two words", "nas/share", "me:secret@nas", "[fd00::20")) {
            assertNull(typed, NasSsh.parseTarget(typed))
        }
    }

    @Test
    fun thePortHasAFieldOfItsOwn() {
        val saved = mapOf(
            "" to ("" to ""),
            "192.168.1.20" to ("192.168.1.20" to ""),
            "192.168.1.20:2222" to ("192.168.1.20" to "2222"),
            "fd00::20" to ("fd00::20" to ""),
            "[fd00::20]:2222" to ("fd00::20" to "2222")
        )
        for ((target, fields) in saved) {
            assertEquals(target, fields, NasSsh.splitTarget(target))
            assertEquals(target, NasSsh.joinTarget(fields.first, fields.second))
        }
        assertEquals("a port in the address alone counts", "nas:2222", NasSsh.joinTarget(" nas:2222 ", " "))
        assertEquals("the field counts more", "nas:2211", NasSsh.joinTarget("nas:2222", "2211"))
        for (port in listOf("0", "65536", "ssh")) assertNull(port, NasSsh.parseTarget(NasSsh.joinTarget("nas", port)))
        assertEquals("the page still finds the password", "me:secret@nas", NasSsh.joinTarget("me:secret@nas", "2222"))
    }

    @Test
    fun aPasswordInTheAddressIsCutOut() {
        assertEquals("me@192.168.1.20", NasSsh.withoutPassword("me:secret@192.168.1.20"))
        assertEquals("ssh://me@nas:2222", NasSsh.withoutPassword("ssh://me:a:b@c@nas:2222"))
        assertEquals("ssh://me@home@nas", NasSsh.withoutPassword("ssh://me@home:secret@nas"))
        assertEquals("ssh://HOME/me@nas", NasSsh.withoutPassword("ssh://HOME/me:secret@nas"))
        assertEquals("a password can begin with //", "me@nas", NasSsh.withoutPassword("me://secret@nas"))
        for (typed in listOf("", "nas:2222", "me@nas:2222", "ssh://me@nas:2222", "ssh://nas:2222", "[fd00::20]:2222")) {
            assertEquals(typed, NasSsh.withoutPassword(typed))
        }
    }

    @Test
    fun aFingerprintMayBeTypedInOtherForms() {
        val plain = "Ab+/".repeat(10) + "xyz"
        for (typed in listOf(plain, "SHA256:$plain", "sha256:$plain", " SHA256:$plain= ", "SHA256:Ab+/ ${plain.drop(4)}")) {
            assertEquals(typed, plain, NasSsh.normalizeFingerprint(typed))
        }
    }

    /** That no login begins at all follows from StrictHostKeyChecking in NasSsh.readHostKey. */
    @Test
    fun theHostKeyIsReadWithoutAPassword() {
        FakeNas().use { nas ->
            val key = NasSsh(nas.address, "", "").readHostKey()
            assertEquals(NasSsh.HostKeyInfo("ecdsa-sha2-nistp256", nas.fingerprint), key)
            assertEquals(emptyList<String>(), nas.passwords)
        }
    }

    @Test
    fun theNasShutsDownWithThePasswordOnStandardInput() {
        FakeNas().use { nas ->
            val result = NasSsh(nas.address, nas.user, nas.fingerprint).shutdown(nas.password)
            assertEquals(NasSsh.ShutdownResult.Accepted, result)
            assertEquals(listOf(shutdownCommand), nas.commands)
            assertEquals(listOf(nas.password + "\n"), nas.inputs)
            assertEquals(listOf(nas.password), nas.passwords)
        }
    }

    @Test
    fun aNasWithAnotherHostKeyGetsNoPassword() {
        FakeNas().use { nas ->
            val message = messageOf { NasSsh(nas.address, nas.user, "SHA256:" + "A".repeat(43)).shutdown(nas.password) }
            assertTrue(message, message.startsWith("The NAS SSH host key does not match the saved fingerprint. Nothing was sent."))
            assertEquals(emptyList<String>(), nas.passwords)
            assertEquals(emptyList<String>(), nas.commands)
        }
    }

    @Test
    fun aWrongPasswordIsTriedOnce() {
        FakeNas().use { nas ->
            val message = messageOf { NasSsh(nas.address, nas.user, nas.fingerprint).shutdown("a wrong one") }
            assertEquals("The NAS rejected the username or password for SSH login.", message)
            assertEquals(listOf("a wrong one"), nas.passwords)
            assertEquals(emptyList<String>(), nas.commands)
        }
    }

    @Test
    fun aNasThatAsksForThePasswordGetsItOnce() {
        FakeNas(question = "Password: ").use { nas ->
            assertEquals(NasSsh.ShutdownResult.Accepted, NasSsh(nas.address, nas.user, nas.fingerprint).shutdown(nas.password))
            assertEquals(listOf(nas.password), nas.passwords)
        }
        FakeNas(question = "Password: ").use { nas ->
            val message = messageOf { NasSsh(nas.address, nas.user, nas.fingerprint).shutdown("a wrong one") }
            assertEquals("The NAS rejected the username or password for SSH login.", message)
            assertEquals(listOf("a wrong one"), nas.passwords)
        }
    }

    @Test
    fun aQuestionForSomethingElseGetsNoAnswer() {
        FakeNas(question = "Verification code: ").use { nas ->
            val message = messageOf { NasSsh(nas.address, nas.user, nas.fingerprint).shutdown(nas.password) }
            assertTrue(message, message.startsWith("The NAS asks \"Verification code:\" at the SSH login"))
            assertEquals(emptyList<String>(), nas.passwords)
            assertEquals(emptyList<String>(), nas.commands)
        }
    }

    @Test
    fun aNasThatTakesOnlyKeysSaysSo() {
        FakeNas(onlyKeys = true).use { nas ->
            val message = messageOf { NasSsh(nas.address, nas.user, nas.fingerprint).shutdown(nas.password) }
            assertTrue(message, message.startsWith("The NAS accepts no password for the SSH login, only: publickey."))
        }
    }

    @Test
    fun aNasThatHangsUpHasNotRefusedThePassword() {
        FakeNas(hangsUpAt = "password").use { nas ->
            val message = messageOf { NasSsh(nas.address, nas.user, nas.fingerprint).shutdown(nas.password) }
            assertTrue(message, message.startsWith("The NAS gave no answer to the password:"))
            assertEquals(emptyList<String>(), nas.commands)
        }
    }

    @Test
    fun aNasThatHangsUpAfterTheCommandIsShuttingDown() {
        FakeNas(hangsUpAt = "command").use { nas ->
            val result = NasSsh(nas.address, nas.user, nas.fingerprint).shutdown(nas.password)
            assertEquals(NasSsh.ShutdownResult.ConnectionDropped, result)
            assertEquals(listOf(shutdownCommand), nas.commands)
        }
    }

    /** JSch's own time limit counts anew for each line that a server sends before its greeting. */
    @Test
    fun aServerThatNeverGreetsIsNotWaitedForWithoutAnEnd() {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    val out = server.accept().getOutputStream()
                    while (true) {
                        out.write("still busy\r\n".toByteArray())
                        Thread.sleep(50)
                    }
                }
            }
            val message = messageOf { NasSsh("127.0.0.1:${server.localPort}", "somebody", "", limitMs = 1_000L).readHostKey() }
            assertTrue(message, message.startsWith("The NAS did not finish the SSH login within 1 seconds."))
        }
    }

    @Test
    fun cancelEndsALoginThatHangs() {
        ServerSocket(0).use { silent ->
            val ssh = NasSsh("127.0.0.1:${silent.localPort}", "somebody", "SHA256:" + "A".repeat(43))
            thread {
                Thread.sleep(500)
                ssh.breakOff()
            }
            val error = assertThrows(InterruptedException::class.java) { ssh.shutdown("secret") }
            assertEquals(NasSsh.CANCELLED, error.message)
        }
    }

    /** The first two answers are sudo's own words (sudo 1.9.16p2, plugins/sudoers/logging.c), the third is bash's. */
    @Test
    fun whenSudoRefusesTheMessageSaysWhy() {
        val answers = listOf(
            Triple(1, "sudo: 1 incorrect password attempt\n", "sudo on the NAS rejected the password. The NAS was not shut down."),
            Triple(1, "tester is not in the sudoers file.\n", "This NAS user is not allowed to use sudo. The NAS was not shut down."),
            Triple(127, "bash: line 1: sudo: command not found\n", "The shutdown command failed (exit 127). bash: line 1: sudo: command not found")
        )
        for ((exitCode, answer, message) in answers) {
            FakeNas(exitCode, answer).use { nas ->
                assertEquals(message, messageOf { NasSsh(nas.address, nas.user, nas.fingerprint).shutdown(nas.password) })
            }
        }
    }
}
