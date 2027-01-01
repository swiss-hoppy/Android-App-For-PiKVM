/*
 * StartupRunner.kt: "Start NAS" from the power button to the result of Enter, and
 * what decides whether a screen shows the unlock prompt (PromptDetector,
 * ScreenScanner).
 *
 * The passphrase is typed once, and only after the prompt was recognised; the
 * app never tries again by itself.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import ch.home.nasstart.PromptDetector.AfterEnter
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One run of "Start NAS". Its progress goes to [status]; [ask] puts a question to the user and waits for the answer;
 * [cancelled] becomes true when the user taps Cancel. [lastEnter] outlives the run: the next one needs it.
 */
class StartupRunner(
    private val client: PiKvmClient,
    config: AppConfig,
    private val passphrase: String,
    private val cancelled: AtomicBoolean,
    private val ask: (Question) -> Boolean,
    private val lastEnter: LastEnter,
    private val clock: RunClock = RunClock(),
    private val status: (String) -> Unit
) {
    private val scanner = ScreenScanner(client, config.extraPromptMarker)
    private var video: AutoCloseable? = null
    private var videoSessions = 0
    private var videoSince = 0L
    private var pressed = false
    private var lightSeen = false

    /**
     * Returns the message for a start that has ended as the user wanted. An [InterruptedException] is a start that the
     * user cancelled, any other exception says why it stopped; each message says what the app has done until then.
     */
    fun run(): String {
        if (!PiKvmSecrets.canBeTyped(passphrase)) {
            throw IOException("The saved LUKS passphrase has characters that PiKVM cannot type on a US keyboard, so it would type a wrong one. Nothing was pressed or typed. The manual says what to do about it (\"First-time setup\").")
        }
        status("Checking PiKVM connection and OCR…")
        try {
            lightSeen = try {
                client.checkConnectionAndFeatures()
            } catch (e: IOException) {
                checkCancelled()
                throw e
            }
            firstLook()?.let { return it }

            val deadline = clock.now() + WAIT_MS
            var answered = clock.now()
            var last: ScreenScanner.Result? = null
            var detected = false
            var held: String? = null
            var darkLooks = 0
            var darkSince = 0L
            // While something holds the passphrase back although the prompt is there, the app waits longer: half a minute, or three.
            while (!detected && (clock.now() < deadline || held != null)) {
                checkCancelled()
                val elapsed = minOf(WAIT_MS, WAIT_MS - (deadline - clock.now())) / 1000
                val waiting = "Waiting for the LUKS unlock prompt (%d:%02d of 5:00). Keep the app open.".format(elapsed / 60, elapsed % 60)
                try {
                    openVideo()
                    val light = client.powerLedOn() == true
                    lightSeen = lightSeen || light
                    var lookedAt = clock.now()
                    var look = scanner.scan()
                    held = null
                    if (look.matched) {
                        // Once more: an error line that stands on the screen for a second only is gone then.
                        clock.pause(2_000L)
                        lookedAt = clock.now()
                        look = scanner.scan()
                        checkCancelled()
                    }
                    answered = clock.now()
                    last = look
                    if (look.matched) {
                        held = reasonToWait(look)
                        if (held == null) {
                            // What an earlier start or somebody else has left in the line must not stand before the passphrase.
                            client.emptyLine()
                            // Without this session, or after the phone has slept in between, the look is worth nothing any more.
                            detected = client.videoSessionOpen && clock.now() - lookedAt < LOOK_COUNTS_MS
                        }
                    }
                    if (!light && look.frameSize == null && lightSeen) {
                        if (darkLooks++ == 0) darkSince = clock.now()
                    } else {
                        darkLooks = 0
                    }
                    if (!detected) status("$waiting PiKVM sees the power light ${if (light) "on" else "off"}.\n\n${held ?: look.report()}")
                } catch (e: IOException) {
                    checkCancelled()
                    if (clock.now() - answered >= PATIENCE_MS) {
                        throw IOException("PiKVM stopped answering while waiting for the prompt: ${sentence(e)} No passphrase was sent.")
                    }
                    status("$waiting\n\nPiKVM was slow to answer (${textOf(e)}); retrying…")
                }
                if (darkLooks >= 3 && clock.now() - darkSince >= SURELY_OFF_MS) {
                    throw IOException("The NAS has switched off while the app was waiting for its unlock prompt. No passphrase was sent. Tap Start NAS again to switch it on.")
                }
                if (!detected) clock.pause(2_000L)
            }

            checkCancelled()
            if (!detected) {
                val light = if (lightSeen) "" else " PiKVM has not seen the power light on: the NAS did not start, or its power light is not connected to PiKVM."
                throw IOException("No unlock prompt recognised within 5 minutes, so no passphrase was sent.$light\n\n" +
                    (last?.report() ?: "PiKVM never returned a readable screen."))
            }

            status("LUKS prompt detected. Sending the passphrase once using en-us…")
            var typing = true
            try {
                client.typeLuksPassphrase(passphrase)
                typing = false
                clock.pause(1_000L)
                if (!client.videoSessionOpen) throw IOException("PiKVM's video session ended before Enter.")
                checkCancelled()
            } catch (e: InterruptedException) {
                throw InterruptedException("Startup automation cancelled. ${takeBack(typing)}")
            } catch (e: NotSentException) {
                throw IOException("${sentence(e)} Nothing was typed.")
            } catch (e: IOException) {
                throw IOException("${sentence(e)} ${takeBack(typing)}")
            }
            val before = last?.text.orEmpty()
            lastEnter.note(clock.now(), PromptDetector.traces(before))
            var enterAnswered = true
            try {
                client.pressEnter()
            } catch (e: IOException) {
                if (e is HttpStatusException || e is NotSentException) {
                    lastEnter.forget()
                    throw IOException("PiKVM did not press Enter: ${sentence(e)} ${takeBack(typing)}")
                }
                // Nobody knows whether Enter was pressed. The screen shows it; a second Enter could answer another question.
                enterAnswered = false
            }
            return watch(before, enterAnswered)
        } finally {
            video?.close()
        }
    }

    /**
     * Looks at the NAS's power light and screen before anything is pressed, and asks the user if the NAS seems to be on.
     * Then PiKVM presses the power button, unless the NAS is on. Returns the last message of a start that ends here, or null.
     */
    private fun firstLook(): String? {
        status("Looking at the NAS's screen…")
        val look = try {
            scanner.firstScan(clock) {
                checkCancelled()
                openVideo()
                lightSeen = client.powerLedOn() == true || lightSeen
            }
        } catch (e: IOException) {
            checkCancelled()
            throw IOException("PiKVM cannot show the NAS's screen: ${sentence(e)} Nothing was pressed or typed.")
        }
        checkCancelled()
        val goOn = when {
            PromptDetector.showsLogin(look.text) ->
                return "The NAS is running already: its screen shows a login. Nothing was pressed or typed."
            lightSeen || look.matched -> ask(Question(
                "The NAS is on already",
                (if (lightSeen) "PiKVM sees the power light on." else "PiKVM sees an unlock prompt.") +
                    "\n\n${look.report()}\n\nShall the app wait for the unlock prompt and type the passphrase there? It does not press the power button.",
                "Wait for the prompt"
            ))
            look.frameSize != null -> ask(Question(
                "Is the NAS really off?",
                "PiKVM sees the power light off, but it gets a picture from the NAS. If the NAS is on and only its light is not connected to PiKVM, pressing the power button shuts it down.\n\n${look.report()}\n\nShall PiKVM press the power button?",
                "Press the button"
            )).also { if (it) pressPowerButton() }
            else -> {
                pressPowerButton()
                true
            }
        }
        checkCancelled()
        return if (goOn) null else "Nothing was pressed or typed: the app got no yes to its question. (Leaving the app counts as no, too.)"
    }

    /** Asks PiKVM for a short press of the power button, once. PiKVM presses only if it sees the power light off. */
    private fun pressPowerButton() {
        checkCancelled()
        status("Asking PiKVM to press the power button…")
        lastEnter.forget() // it was a start before this one
        try {
            client.powerOn()
        } catch (e: IOException) {
            if (e is HttpStatusException || e is NotSentException) {
                throw IOException("PiKVM did not press the power button: ${sentence(e)} Nothing was typed.")
            }
            // Only the answer got lost. A second press could switch the NAS off again: the power light shows whether it starts.
        }
        pressed = true
        status("PiKVM was asked to press the power button. Waiting for the LUKS unlock prompt…")
    }

    /**
     * Opens PiKVM's video session, and a new one if it was lost. Never between the typing and Enter: PiKVM drops the keys
     * that it has not sent yet when a client connects or leaves.
     */
    private fun openVideo() {
        if (client.videoSessionOpen) return
        if (videoSessions >= MOST_VIDEO_SESSIONS) throw IOException("PiKVM's video session was lost $videoSessions times")
        video?.close()
        // Opening /api/ws?stream=1 activates PiKVM's video streamer for OCR snapshots.
        video = client.openVideoSession()
        videoSessions++
        clock.pause(1_000L)
        videoSince = clock.now()
    }

    /** The prompt of [look] is there: why the passphrase must not be typed yet all the same, or null if it may. */
    private fun reasonToWait(look: ScreenScanner.Result): String? {
        lastEnter.secondsSince(clock.now(), PromptDetector.traces(look.text))?.let { seconds ->
            return "The unlock prompt is there, but the app has submitted a passphrase $seconds seconds ago, and the NAS may still be checking it. The app types the next one when the NAS asks again, or 3 minutes after the last one."
        }
        if (videoSessions > 1 && clock.now() - videoSince < SETTLED_MS) {
            return "The unlock prompt is there, but the video session was lost and opened again. The app waits half a minute: until then PiKVM can drop keys, because it ends the lost session."
        }
        return null
    }

    /**
     * For a start that ends between the typing and Enter: empties the line and says what is left in it. If PiKVM's answer
     * to the passphrase was lost, it can be [stillTyping]: then the line is emptied after the last key.
     */
    private fun takeBack(stillTyping: Boolean): String {
        status("Emptying the line of the prompt again…")
        if (stillTyping) clock.pause(2_000L + typingTimeMs(passphrase))
        for (attempt in 1..3) {
            try {
                if (!client.emptyLine()) break
                clock.pause(1_000L) // the end of the video session would drop keys that still wait in PiKVM
                return "No Enter was pressed, and PiKVM was asked to empty the line of the prompt again."
            } catch (e: IOException) {
                clock.pause(2_000L)
            }
        }
        return "No Enter was pressed, but the passphrase can still stand in the line of the prompt: whoever presses Enter there submits it. Open PiKVM's page and empty the line with Ctrl+U."
    }

    /** Watch the question after Enter. A cleared prompt tells us nothing about when NAS services are ready. */
    private fun watch(before: String, enterAnswered: Boolean): String {
        val submitted = if (enterAnswered) "Passphrase submitted." else "PiKVM did not confirm Enter."
        status("$submitted Checking the LUKS prompt…")
        val old = PromptDetector.traces(before)
        val deadline = clock.now() + WATCH_MS
        var previous = AfterEnter.NO_VIDEO
        var absent = 0
        var promptWasGone = false
        var seen = "PiKVM has no video from the NAS."

        while (clock.now() < deadline) {
            clock.pause(2_500L)
            if (cancelled.get() || clock.now() >= deadline) break
            val look = try {
                openVideo()
                scanner.scan()
            } catch (e: IOException) {
                seen = "PiKVM stopped answering. ${sentence(e)}"
                null
            }
            if (cancelled.get()) break
            val now = when {
                look == null -> AfterEnter.NO_VIDEO
                look.frameSize == null -> {
                    seen = "PiKVM has no video from the NAS."
                    AfterEnter.NO_VIDEO
                }
                else -> PromptDetector.afterEnter(look.text, old, promptWasGone)
            }
            // A blank picture can be the brief pause before the same question comes back.
            val clear = now == AfterEnter.CLEARED || now == AfterEnter.UNLOCKED
            absent = if (clear || now == AfterEnter.BLANK) absent + 1 else 0
            if (absent > 0) promptWasGone = true
            when (now) {
                AfterEnter.NO_VIDEO -> Unit
                AfterEnter.WAITING -> seen = "The LUKS prompt is still visible."
                AfterEnter.CHECKING -> seen = "The NAS is still checking the passphrase."
                AfterEnter.BLANK -> seen = "PiKVM cannot read any text."
                AfterEnter.CLEARED, AfterEnter.UNLOCKED -> {
                    if (now == AfterEnter.UNLOCKED && previous == now) {
                        return "The disk is unlocked. The NAS is continuing its boot process."
                    }
                    if (previous == AfterEnter.CLEARED || previous == AfterEnter.UNLOCKED) return "LUKS prompt cleared."
                    seen = "The screen changed once."
                }
                AfterEnter.STOPPED -> {
                    seen = "The screen shows an emergency shell or an error."
                    if (previous == now) throw IOException("The passphrase was submitted, but the NAS has stopped starting. $seen Look at PiKVM's page.")
                }
                AfterEnter.WRONG, AfterEnter.AGAIN -> {
                    seen = "The NAS may be asking for a passphrase again."
                    if (previous == AfterEnter.WRONG || previous == AfterEnter.AGAIN) {
                        if (now == AfterEnter.WRONG) {
                            lastEnter.forget()
                            throw IOException("The screen appears to report an incorrect passphrase. The app did not retry it.")
                        }
                        throw IOException("The NAS asks for a passphrase again: check which disk is asking on PiKVM's page. The app typed nothing more.")
                    }
                }
            }
            if (absent >= 3 && enterAnswered) {
                return "Passphrase submitted. PiKVM no longer shows the LUKS prompt."
            }
            if (now == AfterEnter.NO_VIDEO || now == AfterEnter.WAITING || now == AfterEnter.CHECKING) {
                if (clock.now() >= deadline) break
                val seconds = (deadline - clock.now() + 999) / 1000
                status("$submitted $seen Checking for up to $seconds more seconds.")
            }
            previous = now
        }
        val advice = if (enterAnswered) "Check PiKVM before trying again."
            else "If the passphrase is still in the prompt, clear it with Ctrl+U on PiKVM's page."
        if (cancelled.get()) throw InterruptedException("Stopped watching. $submitted $advice")
        throw IOException("$submitted $seen $advice")
    }

    /** The text of an error as a sentence. */
    private fun sentence(error: IOException): String = textOf(error).trimEnd('.', ' ') + "."

    /** Ends the run if the user has tapped Cancel. Only before the passphrase is typed. */
    private fun checkCancelled() {
        if (!cancelled.get()) return
        val nas = if (pressed) " PiKVM was asked to switch the NAS on already: it goes on to its unlock prompt and waits there." else ""
        throw InterruptedException("Startup automation cancelled. No passphrase was typed.$nas")
    }

    private companion object {
        /** How long the app waits for the prompt. */
        const val WAIT_MS = 5 * 60_000L

        /** How long PiKVM may give no useful answer while the app waits for the prompt. */
        const val PATIENCE_MS = 60_000L

        /** How old a look at the prompt may be when the app types. PiKVM's answers take less: the phone has slept then. */
        const val LOOK_COUNTS_MS = 60_000L

        /** How long light and picture must be gone before the NAS counts as off: a light can blink, and a NAS can restart. */
        const val SURELY_OFF_MS = 20_000L

        /** When PiKVM has noticed the end of a lost session for certain (up to 22 seconds after its last sign of life). */
        const val SETTLED_MS = 30_000L

        /** How long to watch this submission. LastEnter separately guards any later attempt for three minutes. */
        const val WATCH_MS = 30_000L

        const val MOST_VIDEO_SESSIONS = 6
    }
}

