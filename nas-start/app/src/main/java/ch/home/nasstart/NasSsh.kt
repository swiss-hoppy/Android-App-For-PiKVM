/*
 * NasSsh.kt: "Stop NAS": reads the NAS's SSH host key for the settings page, and
 * shuts the NAS down over SSH.
 *
 * The password goes only to the server with the saved host key, and to sudo on
 * its standard input, never on a command line.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchAlgoNegoFailException
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Shuts the NAS down cleanly over SSH. The server's host key is pinned by its SHA-256 fingerprint
 * (the same "SHA256:..." text that `ssh-keygen -lf` prints), so the password is never sent to an impostor.
 * [limitMs] is the time for the whole login, and again for the answer to the command.
 */
class NasSsh(
    private val target: String,
    private val username: String,
    private val pinnedFingerprint: String,
    private val limitMs: Long = 20_000L
) {
    // What another thread may change while a login runs (the time limit, Cancel): only with this lock.
    private val lock = Any()
    private var socket: Socket? = null
    private var brokenOff = false
    private var tooSlow = false
    private var commandSent = false

    // The NAS has closed the connection, or it was silent for too long.
    @Volatile private var connectionLost = false

    /** A host key as [readHostKey] saw it: its type (such as ssh-ed25519) and its fingerprint. */
    data class HostKeyInfo(val type: String, val fingerprint: String)

    /** How the shutdown command ended when it did not fail. */
    sealed class ShutdownResult {
        /** The command ended with exit code 0. */
        object Accepted : ShutdownResult()
        /** The NAS ended the connection before it answered, as it can when it shuts down at once. */
        object ConnectionDropped : ShutdownResult()
        /** The time for the answer was over; the connection was still there. */
        object NoAnswer : ShutdownResult()
    }

    /** The NAS asks something at the login that is not the password, such as a one-time code. It gets no answer. */
    private class OtherQuestion(val question: String) : RuntimeException()

    /** Cancel: ends the login that runs. When the command is on its way already, this changes nothing. */
    fun breakOff() {
        synchronized(lock) {
            if (commandSent) return
            brokenOff = true
            closeSocket()
        }
    }

    /** Closes the connection below JSch. Whatever waits for the NAS then ends with an exception. */
    private fun closeSocket() {
        runCatching { socket?.close() }
    }

    /** Gives JSch a socket that this class can close from outside: at the time limit and at Cancel. */
    private inner class OwnSocket : SocketFactory {
        override fun createSocket(host: String, port: Int): Socket {
            val created = Socket()
            synchronized(lock) {
                socket = created
                if (brokenOff || tooSlow) closeSocket()
            }
            created.connect(InetSocketAddress(host, port), 12_000)
            return created
        }

        override fun getInputStream(socket: Socket): InputStream = object : FilterInputStream(socket.getInputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = try {
                super.read(b, off, len).also { if (it < 0) connectionLost = true }
            } catch (e: IOException) {
                connectionLost = true
                throw e
            }
        }

        override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
    }

    /**
     * The login of [session], with one time limit for all of it. JSch's own limit counts anew for each line it reads:
     * a server that goes on sending lines before its greeting would keep the app waiting without an end.
     */
    private fun connect(session: Session) {
        session.setSocketFactory(OwnSocket())
        withTimeLimit(limitMs, stop = { synchronized(lock) { tooSlow = true; closeSocket() } }) { session.connect(12_000) }
    }

    /**
     * Ends with the exception that says why a login or the key exchange failed. Our own reasons come first: JSch takes
     * a connection that was closed in the middle of a login for a refused password.
     */
    private fun stopBecauseOf(error: JSchException): Nothing {
        synchronized(lock) {
            if (brokenOff) throw InterruptedException(CANCELLED)
            if (tooSlow) {
                throw IOException("The NAS did not finish the SSH login within ${limitMs / 1000} seconds. Is it really the NAS that answers at this address?")
            }
        }
        val text = error.message ?: error.javaClass.simpleName
        // "Auth fail for methods 'publickey'": in quotes is what the NAS accepts.
        val accepted = Regex("for methods '([^']*)'").find(text)?.groupValues?.get(1)
        throw IOException(
            when {
                text.contains("HostKey has been changed", true) || text.contains("reject HostKey", true) ->
                    "The NAS SSH host key does not match the saved fingerprint. Nothing was sent. If the NAS was reinstalled, read and verify the key again in Settings."
                // JSch also says "Auth fail" when the answer to the password never came.
                connectionLost && text.contains("Auth fail", true) ->
                    "The NAS gave no answer to the password: the connection broke off, or the NAS was too slow. The shutdown command was not sent. Try again."
                accepted != null && !accepted.contains("password") && !accepted.contains("keyboard-interactive") ->
                    "The NAS accepts no password for the SSH login, only: $accepted. Allow the login with a password on the NAS, or use \"Press power button (short)\"."
                text.contains("Auth fail", true) || text.contains("Auth cancel", true) ||
                    text.contains("Too many authentication failures", true) ->
                    "The NAS rejected the username or password for SSH login."
                error is JSchAlgoNegoFailException && error.algorithmName == "server_host_key" ->
                    "The NAS has no SSH host key of a type that the app can use. It offers: ${error.serverProposal}. Make the missing ones on the NAS with \"sudo ssh-keygen -A\", restart SSH there (\"sudo systemctl restart ssh\"), then read the key again in Settings."
                else -> "Could not connect to the NAS over SSH: $text"
            }
        )
    }

    /** Reads the NAS host key without logging in: the connection is dropped right after the key exchange. */
    fun readHostKey(): HostKeyInfo {
        val (host, port) = parseTarget(target) ?: throw IOException("Enter the NAS address first.")
        val seen = AtomicReference<HostKeyInfo?>(null)
        val jsch = JSch()
        jsch.hostKeyRepository = PinnedRepository(expected = null, seen = seen)
        val session = jsch.getSession(username.ifBlank { "nas-start" }, host, port)
        session.setConfig("StrictHostKeyChecking", "yes")
        try {
            connect(session)
        } catch (e: JSchException) {
            // Expected: the key is reported as unknown, so JSch stops before authentication. Without a key it is an error.
            if (seen.get() == null) stopBecauseOf(e)
        } finally {
            session.disconnect()
        }
        return seen.get() ?: throw IOException("The NAS at $host:$port has shown no SSH host key.")
    }

    /**
     * Logs in with [password] and runs `sudo systemctl poweroff`, giving sudo the same password on stdin.
     * The password never appears on a command line. [onCommand] is called when [breakOff] cannot stop the command any more.
     */
    fun shutdown(password: String, onCommand: () -> Unit = {}): ShutdownResult {
        val (host, port) = parseTarget(target) ?: throw IOException("The NAS SSH address is not valid.")
        val jsch = JSch()
        jsch.hostKeyRepository = PinnedRepository(expected = normalizeFingerprint(pinnedFingerprint), seen = null)
        val session = jsch.getSession(username, host, port)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        // One wrong password, not six: more of them can lock the account or the phone's address on the NAS.
        session.setConfig("MaxAuthTries", "1")
        session.userInfo = PasswordOnly(password)
        try {
            val channel = try {
                connect(session)
                session.openChannel("exec") as ChannelExec
            } catch (e: JSchException) {
                stopBecauseOf(e)
            } catch (e: OtherQuestion) {
                throw IOException("The NAS asks \"${e.question}\" at the SSH login, and the app has only the password. Nothing was shut down.")
            }
            channel.setCommand("sudo -S -p '' systemctl poweroff")
            val stderr = channel.errStream
            val stdin = channel.outputStream
            synchronized(lock) {
                if (brokenOff) throw InterruptedException(CANCELLED)
                commandSent = true
            }
            onCommand()
            try {
                channel.connect(10_000)
            } catch (e: JSchException) {
                // The command is on its way, and only the answer is missing. It runs if sudo needs no password on this NAS.
                if (e.message.orEmpty().contains("timeout", true)) return ShutdownResult.NoAnswer
                throw IOException("The NAS accepted the login, but not the shutdown command: ${e.message}")
            }
            try {
                stdin.write((password + "\n").toByteArray(Charsets.UTF_8))
                stdin.flush()
                stdin.close()
            } catch (e: IOException) {
                // sudo may need no password on this NAS, and then the NAS can be gone already. The power light decides.
                return ShutdownResult.ConnectionDropped
            }

            val started = System.nanoTime() // a clock that only runs forwards
            while (!channel.isClosed && session.isConnected) {
                if (System.nanoTime() - started > TimeUnit.MILLISECONDS.toNanos(limitMs)) return ShutdownResult.NoAnswer
                Thread.sleep(200L)
            }
            if (!channel.isClosed) return ShutdownResult.ConnectionDropped
            val exit = channel.exitStatus
            if (exit == 0) return ShutdownResult.Accepted
            val errorText = runCatching {
                val buffer = ByteArray(4096)
                val n = if (stderr.available() > 0) stderr.read(buffer) else 0
                if (n > 0) String(buffer, 0, n, Charsets.UTF_8) else ""
            }.getOrDefault("")
            throw IOException(
                when {
                    errorText.contains("incorrect password", true) || errorText.contains("try again", true) ->
                        "sudo on the NAS rejected the password. The NAS was not shut down."
                    errorText.contains("not in the sudoers", true) || errorText.contains("not allowed", true) ->
                        "This NAS user is not allowed to use sudo. The NAS was not shut down."
                    // Without an exit code the NAS has hung up, which it does when it shuts down. (The text can be sudo's greeting.)
                    exit == -1 -> return ShutdownResult.ConnectionDropped
                    else -> "The shutdown command failed (exit $exit). ${errorText.trim().take(200)}"
                }
            )
        } finally {
            session.disconnect()
        }
    }

    /** Answers JSch's question "is this host key known?": only [expected] is. Keeps the key it saw in [seen]. */
    private class PinnedRepository(
        private val expected: String?,
        private val seen: AtomicReference<HostKeyInfo?>?
    ) : HostKeyRepository {
        override fun check(host: String?, key: ByteArray?): Int {
            if (key == null) return HostKeyRepository.CHANGED
            val info = HostKeyInfo(keyType(key), fingerprint(key))
            seen?.set(info)
            if (expected == null) return HostKeyRepository.NOT_INCLUDED
            return if (normalizeFingerprint(info.fingerprint) == expected) HostKeyRepository.OK else HostKeyRepository.CHANGED
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) {}
        override fun remove(host: String?, type: String?) {}
        override fun remove(host: String?, type: String?, key: ByteArray?) {}
        override fun getKnownHostsRepositoryID(): String = "nas-start-pinned"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    /** Gives the password to JSch, and to the NAS if it asks for it as a single hidden question. Nothing else is answered. */
    private class PasswordOnly(private val password: String) : UserInfo, UIKeyboardInteractive {
        private var given = false

        override fun getPassphrase(): String? = null
        override fun getPassword(): String = password
        override fun promptPassword(message: String?): Boolean = true // MaxAuthTries allows one try
        override fun promptPassphrase(message: String?): Boolean = false
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) {}
        override fun promptKeyboardInteractive(
            destination: String?, name: String?, instruction: String?,
            prompt: Array<out String>?, echo: BooleanArray?
        ): Array<String> {
            val questions = prompt ?: return emptyArray()
            if (questions.isEmpty()) return emptyArray() // a notice of the NAS, without a question
            val only = questions.singleOrNull()?.lowercase(Locale.ROOT).orEmpty()
            val hidden = echo?.singleOrNull() == false
            val other = listOf("new", "one-time", "one time", "otp", "code", "token").any { only.contains(it) }
            if (!hidden || !only.contains("password") || other) throw OtherQuestion(questions.joinToString(" ").trim().take(80))
            if (given) throw JSchException("Auth fail: asked for the password again") // it was wrong, and goes out once only
            given = true
            return arrayOf(password)
        }
    }

    companion object {
        /** The message of a login that was broken off with [breakOff]. */
        const val CANCELLED = "Cancelled. The shutdown command was not sent."

        /**
         * "192.168.1.20", "192.168.1.20:2222" or "[fd00::20]:2222" (an ssh:// prefix or user@ part is ignored).
         * Null for anything else, also for an address with a password in it: that does not belong there.
         */
        fun parseTarget(input: String): Pair<String, Int>? {
            var text = input.trim().removePrefix("ssh://").trimEnd('/')
            if (text.substringBeforeLast('@', "").contains(':')) return null
            text = text.substringAfterLast('@')
            var port = 22
            val bracket = text.lastIndexOf(']')
            val colon = text.lastIndexOf(':')
            // One colon, or one behind the brackets of an IPv6 address: a port follows.
            if (colon > 0 && (text.count { it == ':' } == 1 || (text.startsWith('[') && colon == bracket + 1))) {
                port = text.substring(colon + 1).toIntOrNull() ?: return null
                text = text.substring(0, colon)
            }
            if (text.startsWith('[') && text.endsWith(']')) text = text.substring(1, text.length - 1)
            if (port !in 1..65535 || text.isBlank() || text.any { it.isWhitespace() || it in "/[]" }) return null
            return text to port
        }

        /** A saved address as the settings page shows it: the address, and the port if it is not 22. */
        fun splitTarget(saved: String): Pair<String, String> {
            val (host, port) = parseTarget(saved) ?: return saved to ""
            return host to if (port == 22) "" else port.toString()
        }

        /** The way back from [splitTarget]. A [port] counts more than one that stands in the [address]. */
        fun joinTarget(address: String, port: String): String {
            if (port.isBlank()) return address.trim()
            val (host, _) = parseTarget(address) ?: return address.trim()
            return (if (':' in host) "[$host]" else host) + ":" + port.trim()
        }

        /** The address without the password that stands in "me:password@192.168.1.20"; up to 2026-12_01 such a text was saved. */
        fun withoutPassword(input: String): String =
            input.replace(Regex("^(\\s*(?:(?i:ssh)://)?+[^:]*):.*@"), "$1@") // "?+": the colon of "ssh://" is no part of a login

        /** The fingerprint of a host key, written as `ssh-keygen -lf` writes it. */
        fun fingerprint(keyBlob: ByteArray): String =
            "SHA256:" + Base64.getEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(keyBlob))

        /** Case matters in base64, so only the prefix, spaces and padding are normalised. */
        fun normalizeFingerprint(text: String): String =
            text.trim().removePrefix("SHA256:").removePrefix("sha256:").trimEnd('=').filterNot { it.isWhitespace() }

        /** The type of a host key: the key begins with the length of its type's name, then the name. */
        private fun keyType(blob: ByteArray): String = runCatching {
            val buf = ByteBuffer.wrap(blob)
            val len = buf.int
            String(blob, 4, len, Charsets.US_ASCII)
        }.getOrDefault("unknown")
    }
}
