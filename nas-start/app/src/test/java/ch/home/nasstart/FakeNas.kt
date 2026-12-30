/*
 * FakeNas.kt: a stand-in NAS for the tests of the app. It is never part of the
 * app.
 *
 * It is an SSH server on this computer (Apache MINA SSHD) that notes which
 * passwords and which command it is given. The command is not run: nothing on
 * this computer is shut down.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.keyboard.InteractiveChallenge
import org.apache.sshd.server.auth.keyboard.KeyboardInteractiveAuthenticator
import org.apache.sshd.server.auth.keyboard.UserAuthKeyboardInteractiveFactory
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.auth.password.UserAuthPasswordFactory
import org.apache.sshd.server.auth.pubkey.UserAuthPublicKeyFactory
import org.apache.sshd.server.command.AbstractCommandSupport
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.session.ServerSession
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The stand-in. [exitCode] and [errorText] are what the command answers. Like Debian's SSH server with its own
 * settings it offers a login with the password, but no questions and answers ("keyboard-interactive"). With a [question]
 * it offers only these, with [onlyKeys] neither of them. [hangsUpAt] "password" or "command" it ends the connection.
 */
class FakeNas(
    private val exitCode: Int = 0,
    private val errorText: String = "",
    private val question: String? = null,
    private val onlyKeys: Boolean = false,
    private val hangsUpAt: String? = null
) : AutoCloseable {
    val user = "tester"
    val password = "the right & one"

    /** Every password it was given, also the wrong ones, in this order. */
    val passwords = CopyOnWriteArrayList<String>()

    /** Every command it was asked to run. */
    val commands = CopyOnWriteArrayList<String>()

    /** What each of these commands got on its standard input. */
    val inputs = CopyOnWriteArrayList<String>()

    private val hostKey = SimpleGeneratorHostKeyProvider().apply {
        algorithm = KeyUtils.EC_ALGORITHM
        keySize = 256
    }
    private val server: SshServer = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        port = 0
        keyPairProvider = hostKey
        userAuthFactories = listOf(
            if (onlyKeys) UserAuthPublicKeyFactory.INSTANCE
            else if (question != null) UserAuthKeyboardInteractiveFactory.INSTANCE
            else UserAuthPasswordFactory.INSTANCE
        )
        passwordAuthenticator = PasswordAuthenticator { name, given, session ->
            if (hangsUpAt == "password") session.close(true)
            isRight(name, given)
        }
        keyboardInteractiveAuthenticator = object : KeyboardInteractiveAuthenticator {
            override fun generateChallenge(session: ServerSession, username: String, lang: String?, subMethods: String?) =
                InteractiveChallenge().apply {
                    interactionName = ""
                    interactionInstruction = ""
                    languageTag = ""
                    addPrompt(question.orEmpty(), false)
                }

            override fun authenticate(session: ServerSession, username: String, responses: List<String>): Boolean =
                isRight(username, responses.joinToString())
        }
        commandFactory = CommandFactory { _, line -> NotedCommand(line) }
        start()
    }

    val address: String = "127.0.0.1:${server.port}"

    /** The host key's fingerprint as ssh-keygen -lf writes it. */
    val fingerprint: String = KeyUtils.getFingerPrint(hostKey.loadKeys(null).first().public)

    override fun close() = server.stop(true)

    private fun isRight(name: String, given: String): Boolean {
        passwords += given
        return name == user && given == password
    }

    /** Notes the command and its input, and answers; it runs nothing. */
    private inner class NotedCommand(line: String) : AbstractCommandSupport(line, null) {
        override fun run() {
            commands += command
            inputs += inputStream.bufferedReader().readText()
            if (hangsUpAt == "command") {
                serverSession.close(true)
                return
            }
            errorStream.write(errorText.toByteArray())
            errorStream.flush()
            onExit(exitCode)
        }
    }
}