/**
 * When the app last pressed Enter behind a passphrase, and what the screen showed then. While the NAS checks a
 * passphrase its text console looks as before, but what is typed then appears there in clear.
 */
class LastEnter {
    private var at: Long? = null
    private var screen = PromptDetector.Traces()

    /** Enter is pressed [now]; [before] is what the screen says until then. */
    fun note(now: Long, before: PromptDetector.Traces) {
        at = now
        screen = before
    }

    /** The NAS has checked that passphrase, or it was switched on again since then. */
    fun forget() {
        at = null
    }

    /** The seconds since Enter if the NAS may still be checking; null if that is long ago, or if it has asked again since. */
    fun secondsSince(now: Long, seen: PromptDetector.Traces): Long? {
        val since = now - (at ?: return null)
        if (since >= CHECK_MS || seen.questions > screen.questions || seen.errors > screen.errors) return null
        return since / 1000
    }

    companion object {
        /** Longer than a NAS checks a passphrase: 2 seconds for each key of the disk, or some more on a slow processor. */
        const val CHECK_MS = 3 * 60_000L
    }
}

/**
 * Decides whether PiKVM's OCR text ends with the question for a disk's passphrase. The words may stand anywhere in a log
 * or on a login screen; a question that waits for an answer stands at the end.
 */
