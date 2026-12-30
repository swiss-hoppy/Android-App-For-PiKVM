/*
 * RunKeeperTest.kt: what becomes of a run, its question and its result when the
 * page that began it is taken away, and when the user cancels it.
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class RunKeeperTest {
    @get:Rule
    val limit: Timeout = Timeout.seconds(30)

    /** A page that only notes what it shows and which results it gets. */
    private class Page {
        val shown = CopyOnWriteArrayList<RunKeeper.State>()
        val results = CopyOnWriteArrayList<String>()
        val message: String get() = shown.last().message
    }

    private val main = Executors.newSingleThreadExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private val clock = TestClock()
    private val keeper = RunKeeper<Page>(main, worker, clock) { page, state -> page.shown += state }
    private val first = Page()
    private val second = Page()
    private val question = Question("title", "text", "yes")

    @After
    fun stop() {
        main.shutdownNow()
        worker.shutdownNow()
    }

    /** Does something on the main thread, as Android and the buttons do, and waits for it. */
    private fun <T> onMain(action: () -> T): T = main.submit(Callable { action() }).get()

    /** Begins a run on the first page. */
    private fun begin(): RunKeeper<Page>.Run {
        onMain { keeper.attach(first) }
        return requireNotNull(onMain { keeper.begin("Working") })
    }

    /** Waits until the run that works now is over. */
    private fun finish() {
        worker.submit {}.get()
        onMain {}
    }

    /** Waits until the main thread has seen [condition]. */
    private fun waitFor(condition: () -> Boolean) {
        while (!onMain(condition)) Thread.sleep(5)
    }

    @Test
    fun aRunGoesOnWhenAndroidBuildsThePageAnew() {
        val run = begin()
        val goOn = CountDownLatch(1)
        onMain {
            run.work("Failed") {
                goOn.await()
                run.status("Half way")
                run.deliver { it.results += "result" }
                "Done"
            }
        }
        onMain { keeper.attach(second) }
        onMain { keeper.detach(first, rebuild = true) } // the old page goes after the new one came: it changes nothing
        assertEquals(listOf("Working", "Working"), listOf(first.message, second.message))
        goOn.countDown()
        finish()
        assertEquals(listOf("Working", "Half way", "Done"), second.shown.map { it.message }.distinct())
        assertFalse(second.shown.last().running)
        assertEquals(listOf("result"), second.results)
        assertEquals(emptyList<String>(), first.results)
    }

    @Test
    fun aResultWaitsForTheNextPage() {
        val run = begin()
        onMain { keeper.detach(first, rebuild = false) }
        onMain { keeper.close() } // ends only a run that waits for the biometric; this one is told to work before it
        assertEquals("Cancelled. Nothing was done.", onMain { keeper.state.message })
        onMain { run.work("Failed") { error("a run that has ended does nothing") } }

        val next = begin()
        val goOn = CountDownLatch(1)
        onMain { next.work("Failed") { goOn.await(); next.deliver { it.results += "result" }; "Done" } }
        onMain { keeper.detach(first, rebuild = false) }
        onMain { keeper.close() } // Back: the run goes on
        goOn.countDown()
        finish()
        assertEquals(emptyList<String>(), first.results)
        onMain { keeper.attach(second) }
        onMain { keeper.attach(first) }
        assertEquals("Done", second.message)
        assertEquals("once only", listOf("result") to emptyList<String>(), second.results.toList() to first.results.toList())
    }

    @Test
    fun thereIsOneRunAtATimeAndNoneWithoutAPage() {
        assertNull(onMain { keeper.begin("Working") })
        val run = begin()
        assertNull(onMain { keeper.begin("Another one") })
        onMain { keeper.say("no news while a run works") }
        assertEquals("Working", first.message)
        onMain { run.end("Ready") { it.results += "result" } }
        assertEquals(listOf("result"), first.results)
        onMain { keeper.say("news") }
        assertEquals("news", first.message)
        assertNotNull(onMain { keeper.begin("Another one") })
    }

    @Test
    fun aQuestionStaysWithTheNextPageAndTakesOneAnswer() {
        val run = begin()
        onMain { run.work("Failed") { "the answer is ${run.ask(question)}" } }
        waitFor { first.shown.last().question === question }
        onMain { keeper.detach(first, rebuild = true) }
        onMain { keeper.attach(second) }
        assertTrue(second.shown.last().question === question)
        onMain { keeper.answer(question, true) }
        onMain { keeper.answer(question, false) }
        finish()
        assertEquals("the answer is true", second.message)
    }

    /** Nobody may say yes hours later to what the screen showed then. */
    @Test
    fun whoLeavesTheAppSaysNo() {
        val run = begin()
        onMain { run.work("Failed") { "the answers are ${run.ask(question)} and ${run.ask(question)}" } }
        waitFor { first.shown.last().question === question }
        onMain { keeper.detach(first, rebuild = false) } // the second question comes while no page is there
        finish()
        assertEquals("the answers are false and false", onMain { keeper.state.message })
    }

    @Test
    fun cancelMeansNo() {
        val run = begin()
        onMain { run.work("Failed") { "the answers are ${run.ask(question)} and ${run.ask(question)}" } }
        waitFor { first.shown.last().question === question }
        onMain { keeper.cancel() }
        finish()
        assertEquals("the answers are false and false", first.message)
    }

    @Test
    fun cancelEndsARunThatWaitsForTheBiometric() {
        val run = begin()
        onMain { keeper.cancel() }
        assertEquals("Cancelled. Nothing was done.", first.message)
        val next = requireNotNull(onMain { keeper.begin("Another one") })
        onMain { run.work("Failed") { error("a cancelled run does nothing") } }
        onMain { run.end("Ready") { it.results += "result" } }
        assertEquals("Another one", first.message)
        assertEquals(emptyList<String>(), first.results)
        onMain { next.end("Ready") {} }
    }

    /** A request that is only about to begin takes no notice of it: one call is not enough. */
    @Test
    fun cancelBreaksOffUntilTheRunIsOver() {
        val calls = AtomicInteger()
        val run = begin()
        onMain {
            run.work("Failed") {
                run.onCancel = { calls.incrementAndGet() }
                run.cancelLabel("Stop")
                while (calls.get() < 3) Thread.sleep(10)
                run.cancelLabel("no new button after Cancel")
                run.deliver { it.results += "nobody waits for it any more" }
                throw InterruptedException("Cancelled by the user.")
            }
        }
        waitFor { first.shown.last().cancelLabel == "Stop" }
        onMain { keeper.cancel() }
        finish()
        assertEquals("Cancelled by the user.", first.message)
        assertNull(first.shown.last { it.running }.cancelLabel)
        assertEquals(emptyList<String>(), first.results)
        val until = calls.get()
        Thread.sleep(600)
        assertTrue("it ends with the run", calls.get() <= until + 1)
    }

    /** Android can hand over the fingerprint when the app is opened again, much later. */
    @Test
    fun aBiometricAfterTwoMinutesStartsNothing() {
        val run = begin()
        val worked = AtomicBoolean(false)
        clock.pause(121_000L)
        // The settings page shows no last message: its result says in a window how the run ended.
        run.deliver { it.results += keeper.state.message }
        onMain { run.work("Failed") { worked.set(true); "Done" } }
        finish()
        assertEquals("The biometric took longer than 2 minutes. Nothing was done.", first.message)
        assertEquals(listOf(first.message), first.results)
        assertFalse(worked.get())
    }

    @Test
    fun aRunThatFailsSaysWhy() {
        val run = begin()
        run.deliver { it.results += keeper.state.message }
        onMain { run.work("It failed") { throw IOException("there was a reason") } }
        finish()
        assertEquals("It failed: there was a reason", first.message)
        assertEquals(listOf(first.message), first.results)
        assertFalse(first.shown.last().running)
    }

    @Test
    fun theTimeLimitEndsWhatWaitsTooLong() {
        val stopped = CountDownLatch(1)
        assertThrows(IOException::class.java) {
            withTimeLimit(100L, stop = { stopped.countDown() }) {
                stopped.await()
                throw IOException("the connection was closed")
            }
        }
        val late = AtomicBoolean(false)
        assertEquals("result", withTimeLimit(100L, stop = { late.set(true) }) { "result" })
        Thread.sleep(300)
        assertFalse("what is done in time is not stopped later", late.get())
    }
}
