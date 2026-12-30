/*
 * ShutdownRunner.kt: what switches the NAS off: "Stop NAS" (the command over
 * SSH, then a look at the power light until it is off) and "Press power button
 * (short)". The page asks the user before either of them begins.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One run of "Stop NAS". Its progress goes to [status]; [ask] puts a question to the user and waits for the answer.
 * [cancelled] becomes true when the user taps Cancel: until the command is on its way that stops the shutdown, and from
 * then on, when [onCommand] was called, only the watching.
 */
class ShutdownRunner(
    private val client: PiKvmClient,
    private val ssh: NasSsh,
    private val password: String,
    private val cancelled: AtomicBoolean,
    private val ask: (Question) -> Boolean,
    private val onCommand: () -> Unit,
    private val clock: RunClock = RunClock(),
    private val status: (String) -> Unit
) {
    /** What PiKVM says about the NAS's power light. If it did not answer, [problem] is the reason. */
    private class Light(val on: Boolean?, val problem: String?)

    /**
     * Returns the last message of a shutdown that went on as far as the app can see. An [InterruptedException] is one that
     * the user cancelled before the command was sent, any other exception says why it failed.
     */
    fun shutDown(): String {
        status("Checking whether the NAS is on…")
        val before = light()
        checkCancelled()
        if (before.on == false) {
            val send = ask(Question(
                "The NAS is off already",
                "PiKVM sees the NAS's power light off. If the NAS is on and only its light is not connected to PiKVM, the app can send the shutdown command all the same.",
                "Send the command"
            ))
            checkCancelled()
            if (!send) return "Nothing was sent: PiKVM sees the NAS's power light off. Either the NAS is off, or its light is not connected to PiKVM."
        }

        status("Logging in to the NAS over SSH…")
        val sent = when (ssh.shutdown(password, onCommand)) {
            NasSsh.ShutdownResult.Accepted -> "The NAS accepted the shutdown command."
            NasSsh.ShutdownResult.ConnectionDropped -> "The shutdown command was sent, and the NAS closed the connection, as it does when it shuts down."
            NasSsh.ShutdownResult.NoAnswer -> "The shutdown command was sent, but the NAS has not answered it."
        }
        if (before.on == false) return "$sent PiKVM saw the power light off before, so the app cannot see when the NAS is off. Check it yourself in a minute."
        if (before.on == null && before.problem == null) return "$sent PiKVM's power control (ATX) is switched off, so the app cannot see when the NAS is off. Check it yourself in a minute."
        return watchLight(sent)
    }

    /** Watches the power light until it is off, for up to 3 minutes. [sent] says how the command went. */
    private fun watchLight(sent: String): String {
        status("$sent Waiting for the NAS to power off…")
        val startedAt = clock.now()
        var answered = startedAt
        var light: Light
        var off = 0
        var offAfter = 0L
        do {
            if (cancelled.get()) return "Stopped watching. $sent The NAS is probably still shutting down."
            clock.pause(3_000L)
            light = light()
            val elapsed = (clock.now() - startedAt) / 1000
            if (light.on != null) answered = clock.now()
            if (light.on != false) off = 0 else if (off++ == 0) offAfter = elapsed
            // One look is not enough: some lights blink, and PiKVM also says "off" while it starts itself.
            if (off >= 3) return "The NAS is off. Shutdown took about ${offAfter}s."
            status("$sent Shutting down… (%d:%02d)".format(elapsed / 60, elapsed % 60))
        } while ((clock.now() - startedAt < WATCH_MS || off > 0) && clock.now() - answered < PATIENCE_MS)
        if (light.on == null) {
            val reason = light.problem ?: "its power control is switched off"
            return "$sent The app cannot see whether the NAS is off, because PiKVM does not say it any more (${reason.trimEnd('.')}). Check it yourself."
        }
        return "$sent It is still powered after 3 minutes. Check the PiKVM screen, or use \"Press power button (short)\"."
    }

    /** Asks PiKVM for the power light. No answer is no reason to stop. */
    private fun light(): Light = try {
        Light(client.powerLedOn(), null)
    } catch (e: IOException) {
        Light(null, textOf(e))
    }

    /** Ends the run if the user has tapped Cancel. Only before the command is sent. */
    private fun checkCancelled() {
        if (cancelled.get()) throw InterruptedException(NasSsh.CANCELLED)
    }

    companion object {
        /** How long the app watches the power light. */
        private const val WATCH_MS = 3 * 60_000L

        /** How long PiKVM may give no answer while the app watches. */
        private const val PATIENCE_MS = 60_000L

        /** "Press power button (short)": returns what PiKVM was asked to do. PiKVM presses only if it sees the light on. */
        fun pressPowerButton(client: PiKvmClient, cancelled: AtomicBoolean): String {
            val on = client.powerLedOn()
                ?: throw IOException("PiKVM's power control (ATX) is switched off in its configuration.")
            if (!on) return "Nothing was pressed: PiKVM sees the NAS's power light off. Either the NAS is off, or its light is not connected to PiKVM."
            if (cancelled.get()) throw InterruptedException("Cancelled. Nothing was pressed.")
            try {
                client.pressPowerShort()
            } catch (e: IOException) {
                if (e is HttpStatusException || e is NotSentException) throw e
                return "PiKVM was asked to press the power button, but its answer got lost (${textOf(e)}). Look at the NAS before you press again."
            }
            return "PiKVM was asked to press the power button. A NAS that listens to it shuts down within a minute or two. OpenMediaVault ignores it unless you have changed that; the manual says how."
        }
    }
}