object PromptDetector {
    /** Stands in place of a message of the kernel. */
    private const val KERNEL = '\u0001'

    // "[   12.345678] usb 1-3: ...", up to the end of its line. The brackets are often misread.
    private val kernelMessage = Regex("\\S{0,2} {0,8}\\d{1,6}[.,]\\d{6}\\S{0,2} [^\\n]*")

    // Debian's and Ubuntu's question, "Please unlock disk dm_crypt-1", tolerating common OCR slips like l/1/i.
    private val debianQuestion = Regex("(?:p[l1i|]ease )?un[l1i|]ock ?d[i1l|]sk")

    // The wording of systemd, cryptsetup, GRUB and dracut. "Enter passphrase for key ..." is a question of ssh.
    private val otherQuestion = Regex("(?:p[l1i|]ease )?enter passphrase (?:or recovery key )?for(?! key)|password \\(/dev/")

    // Any other wording, if none of these is there: the word is the last of its kind, it ends the text or a colon
    // follows soon, and a word for a disk stands near it.
    private val looseQuestion =
        Regex("(?:passphrase|pass phrase|password)(?!.*pass ?(?:phrase|word))(?:[^:]{0,80}:.{0,40}|\\W{0,40})$")
    private val diskWord = Regex("disk|crypt|luks|unlock|volume|/dev/|partition|drive")

