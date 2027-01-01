/*
 * AppUpdate.kt: a new version of the app itself, only after a tap in About: what
 * GitHub has published (ReleasePage), and handing the file to Android's own
 * installer (UpdateInstaller, InstallAnswer).
 *
 * These are the app's only connections beside PiKVM and the NAS. They know
 * nothing of the settings and the passwords. Android asks the user before it
 * installs, and takes an update only if the key of the installed app signed it.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** A published version of the app that is newer than this one: its number, and the size and SHA-256 of its APK. */
data class NewVersion(val version: String, val size: Long, val sha256: String) {
    /** The size for the user, in whole megabytes. */
    val megabytes: Long get() = maxOf(1L, (size + 500_000L) / 1_000_000L)
}

/** The app's releases on GitHub. [latest] is the address that names the newest one, [files] the one its files are below. */
class ReleasePage(
    private val latest: String = "https://api.github.com/repos/swiss-hoppy/Android-App-For-PiKVM/releases/latest",
    private val files: String = "https://github.com/swiss-hoppy/Android-App-For-PiKVM/releases/download",
    client: OkHttpClient = OkHttpClient()
) {
    // GitHub sends the download on to another of its addresses, but never to one without TLS.
    private val client = client.newBuilder()
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // The request that runs now.
    @Volatile private var call: Call? = null

    /** Cancel: ends the request that runs now. */
    fun breakOff() {
        call?.cancel()
    }

    /** The newest published version, or null if [installed] (the name of the version on this phone) is as new. */
    fun newest(installed: String): NewVersion? {
        val text = get(latest, seconds = 40) { body ->
            if (body.source().request(LONGEST_ANSWER + 1)) throw IOException("GitHub's answer is longer than it should be.")
            body.string()
        }
        val release = try {
            JSONObject(text)
        } catch (_: JSONException) {
            throw IOException("GitHub's answer is not one that the app understands.")
        }
        val version = Regex("v(\\d{4}-\\d{2}_\\d{2})").matchEntire(release.optString("tag_name"))?.groupValues?.get(1)
            ?: throw IOException("GitHub names no version that the app understands.")
        // Year, month and number have a fixed length, so the later version is also the greater text. A debug build has more behind it.
        if (version <= installed.take(version.length)) return null
        val assets = release.optJSONArray("assets")
        val apk = (0 until (assets?.length() ?: 0)).mapNotNull { assets?.optJSONObject(it) }.find { it.optString("name") == fileName(version) }
        val size = apk?.optLong("size") ?: 0L
        val sha256 = Regex("sha256:([0-9a-f]{64})").matchEntire(apk?.optString("digest").orEmpty())?.groupValues?.get(1)
        if (sha256 == null || size !in 1..LARGEST_APK) {
            throw IOException("Version $version is there, but its file cannot be checked. Install it from the page on GitHub.")
        }
        return NewVersion(version, size, sha256)
    }

    /** Writes the APK of [wanted] into [target] and stops with a message unless it is exactly that file. [progress] gets the percent. */
    fun download(wanted: NewVersion, target: OutputStream, progress: (Int) -> Unit) {
        get("$files/v${wanted.version}/${fileName(wanted.version)}", seconds = 20 * 60) { body ->
            val sum = MessageDigest.getInstance("SHA-256")
            val piece = ByteArray(64 * 1024)
            val stream = body.byteStream()
            var come = 0L
            var told = -1
            while (true) {
                val n = try {
                    stream.read(piece)
                } catch (e: IOException) {
                    throw IOException("The connection broke off during the download. Nothing was installed. Try again.", e)
                }
                if (n < 0) break
                come += n
                if (come > wanted.size) throw IOException(WRONG_FILE)
                sum.update(piece, 0, n)
                target.write(piece, 0, n)
                val percent = (come * 100 / wanted.size).toInt()
                if (percent != told) progress(percent)
                told = percent
            }
            if (come != wanted.size || sum.digest().joinToString("") { "%02x".format(it) } != wanted.sha256) throw IOException(WRONG_FILE)
        }
    }

    /** One request without anything about the user or the phone. [seconds] is the limit for all of it. */
    private fun <T> get(address: String, seconds: Long, read: (ResponseBody) -> T): T {
        val request = Request.Builder().url(address).header("User-Agent", "NAS-Start").build()
        val now = client.newBuilder().callTimeout(seconds, TimeUnit.SECONDS).build().newCall(request)
        call = now
        val response = try {
            now.execute()
        } catch (e: IOException) {
            throw IOException("GitHub cannot be reached. Is the phone connected to the Internet? With some VPNs only your home network can be reached. (${textOf(e)})", e)
        }
        response.use {
            val body = it.body
            if (it.code == 403 || it.code == 429) throw IOException("GitHub takes no more questions from your Internet address for now. Try again in an hour.")
            if (!it.isSuccessful || body == null) throw IOException("GitHub answered with the status ${it.code}. Try again later, or open the page on GitHub.")
            return read(body)
        }
    }

    private companion object {
        /** The longest description of a release that the app reads, in bytes. */
        const val LONGEST_ANSWER = 1_000_000L

        /** No APK of this app is larger, in bytes. */
        const val LARGEST_APK = 200_000_000L

        const val WRONG_FILE = "The file that came is not the one that GitHub has named. Nothing was installed. Try again."

        /** The name of the APK in a release. Installed apps look for it, so it never changes. */
        fun fileName(version: String) = "NASStart-$version.apk"
    }
}

