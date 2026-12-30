/*
 * RunKeeper.kt: the one thing the app does at a time (a "run"), its messages and
 * its question, and the clock and the time limit that the runs go by.
 *
 * A run belongs to the app, not to the page: Android can take the page away and
 * build it anew at any moment, and the run goes on.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import android.os.SystemClock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** A question that only the user can answer; [yes] is the text of the button that agrees. */
data class Question(val title: String, val text: String, val yes: String)

/**
 * Keeps the run and shows it on the page that is visible now. [P] is the class of the pages, [main] their thread,
 * [worker] the one background thread, and [show] puts a state on a page. The functions here belong to the main thread;
 * those of a [Run] say where they belong.
 */
class RunKeeper<P : Any>(
    private val main: Executor,
    private val worker: Executor,
    private val clock: RunClock = RunClock(),
    private val show: (P, State) -> Unit
) {
    /** What a page shows. Without a [cancelLabel] there is no Cancel button. The [message] stays when the run has ended. */
    data class State(
        val message: String = "Ready",
        val running: Boolean = false,
        val cancelLabel: String? = null,
        val question: Question? = null
    )

    /** What a page that is built now has to show. */
    var state = State()
        private set
    private var current: Run? = null
    private var page: P? = null
    private var result: ((P) -> Unit)? = null

    /** This page is visible now: it gets the state, and the result of a run that ended while there was no page. */
    fun attach(visible: P) {
        page = visible
        show(visible, state)
        handOver()
    }

    /**
     * This page is not visible any more; the run goes on. If Android builds the page anew ([rebuild]), an open question
     * comes back with the next page. Otherwise the user has left the app, and that means no: nobody may say yes hours
     * later to what the screen showed then.
     */
    fun detach(hidden: P, rebuild: Boolean) {
        if (page !== hidden) return // the next page is there already
        page = null
        if (!rebuild) state.question?.let { answer(it, false) }
    }

    /** A page is gone for good, and with it Android's biometric prompt: a run that still waits for it would never end. */
    fun close() {
        if (page == null && current?.working == false) finish("Cancelled. Nothing was done.")
    }

    /** Begins a run. Null: there is one already, or no page is visible. Whatever asks for the biometric comes after this. */
    fun begin(message: String, cancelLabel: String? = "Cancel"): Run? {
        if (current != null || page == null) return null
        val run = Run()
        current = run
        change(State(message, running = true, cancelLabel = cancelLabel))
        return run
    }

    /** Another message for the pages, while there is no run. */
    fun say(message: String) {
        if (current == null) change(State(message))
    }

    /** The Cancel button. A run that has not started its work yet ends at once; any other ends itself as soon as it can. */
    fun cancel() {
        val run = current ?: return
        if (!run.cancelled.compareAndSet(false, true)) return
        if (!run.working) return finish("Cancelled. Nothing was done.")
        change(state.copy(message = "Cancellation requested. Waiting until the app can stop…", cancelLabel = null))
        state.question?.let { answer(it, false) }
        val breakOff = run.onCancel ?: return
        thread(isDaemon = true, name = "nas-start-cancel") {
            // Again and again: a request that is only about to begin takes no notice of it.
            while (!run.over) {
                breakOff()
                Thread.sleep(250L)
            }
        }
    }

    /** The answer to [question]. If the run does not wait for it any more, nothing happens. */
    fun answer(question: Question, yes: Boolean) {
        if (state.question !== question) return
        val waiting = current?.waiting
        current?.waiting = null
        change(state.copy(question = null))
        waiting?.complete(yes)
    }

    /** The new state, for the page that is there now and for each later one. */
    private fun change(new: State) {
        state = new
        page?.let { show(it, new) }
    }

    /** The run is over: its last message, and its result for a page. The result of a cancelled run interests nobody. */
    private fun finish(message: String) {
        val run = current ?: return
        run.over = true
        run.onCancel = null // it leads to a password
        result = if (run.cancelled.get()) null else run.result
        current = null
        change(State(message))
        handOver()
    }

    /** Gives the result to the page, if one is visible. A result can begin the next run or leave the page. */
    private fun handOver() {
        val visible = page ?: return
        val ready = result ?: return
        result = null
        ready(visible)
    }

    /** One run. When it has ended, its functions do nothing any more. */
    inner class Run {
        /** True after Cancel. A run looks at it before each step that changes something. */
        val cancelled = AtomicBoolean(false)

        /** Called after Cancel, on a thread of its own, until the run has ended: breaks off what the run is waiting for. */
        @Volatile var onCancel: (() -> Unit)? = null

        internal var working = false
        internal var waiting: CompletableFuture<Boolean>? = null
        @Volatile internal var result: ((P) -> Unit)? = null
        @Volatile internal var over = false
        private val begun = clock.now()

        /**
         * Goes on with [task] in the background, once. What [task] returns is the last message of the run. If it fails,
         * that is [failed] and the reason; an [InterruptedException] is a run that the user cancelled, and its text says
         * so. Only from the main thread.
         */
        fun work(failed: String, task: () -> String) {
            if (current !== this || working) return
            // Android can hand over a fingerprint much later, when the app is opened again: that is no start any more.
            if (clock.now() - begun > LONGEST_WAIT_MS) return finish("The biometric took longer than 2 minutes. Nothing was done.")
            working = true
            worker.execute {
                val message = try {
                    task()
                } catch (e: InterruptedException) {
                    textOf(e)
                } catch (e: Throwable) {
                    "$failed: ${textOf(e)}"
                }
                onMain { finish(message) }
            }
        }

        /** Ends a run that has nothing to do in the background, with a [result] for the page. Only from the main thread. */
        fun end(message: String, result: (P) -> Unit) {
            if (current !== this || working) return
            this.result = result
            finish(message)
        }

        /** What the page that is visible at the end of the run, or the next one, shall do. From the background, like the rest. */
        fun deliver(result: (P) -> Unit) {
            this.result = result
        }

        /** Another message. */
        fun status(message: String) = onMain { change(state.copy(message = message)) }

        /** Another text for the Cancel button, or null for no button. After Cancel there is none anyway. */
        fun cancelLabel(label: String?) = onMain { if (!cancelled.get()) change(state.copy(cancelLabel = label)) }

        /** Asks on the page and waits for the answer. Cancel means no, and so does an app that nobody looks at. */
        fun ask(question: Question): Boolean {
            val answer = CompletableFuture<Boolean>()
            main.execute {
                if (current !== this || cancelled.get() || page == null) {
                    answer.complete(false)
                } else {
                    waiting = answer
                    change(state.copy(question = question))
                }
            }
            return answer.get()
        }

        /** On the main thread, if this run is still the current one. */
        private fun onMain(action: () -> Unit) = main.execute { if (current === this) action() }
    }

    private companion object {
        /** How long a run may wait for the biometric. */
        const val LONGEST_WAIT_MS = 2 * 60_000L
    }
}

/**
 * The clock of the runs: milliseconds that only go forwards, whatever happens to the time of day. The time in which the
 * phone sleeps counts, too: after an hour in a pocket a start is too old to type anything.
 */
open class RunClock {
    /** Milliseconds since the phone was switched on. */
    open fun now(): Long = SystemClock.elapsedRealtime()

    /** Waits. */
    open fun pause(ms: Long) = Thread.sleep(ms)
}

/** Does [action]. If it takes longer than [ms] milliseconds, another thread calls [stop], which has to end it. */
fun <T> withTimeLimit(ms: Long, stop: () -> Unit, action: () -> T): T {
    val done = CountDownLatch(1)
    thread(isDaemon = true, name = "nas-start-limit") {
        if (!done.await(ms, TimeUnit.MILLISECONDS)) stop()
    }
    try {
        return action()
    } finally {
        done.countDown()
    }
}

/** The text of an error for the user. It is intentionally not logged. The texts of the app's own errors contain no credentials. */
fun textOf(error: Throwable): String = error.message?.take(1000) ?: error.javaClass.simpleName