    /** A bare console login when OCR misses the colon. Only used after Enter. */
    private val consoleLogin = Regex("""(?!last |failed |incorrect )[\w.-]+ +[l1i|]og[l1i|]n""", RegexOption.IGNORE_CASE)

    // Somebody's session, or a question that is not for a disk: no line of such a screen is the unlock prompt.
    private val login = Regex("[l1i|]og[l1i|]n ?:")
    private const val ROOT_SHELL = "(?:ba)?sh-\\d[\\w. ]{0,8}[$#]"

    // The line where a shell waits for a command: "root@nas:~#" or "somebody@nas:~>", "[root@nas ~]#" (Fedora, Arch),
    // "nas:~ #" (openSUSE), "root@nas /mnt #". The bracket and "~" can be misread, and the cursor can stand behind it as "_".
    private const val SHELL = "\\w@[\\w.-]+ ?: ?\\S*? ?[#$%>]|\\w@[\\w.-]+ [^#$]{1,60}?[\\])}ijl1|] ?[#$](?:[ _]|$)" +
        "|\\w@[\\w.-]+ [~/]\\S{0,60}? ?[#$%](?:[ _]|$)|\\w(?: ?: ?[~/]\\S{0,60}?|:-| ~) ?#(?:[ _]|$)"

    // The shells before the system disk is there, of Arch, "[rootfs ~]#", and of dracut, "dracut:/#".
    private const val RESCUE_SHELL = "emergency shell|[\\[({]rootfs [^#$]{1,60}?[\\])}ijl1|] ?[#$](?:[ _]|$)|dracut ?:/\\S{0,60}? ?#"
    private val elsewhere = Regex(
        "${login.pattern}|grub(?: rescue)? ?>|$SHELL|$ROOT_SHELL|$RESCUE_SHELL|sudo|for (?:system )?maintenance" +
            "|password entry required|ask-password-agent|/\\.ssh/"
    )