/** Hands a new version to Android's own installer. */
class UpdateInstaller(private val context: Context) {
    /** Has the user allowed this app to install apps? */
    fun allowed(): Boolean = context.packageManager.canRequestPackageInstalls()

    /**
     * Downloads [wanted] from [page] into Android's installer. Returns Android's question whether it may be installed,
     * for a page to open. Nothing is installed before the user has agreed there.
     */
    fun prepare(wanted: NewVersion, page: ReleasePage, progress: (Int) -> Unit): Intent {
        val installer = context.packageManager.packageInstaller
        // What an earlier try has left behind.
        for (old in installer.mySessions) runCatching { installer.abandonSession(old.sessionId) }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(wanted.size)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("NASStart.apk", 0, wanted.size).use { file ->
                    page.download(wanted, file, progress)
                    session.fsync(file)
                }
                val question = InstallAnswer.expect(id)
                // Android writes its answer into this intent, so it has to stay changeable. It names the one receiver of this app.
                val changeable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val answer = Intent(context, InstallAnswer::class.java)
                session.commit(PendingIntent.getBroadcast(context, id, answer, PendingIntent.FLAG_UPDATE_CURRENT or changeable).intentSender)
                return question.get(60, TimeUnit.SECONDS)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw when (e) {
                is ExecutionException -> IOException(textOf(e.cause ?: e), e)
                is TimeoutException -> IOException("Android's installer did not answer within a minute.", e)
                else -> e
            }
        }
    }
}

/** What Android's installer says about the new version: first its question for the user, later how it ended. */
class InstallAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != session) return // an earlier try
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_SUCCESS) return // Android has ended this app already, or is about to
        val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && question != null) {
            first.complete(question)
            return
        }
        val message = notInstalled(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        // Before its question the download still waits for this; after it nobody does.
        if (!first.completeExceptionally(IOException(message))) onEnd(message)
    }

    companion object {
        @Volatile private var session = -1
        @Volatile private var first = CompletableFuture<Intent>()

        /** Gets the message if nothing came of an installation after Android's question. On the main thread. */
        @Volatile var onEnd: (String) -> Unit = {}

        /**
         * The message if nothing was installed. Android has one status for the user's Cancel and for a refusal of its own,
         * for example after a security check: only what it [says] tells them apart ("User rejected permissions").
         */
        fun notInstalled(status: Int, says: String?): String =
            if (status == PackageInstaller.STATUS_FAILURE_ABORTED && (says == null || "User rejected" in says)) "The new version was not installed. The app is unchanged."
            else "Android did not install the new version. The app is unchanged. Android says: ${says ?: "status $status"}"

        /** From now on the answers to the session [id] count. The first one is Android's question, or the reason why there is none. */
        fun expect(id: Int): CompletableFuture<Intent> = CompletableFuture<Intent>().also {
            first = it
            session = id
        }
    }
}
