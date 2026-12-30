/*
 * StartupRunnerTest.kt: "Start NAS" against a stand-in PiKVM (FakePiKvm): the
 * passphrase is typed once, only after the prompt was recognised, and never again.
 *
 * TestClock advances the waits without making the tests sleep.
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class StartupRunnerTest {
    @get:Rule
    val limit: Timeout = Timeout.seconds(120)

    private val kvm = FakePiKvm()
    private val clock = TestClock()
    private val lastEnter = LastEnter()
    private val passphrase = "correct horse & battery+staple"
    private val prompt = "Please unlock disk dm_crypt-1: "
    private val unlocked = "$prompt\ncryptsetup: dm_crypt-1: set up successfully"
    private val powerOn = "/api/atx/power?action=on"
    private val emptyLine = "/api/hid/events/send_shortcut?keys=ControlLeft,KeyU"
    private val print = "/api/hid/print?keymap=en-us&slow=true&delay=0.02"
    private val enter = "/api/hid/events/send_key?key=Enter"
    private val waiting = "Waiting for the LUKS unlock prompt"
    private val success = "The disk is unlocked. The NAS is continuing its boot process."

    private val cancelled = AtomicBoolean(false)
    private val messages = CopyOnWriteArrayList<String>()
    private val questions = CopyOnWriteArrayList<String>()
    private val actions: List<String> get() = kvm.actions.map { it.path }

    @After
    fun stop() {
        kvm.close()
        assertTrue("the passphrase is in no message", messages.none { passphrase in it })
    }

    /** A NAS that is off. The power button brings it to the screen [first], and Enter to the screen [after]. [also] gets each request. */
    private fun nas(first: String? = prompt, after: String? = unlocked, also: (String) -> Unit = {}) {
        kvm.powerLight = false
        kvm.screen = null
        kvm.onRequest = { request ->
            if (request.path == powerOn) {
                kvm.powerLight = true
                kvm.screen = first
            }
            if (request.path == enter) kvm.screen = after
            also(request.path)
        }
    }

    /** One "Start NAS"; [onStatus] gets each message of the status line. Returns the last message. */
    private fun start(
        config: AppConfig = kvm.config(), passphrase: String = this.passphrase,
        answer: (Question) -> Boolean = { true }, onStatus: (String) -> Unit = {}
    ): String {
        val ask = { question: Question ->
            questions += question.title
            answer(question)
        }
        val runner = StartupRunner(PiKvmClient(config), config, passphrase, cancelled, ask, lastEnter, clock) { message ->
            messages += message
            onStatus(message)
        }
        try {
            return runner.run().also { messages += it }
        } catch (e: Exception) {
            messages += e.message.orEmpty()
            throw e
        }
    }

    /** The message of a start that fails. */
    private fun failure(config: AppConfig = kvm.config(), onStatus: (String) -> Unit = {}): String =
        assertThrows(IOException::class.java) { start(config, onStatus = onStatus) }.message.orEmpty()

    /** The message of a start that is cancelled. */
    private fun cancellation(config: AppConfig = kvm.config(), onStatus: (String) -> Unit = {}): String =
        assertThrows(InterruptedException::class.java) { start(config, onStatus = onStatus) }.message.orEmpty()

    /** Cancels the run after the app has looked at the screen [looks] times without finding the prompt. */
    private fun cancelAfter(looks: Int): (String) -> Unit = { message ->
        if (message.startsWith(waiting) && messages.count { it.startsWith(waiting) } == looks) cancelled.set(true)
    }

    private fun assertBegins(begin: String, text: String) = assertTrue(text, text.startsWith(begin))

    @Test
    fun thePassphraseIsTypedOnceAfterThePrompt() {
        var atPrompt = false
        nas(first = "GRUB loading") { if (it == print) atPrompt = kvm.screen == prompt }
        assertEquals(success, start { message -> if (message.startsWith(waiting)) kvm.screen = prompt })
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
        assertEquals(listOf("", "", passphrase, ""), kvm.actions.map { it.body })
        assertTrue("the prompt was on the screen when the passphrase came", atPrompt)
        assertEquals(1, kvm.sent.count { it.path == "/api/ws?stream=1" })
        assertEquals("a NAS that is off needs no question", emptyList<String>(), questions)
    }

    @Test
    fun withoutThePromptNothingIsTyped() {
        nas(first = "nas login: somebody\nPassword: ")
        assertBegins("No unlock prompt recognised within 5 minutes, so no passphrase was sent.\n\nScreen 1024x768.", failure())
        assertEquals(listOf(powerOn), actions)
    }

    @Test
    fun withoutThePowerLightTheMessageSaysWhatThatMeans() {
        kvm.screen = null
        assertBegins("No unlock prompt recognised within 5 minutes, so no passphrase was sent. PiKVM has not seen the power light on:", failure())
        assertEquals(listOf(powerOn), actions)
    }

    @Test
    fun anotherDisksPromptIsNotAnswered() {
        nas()
        cancellation(kvm.config(extraText = "cryptroot"), cancelAfter(looks = 3))
        assertEquals(listOf(powerOn), actions)
    }

    /** GRUB asks for the passphrase of an encrypted /boot. After a wrong one it shows a shell, which shows in clear what is typed. */
    @Test
    fun grubsRescueShellGetsNoPassphrase() {
        kvm.powerLight = true
        kvm.screen = "Enter passphrase for hd0,gpt2 (0123456789abcdef): \nerror: access denied.\nerror: no such cryptodisk found.\ngrub rescue> "
        cancellation(onStatus = cancelAfter(looks = 3))
        assertEquals(emptyList<String>(), actions)
    }

    @Test
    fun aPromptThatCanOnlyBeReadInTheMiddleIsAnsweredToo() {
        nas(first = "GRUB loading") { kvm.middle = if (it == enter) null else prompt }
        assertEquals(success, start(kvm.config(extraText = "dm_crypt-1")))
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun aPromptThatIsGoneAtTheSecondLookIsNotAnswered() {
        var looks = 0
        nas { if ("ocr=true" in it && ++looks == 2) kvm.screen = "$prompt\nNo key available with this passphrase." }
        cancellation(onStatus = cancelAfter(looks = 2))
        assertEquals(listOf(powerOn), actions)
    }

    @Test
    fun aNasThatIsOnIsUnlockedOnlyIfTheUserSaysSo() {
        kvm.powerLight = true
        kvm.screen = prompt
        kvm.onRequest = { if (it.path == enter) kvm.screen = unlocked }
        assertBegins("Nothing was pressed or typed:", start(answer = { false }))
        assertEquals(emptyList<String>(), actions)
        assertEquals(success, start())
        assertEquals(listOf(emptyLine, print, enter), actions)
        assertEquals(listOf("The NAS is on already", "The NAS is on already"), questions)
    }

    /** If the power light is not connected to PiKVM, a press of the button would shut down a NAS that runs. */
    @Test
    fun aNasThatShowsAPictureIsSwitchedOnOnlyIfTheUserSaysSo() {
        kvm.screen = "a screen with some text"
        assertBegins("Nothing was pressed or typed:", start(answer = { false }))
        assertEquals(listOf("Is the NAS really off?"), questions)
        assertEquals(emptyList<String>(), actions)
        cancellation(onStatus = cancelAfter(looks = 1))
        assertEquals(listOf(powerOn), actions)
    }

    @Test
    fun aNasThatRunsIsLeftAlone() {
        kvm.screen = "Debian GNU/Linux 13 nas tty1\n\nnas login: "
        assertBegins("The NAS is running already:", start())
        assertEquals(emptyList<String>(), actions)
        assertEquals(emptyList<String>(), questions)
    }

    @Test
    fun aNasThatSwitchesOffIsNotSwitchedOnAgain() {
        nas(first = "GRUB loading")
        val message = failure {
            if (it.startsWith(waiting)) {
                kvm.powerLight = false
                kvm.screen = null
            }
        }
        assertBegins("The NAS has switched off while the app was waiting", message)
        assertEquals(listOf(powerOn), actions)
    }

    @Test
    fun aWrongPassphraseIsNotTypedAgain() {
        nas(after = "${prompt}\ncryptsetup: ERROR: dm_crypt-1: cryptsetup failed, bad password or options?\n$prompt")
        assertEquals("The screen appears to report an incorrect passphrase. The app did not retry it.", failure())
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
        assertNull("the NAS has checked it: the next start need not wait", lastEnter.secondsSince(clock.now(), PromptDetector.traces(prompt)))
    }

    /** A boot screen takes the prompt away at Enter. After a wrong passphrase it shows the same one again, without an error. */
    @Test
    fun aBootScreenThatAsksAgainGetsNothingMore() {
        var looks = 0
        nas(after = "") { if ("ocr=true" in it && enter in actions && ++looks == 4) kvm.screen = prompt }
        assertBegins("The NAS asks for a passphrase again:", failure())
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun withoutAPictureNoSuccessIsReported() {
        nas(after = null)
        assertBegins("Passphrase submitted. PiKVM has no video", failure())
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun aNasThatBootsWithoutSayingThatTheDiskIsUnlockedGoesOn() {
        nas(after = "Loading the services of this machine, please wait")
        assertEquals("LUKS prompt cleared.", start())
    }

    @Test
    fun aJobThatRunsAfterTheUnlockingIsNotTheCheckOfThePassphrase() {
        nas(after = "[  OK  ] Started zed.\n[ *** ] A start job is running for Import ZFS pools by cache file (12s / no limit)")
        assertEquals("LUKS prompt cleared.", start())
    }

    /** Debian lets the kernel write again after Enter. A wrong passphrase that takes long to check looks the same until then. */
    @Test
    fun aMessageOfTheKernelBehindTheQuestionIsNoSuccess() {
        nas(after = "$prompt\n[   31.123456] usb 1-4: device descriptor read/64, error -110")
        assertBegins("Passphrase submitted. The NAS is still checking the passphrase.", failure())
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun theMessageAboutAnotherDiskIsNoProofThatThisOneIsUnlocked() {
        val other = "cryptsetup: sda3_crypt: set up successfully"
        nas(first = "$other\n$prompt", after = other)
        assertEquals("LUKS prompt cleared.", start())
    }

    @Test
    fun aQuietConsoleFinishesAfterThreePicturesWithoutClaimingThatTheDiskIsUnlocked() {
        var submitted = 0L
        nas(after = "") { if (it == enter) submitted = clock.now() }
        assertEquals("Passphrase submitted. PiKVM no longer shows the LUKS prompt.", start())
        assertEquals(7_500L, clock.now() - submitted)
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
        assertTrue(lastEnter.secondsSince(clock.now(), PromptDetector.traces(prompt)) != null)
    }

    @Test
    fun twoShortReadingsAreEnoughEvenWithTheOldQuestionInTheLog() {
        var submitted = 0L
        nas(after = "$prompt\n[ OK ] Mounted /") { if (it == enter) submitted = clock.now() }
        assertEquals("LUKS prompt cleared.", start())
        assertEquals(5_000L, clock.now() - submitted)
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun oneClearPictureThenNoVideoCannotConfirmAnything() {
        var frames = 0
        nas(after = "Starting services") {
            if (it == "/api/streamer/snapshot" && enter in actions && ++frames == 2) kvm.screen = null
        }
        assertBegins("Passphrase submitted. PiKVM has no video", failure())
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun aBlankPictureCannotHideARejectionAtTheNextLook() {
        var frames = 0
        nas(after = "") {
            if (it == "/api/streamer/snapshot" && enter in actions && ++frames == 3) {
                kvm.screen = "Wrong passphrase\n$prompt"
            }
        }
        assertBegins("The screen appears to report an incorrect passphrase", failure())
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun aLostAnswerAndBlankPicturesCannotConfirmEnter() {
        nas(after = "")
        kvm.losesTheAnswerTo = { it.path == enter }
        assertBegins("PiKVM did not confirm Enter.", failure())
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun anUnlockMessageFollowedByEmergencyModeIsNotSuccess() {
        nas(after = "$unlocked\nYou are in emergency mode.")
        assertBegins("The passphrase was submitted, but the NAS has stopped starting", failure())
    }

    @Test
    fun aConsoleLoginCanLoseItsColonInBothReadings() {
        nas(after = "nas login")
        assertEquals(success, start())
    }

    @Test
    fun aNasThatStopsInARescueShellDoesNotGoOn() {
        nas(after = "$prompt\ncryptsetup: ERROR: dm_crypt-1: maximum number of tries exceeded\nDropping to a shell.\n(initramfs) ")
        assertBegins("The passphrase was submitted, but the NAS has stopped starting", failure())
    }

    @Test
    fun anUnchangedPromptGetsNoMoreKeysAfterEnter() {
        var submitted = 0L
        nas(after = prompt) { if (it == enter) submitted = clock.now() }
        assertBegins("Passphrase submitted. The LUKS prompt is still visible.", failure())
        assertEquals(30_000L, clock.now() - submitted)
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    /** While Debian checks a passphrase, its screen looks as before, and would show in clear what is typed then. */
    @Test
    fun theNextStartWaitsWhileTheNasMayStillBeChecking() {
        val times = mutableListOf<Long>()
        nas(after = prompt) { if (it == enter) times += clock.now() }
        assertBegins("Stopped watching.", cancellation { if (it.startsWith("Passphrase submitted")) cancelled.set(true) })
        cancelled.set(false)
        kvm.onRequest = {
            if (it.path == print) times += clock.now()
            if (it.path == enter) kvm.screen = unlocked
        }
        assertEquals(success, start())
        assertTrue("typed after $times", times[1] - times[0] >= 3 * 60_000L)
    }

    /** If PiKVM's answer is lost, nobody knows whether the passphrase was typed (a second time makes it wrong). */
    @Test
    fun aLostAnswerIsNoReasonToTypeAgain() {
        nas()
        kvm.losesTheAnswerTo = { it.path == print }
        val message = failure()
        assertTrue(message, message.endsWith("No Enter was pressed, and PiKVM was asked to empty the line of the prompt again."))
        assertEquals(listOf(powerOn, emptyLine, print, emptyLine), actions)
    }

    @Test
    fun aLostAnswerToEnterIsNoReasonToPressItAgain() {
        nas()
        kvm.losesTheAnswerTo = { it.path == enter }
        assertEquals(success, start())
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun aLostAnswerToThePowerButtonIsNoReasonToPressItAgain() {
        nas()
        kvm.losesTheAnswerTo = { it.path == powerOn }
        assertEquals(success, start())
        assertEquals(listOf(powerOn, emptyLine, print, enter), actions)
    }

    @Test
    fun aRefusedPowerButtonEndsTheStart() {
        nas()
        kvm.refuses = { if (it.path == powerOn) 409 else null }
        assertBegins("PiKVM did not press the power button:", failure())
        assertEquals(listOf(powerOn), actions)
    }

    @Test
    fun cancelBeforeThePowerButtonStartsNothing() {
        nas { if (it.startsWith("/api/ws")) cancelled.set(true) }
        assertEquals("Startup automation cancelled. No passphrase was typed.", cancellation())
        assertEquals(emptyList<String>(), actions)
    }

    @Test
    fun cancelWhileThePromptIsReadTypesNothing() {
        nas { if ("ocr=true" in it) cancelled.set(true) }
        assertBegins("Startup automation cancelled. No passphrase was typed. PiKVM was asked to switch the NAS on already", cancellation())
        assertEquals(listOf(powerOn), actions)
    }

    @Test
    fun cancelAfterTheTypingTakesThePassphraseBack() {
        nas { if (it == print) cancelled.set(true) }
        assertEquals(
            "Startup automation cancelled. No Enter was pressed, and PiKVM was asked to empty the line of the prompt again.", cancellation()
        )
        assertEquals(listOf(powerOn, emptyLine, print, emptyLine), actions)
    }

    @Test
    fun anOldPiKvmThatCannotEmptyTheLineIsUsedAllTheSame() {
        nas()
        kvm.refuses = { if (it.path == emptyLine) 404 else null }
        assertEquals(success, start())
        nas { if (it == print) cancelled.set(true) }
        val message = cancellation()
        assertTrue(message, message.contains("the passphrase can still stand in the line of the prompt"))
    }

    /** PiKVM can drop keys until it has noticed the end of the lost session. */
    @Test
    fun afterALostVideoSessionTheAppWaitsBeforeItTypes() {
        val times = mutableListOf<Long>()
        nas(first = "GRUB loading") { if (it == print) times += clock.now() }
        assertEquals(success, start { message ->
            if (message.startsWith(waiting) && times.isEmpty()) {
                times += clock.now()
                kvm.endVideoSessions()
                kvm.screen = prompt
            }
        })
        assertTrue("typed after $times", times[1] - times[0] >= 30_000L)
        assertEquals(2, kvm.sent.count { it.path == "/api/ws?stream=1" })
    }

    @Test
    fun ifTheVideoSessionEndsAfterTheTypingNoEnterIsPressed() {
        nas { if (it == print) kvm.endVideoSessions() }
        assertEquals(
            "PiKVM's video session ended before Enter. No Enter was pressed, and PiKVM was asked to empty the line of the prompt again.", failure()
        )
        assertEquals(listOf(powerOn, emptyLine, print, emptyLine), actions)
    }

    @Test
    fun thePassphraseIsNotTypedWhenPiKvmIsGone() {
        nas()
        assertBegins("PiKVM stopped answering while waiting for the prompt", failure { if (it.startsWith("PiKVM was asked to press")) kvm.close() })
        assertEquals(listOf(powerOn), actions)
    }

    @Test
    fun aPassphraseThatPiKvmCannotTypeStartsNothing() {
        nas()
        val error = assertThrows(IOException::class.java) { start(passphrase = "schl\u00fcssel") }
        assertBegins("The saved LUKS passphrase has characters that PiKVM cannot type", error.message.orEmpty())
        assertEquals(emptyList<FakePiKvm.Sent>(), kvm.sent)
    }

    @Test
    fun aPiKvmThatCannotReadTheScreenDoesNotStartTheNas() {
        kvm.ocrEnabled = false
        failure()
        assertEquals(emptyList<String>(), actions)
    }

    @Test
    fun aPiKvmWithAnotherCertificateGetsNothing() {
        kvm.screen = prompt
        failure(kvm.config(fingerprint = "0".repeat(64)))
        assertEquals(emptyList<FakePiKvm.Sent>(), kvm.sent)
    }
}