    // Stands behind a question that has its answer already: systemd writes nothing while a question is open.
    // "[ OK ]" is often misread, for example as "c ok j".
    private val answered = Regex(
        "set up success|tries exceeded|no key available|dropping to a shell|initramfs\\)|(?:emergency|rescue) mode|start job|/start running" +
            "|(?:^| )(?:starting|started|finished|mounting|mounted|reached target) " +
            "|(?:^| )[\\[({cl|] ?(?:[o0]k|failed|depend) ?[\\])}jl1|]{1,2}(?: |$)"
    )

    private val openedSign = Regex("set up success|finished (?:systemd-)?crypt|reached target (?:cryptsetup|local encrypted)")
    private val unlockedSign = Regex("${openedSign.pattern}|${login.pattern}")
    private val startJob = Regex("start job|/start running")
    private val diskJob = Regex("start job[^(]{0,100}(?:crypt|/dev/|dracut)|(?:crypt|dev-|dracut)\\S{0,120}/start running")
    private val stoppedSign =
        Regex("initramfs\\)|dropping to a shell|(?:emergency|rescue) mode|grub rescue ?>|$ROOT_SHELL|$RESCUE_SHELL|for (?:system )?maintenance")
    private val errorSign = Regex("wrong passphrase|incorrect passphrase|authentication failed|bad password|no key available")

