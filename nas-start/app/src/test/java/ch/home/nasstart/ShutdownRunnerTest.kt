/*
 * ShutdownRunnerTest.kt: "Stop NAS" from the first look at the power light to the
 * last one, and "Press power button (short)", against stand-ins for PiKVM and
 * for the NAS.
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class ShutdownRunnerTest {
    @get:Rule
    val limit: Timeout = Timeout.seconds(60)

    private val kvm = FakePiKvm().apply { powerLight = true }
    private val nas = FakeNas()
    private val ssh = NasSsh(nas.address, nas.user, nas.fingerprint)
    private val cancelled = AtomicBoolean(false)
    private val questions = CopyOnWriteArrayList<String>()

    /** What happens while the user looks at a question. */
    private var whileAsked: () -> Unit = {}

    @After
    fun stop() {
        kvm.close()
        nas.close()
    }

    /** One "Stop NAS"; [answer] is the user's one to a question. Returns the last message. */
    private fun shutDown(answer: Boolean = true, onStatus: (String) -> Unit = {}): String {
        val ask = { question: Question ->
            questions += question.title
            whileAsked()
            answer
        }
        return ShutdownRunner(PiKvmClient(kvm.config()), ssh, nas.password, cancelled, ask, onCommand = {}, TestClock(), onStatus).shutDown()
    }

    /** What the power light does after the command, look by look; after that it stays as it is. */
    private fun lightAfterTheCommand(vararg looks: Boolean) {
        val next = looks.toMutableList()
        kvm.onRequest = { if (it.path == "/api/atx" && nas.commands.isNotEmpty() && next.isNotEmpty()) kvm.powerLight = next.removeAt(0) }
    }

    @Test
    fun theNasIsOffWhenItsLightStaysOff() {
        lightAfterTheCommand(true, false, true, false)
        assertEquals("The NAS is off. Shutdown took about 12s.", shutDown())
        assertEquals(1, nas.commands.size)
        assertEquals(emptyList<String>(), questions)
    }

    @Test
    fun aNasThatStaysOnIsNamed() {
        val message = shutDown()
        assertTrue(message, message.startsWith("The NAS accepted the shutdown command. It is still powered after 3 minutes."))
    }

    @Test
    fun aNasWithItsLightOffGetsTheCommandOnlyIfTheUserSaysSo() {
        kvm.powerLight = false
        val nothing = "Nothing was sent: PiKVM sees the NAS's power light off. Either the NAS is off, or its light is not connected to PiKVM."
        assertEquals("a no is no proof that the NAS is off", nothing, shutDown(answer = false))
        assertEquals(emptyList<String>(), nas.commands)
        val message = shutDown(answer = true)
        assertTrue(message, message.contains("the app cannot see when the NAS is off"))
        assertEquals(1, nas.commands.size)
        assertEquals(listOf("The NAS is off already", "The NAS is off already"), questions)
    }

    @Test
    fun aPiKvmThatDoesNotAnswerIsNoReasonToStop() {
        val message = shutDown { if (it.startsWith("Logging in")) kvm.close() }
        assertEquals(1, nas.commands.size)
        assertTrue(message, message.contains("The app cannot see whether the NAS is off, because PiKVM does not say it any more"))
    }

    @Test
    fun aPiKvmThatIsSilentFromTheStartOrHasNoPowerControlIsNoReasonToStopEither() {
        kvm.powerLight = null
        val noControl = shutDown()
        assertTrue(noControl, noControl.contains("PiKVM's power control (ATX) is switched off, so the app cannot see when the NAS is off."))
        kvm.close()
        val silent = shutDown()
        assertTrue(silent, silent.contains("The app cannot see whether the NAS is off, because PiKVM does not say it any more"))
        assertEquals(2, nas.commands.size)
        assertEquals(emptyList<String>(), questions)
    }

    /** While PiKVM is asked for the light, and while the question is open. */
    @Test
    fun cancelBeforeTheLoginSendsNoCommand() {
        kvm.onRequest = { cancelled.set(true) }
        assertThrows(InterruptedException::class.java) { shutDown() }
        kvm.powerLight = false
        kvm.onRequest = {}
        cancelled.set(false)
        whileAsked = { cancelled.set(true) }
        val error = assertThrows(InterruptedException::class.java) { shutDown(answer = true) }
        assertEquals("Cancelled. The shutdown command was not sent.", error.message)
        assertEquals(listOf("The NAS is off already"), questions)
        assertEquals(emptyList<String>(), nas.commands)
    }

    @Test
    fun cancelDuringTheLoginSendsNoCommand() {
        val error = assertThrows(InterruptedException::class.java) { shutDown { if (it.startsWith("Logging in")) ssh.breakOff() } }
        assertEquals("Cancelled. The shutdown command was not sent.", error.message)
        assertEquals(emptyList<String>(), nas.commands)
    }

    @Test
    fun cancelAfterTheCommandOnlyStopsTheWatching() {
        val message = shutDown { if (it.contains("Waiting for the NAS to power off")) cancelled.set(true) }
        assertTrue(message, message.startsWith("Stopped watching. The NAS accepted the shutdown command."))
        assertEquals(1, nas.commands.size)
    }

    @Test
    fun thePowerButtonIsPressedOnlyIfTheLightIsOn() {
        val client = PiKvmClient(kvm.config())
        assertTrue(ShutdownRunner.pressPowerButton(client, cancelled).startsWith("PiKVM was asked to press the power button. "))
        kvm.losesTheAnswerTo = { it.method == "POST" }
        assertTrue(ShutdownRunner.pressPowerButton(client, cancelled).contains("but its answer got lost"))
        cancelled.set(true)
        assertThrows(InterruptedException::class.java) { ShutdownRunner.pressPowerButton(client, cancelled) }
        kvm.powerLight = false
        assertTrue(ShutdownRunner.pressPowerButton(client, cancelled).startsWith("Nothing was pressed:"))
        assertEquals(List(2) { "/api/atx/power?action=off" }, kvm.actions.map { it.path })
    }
}