    /** The longest text behind the words of a question: the disk's name, systemd's hint, the logo of a boot screen. */
    private const val LONGEST_REST = 250

    /**
     * What a screen says about the unlocking: whether it [asks] for a passphrase now; whether the disk of the last question
     * is [unlocked], still being checked, or the start of the NAS has [stopped] behind it; and how many questions, errors
     * and messages about [opened] disks it shows, the old ones included.
     */
    data class Traces(
        val asks: Boolean = false,
        val unlocked: Boolean = false,
        val checking: Boolean = false,
        val typed: Boolean = false,
        val stopped: Boolean = false,
        val questions: Int = 0,
        val errors: Int = 0,
        val opened: Int = 0
    )

    /** A text that PiKVM has read, prepared for the questions above. */
    private class Screen(ocr: String) {
        /** Small letters, [KERNEL] for each message of the kernel, and one blank or line break for each row of them. */
        val lines = ocr.replace(kernelMessage, " $KERNEL ").lowercase(Locale.ROOT)
            .replace(Regex("\\s+")) { if ('\n' in it.value) "\n" else " " }.trim()

        /** The same without line breaks: the text recognition also puts one where a long line of the screen ends. */
        val text = lines.replace('\n', ' ')

        private val fromDebian = debianQuestion.findAll(text).lastOrNull()?.range
        private val fromOthers = otherQuestion.findAll(text).lastOrNull()?.range
        private val known = listOfNotNull(fromDebian, fromOthers).maxByOrNull { it.last }
        private val loose = if (known != null) null else looseQuestion.find(text)?.range?.first

        /** Where the last question begins, or null if there is none. In another wording the disk can stand before the word. */
        private val start = known?.first
            ?: loose?.let { maxOf(0, it - 40) }?.takeIf { diskWord.containsMatchIn(text.substring(it)) }

        /** What stands behind its words; the whole text if there is no question. */
        val rest = text.substring(known?.let { it.last + 1 } ?: loose ?: 0)

        /** Is something typed behind the colon of the question? Its stars are misread as letters. Debian's question shows none. */
        val typedBehind: Boolean
            get() {
                val line = lines.substring((known ?: return false).last + 1).substringBefore('\n')
                val behind = line.substringAfterLast(':', "")
                return behind.count { it in 'a'..'z' || it in '0'..'9' || it == '*' } >= 4 && !Regex("press|tab|echo").containsMatchIn(behind)
            }

        /** Is there a question for a disk's passphrase, and no line behind it that says what came of it? */
        private val noResult: Boolean
            get() = start != null && rest.length <= LONGEST_REST && !answered.containsMatchIn(rest) &&
                !elsewhere.containsMatchIn(text) && !typedBehind

        /**
         * Has the question got its Enter? On a plain console Debian's program keeps the kernel quiet while its question is
         * open; behind the one of systemd the kernel goes on all the time.
         */
        private val gotEnter: Boolean get() = known != null && known == fromDebian && KERNEL in rest

        /** Does the text end with a question for a disk's passphrase that nobody has answered? */
        val asks: Boolean get() = noResult && !gotEnter

        /**
         * Does the NAS check a passphrase? systemd shows its jobs in turn, so behind the question each of them can stand for
         * the check. If the question is not on the screen any more, only a job for the encryption does, or one that waits for
         * a disk: that can be the one behind the encryption.
         */
        val checking: Boolean
            get() = (noResult && gotEnter) || (if (start == null) diskJob else startJob).containsMatchIn(rest)

        /** Is the extra text part of the last question, or behind it? An answered question above it does not count. */
        fun hasIt(extraMarker: String): Boolean {
            val line = lines.lastIndexOf('\n', start ?: 0) + 1
            return extraMarker.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT) in text.substring(line)
        }
    }

    /** Is it an unlock prompt, and is the extra text in it that the user may have asked for? */
    fun isLuksPrompt(ocr: String, extraMarker: String): Boolean = Screen(ocr).let { it.asks && it.hasIt(extraMarker) }

    /** Is there anything on this screen that a NAS shows only before or after its unlock prompt? */
    fun speaksAgainst(ocr: String): Boolean = Screen(ocr).text.let { elsewhere.containsMatchIn(it) || answered.containsMatchIn(it) }

    /** Does the screen end with the login of a system that runs? */
    fun showsLogin(ocr: String): Boolean = Regex("${login.pattern} ?.{0,60}$").containsMatchIn(Screen(ocr).text)

    /** What the screen says about the unlocking, whatever the extra text in the settings is. */
    fun traces(ocr: String): Traces {
        val screen = Screen(ocr)
        return Traces(
            asks = screen.asks,
            unlocked = unlockedSign.containsMatchIn(screen.rest),
            checking = screen.checking,
            typed = screen.typedBehind,
            stopped = stoppedSign.containsMatchIn(screen.rest) || ocr.contains("kernel panic", ignoreCase = true),
            questions = debianQuestion.findAll(screen.text).count() + otherQuestion.findAll(screen.text).count(),
            errors = errorSign.findAll(screen.text).count(),
            opened = openedSign.findAll(screen.text).count()
        )
    }

    /** What one picture says after Enter. NO_VIDEO is different from a live picture with no readable text. */
    enum class AfterEnter { NO_VIDEO, BLANK, WAITING, CHECKING, WRONG, AGAIN, STOPPED, UNLOCKED, CLEARED }

    /** Look for a new error or an active question first. An answered question can stay in the console history. */
    fun afterEnter(ocr: String, before: Traces, promptWasGone: Boolean): AfterEnter {
        if (ocr.isBlank()) return AfterEnter.BLANK
        val now = traces(ocr)
        // A boot screen can go on showing the message about the first of two disks: it says nothing about the second one.
        val oldMessage = now.questions == 0 && now.opened in 1..before.opened
        return when {
            now.stopped -> AfterEnter.STOPPED
            now.errors > before.errors -> AfterEnter.WRONG
            now.asks && (promptWasGone || now.questions > before.questions || now.opened > before.opened) -> AfterEnter.AGAIN
            now.asks -> AfterEnter.WAITING
            (now.unlocked && !oldMessage) || consoleLogin.matches(ocr.trim().substringAfterLast('\n').trim()) -> AfterEnter.UNLOCKED
            now.checking -> AfterEnter.CHECKING
            now.typed -> AfterEnter.WAITING
            else -> AfterEnter.CLEARED
        }
    }

    /** Human-readable explanation of what PiKVM currently sees, for the status line and errors. */
    fun describe(ocr: String?, extraMarker: String): String {
        if (ocr == null) return "PiKVM has no video from the NAS yet (no signal)."
        val text = ocr.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return "PiKVM sees the NAS screen, but no readable text on it."
        val shown = if (text.length > 400) "…" + text.takeLast(400) else text
        val verdict = when {
            isLuksPrompt(ocr, extraMarker) -> "This looks like the unlock prompt."
            isLuksPrompt(ocr, "") ->
                "This looks like an unlock prompt, but your extra required text \"${extraMarker.trim()}\" is not in it."
            else -> "This does not look like an unlock prompt that waits for its passphrase."
        }
        return "PiKVM reads: \"$shown\"\n$verdict"
    }
}

/** Reads the NAS screen through PiKVM OCR: the whole frame, and its centre if that shows no prompt. */
class ScreenScanner(private val client: PiKvmClient, private val extraMarker: String) {
    /** What one look at the screen gave. No [frameSize]: PiKVM has no picture from the NAS. */
    data class Result(val frameSize: Pair<Int, Int>?, val text: String, val matched: Boolean, val extraMarker: String) {
        /** What PiKVM sees, as a text for the user. */
        fun report(): String {
            if (frameSize == null) return PromptDetector.describe(null, extraMarker)
            return "Screen ${frameSize.first}x${frameSize.second}. ${PromptDetector.describe(text, extraMarker)}"
        }
    }

    /** One look at the screen. */
    fun scan(): Result {
        val nothing = Result(null, "", false, extraMarker)
        val size = client.frameSize() ?: return nothing
        var text = client.readOcr() ?: return nothing
        if (!PromptDetector.isLuksPrompt(text, "") && !PromptDetector.speaksAgainst(text)) {
            // A prompt between the pictures of a boot screen can be readable in the middle alone.
            val (w, h) = size
            val centre = client.readOcr(intArrayOf(w * 20 / 100, h * 50 / 100, w * 80 / 100, h * 92 / 100)).orEmpty()
            if (PromptDetector.isLuksPrompt(centre, "")) text = centre
        }
        return Result(size, text, PromptDetector.isLuksPrompt(text, extraMarker), extraMarker)
    }

    /**
     * The first look after a video session was opened. PiKVM's video needs some seconds until it has a picture: that there
     * is none counts only after 10 seconds. [beforeEach] is called before each try.
     */
    fun firstScan(clock: RunClock, beforeEach: () -> Unit = {}): Result {
        val startedAt = clock.now()
        while (true) {
            val late = clock.now() - startedAt >= VIDEO_STARTS_MS
            try {
                beforeEach()
                val result = scan()
                if (late || result.frameSize != null) return result
            } catch (e: IOException) {
                if (late) throw e
            }
            clock.pause(1_500L)
        }
    }

    private companion object {
        const val VIDEO_STARTS_MS = 10_000L
    }
}
