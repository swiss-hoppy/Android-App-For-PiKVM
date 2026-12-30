/*
 * AppConfig.kt: the settings, the secrets as they are packed for encryption,
 * and AppStore, which keeps both in the app's private storage on the phone.
 *
 * The names in that storage and in the packed secrets are fixed, and so is what
 * they mean: after an update the app must still read what an older version
 * saved.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import android.content.Context
import org.json.JSONObject
import java.io.IOException

/** Non-secret connection and detection settings. */
data class AppConfig(
    val baseUrl: String,
    val certificateSha256: String,
    val extraPromptMarker: String,
    /** Optional: SSH address of the NAS itself, e.g. 192.168.1.20 or 192.168.1.20:2222. */
    val nasSshTarget: String = "",
    val nasSshUser: String = "",
    val nasSshHostKey: String = "",
    /** Optional: the user name for PiKVM's login. Empty: the app uses PiKVM without a login. */
    val pikvmUser: String = ""
) {
    val shutdownConfigured: Boolean
        get() = nasSshTarget.isNotBlank() && nasSshUser.isNotBlank() && nasSshHostKey.isNotBlank()

    /** Hex digits only. A letter O is read as zero, since fingerprints never contain the letter O. */
    fun normalizedPin(): String = certificateSha256
        .map { if (it == 'O' || it == 'o') '0' else it }
        .filter { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
        .joinToString("")
        .lowercase()

    /** Null if these settings can be saved, otherwise the message about the first mistake. */
    fun validate(): String? {
        if (normalizeBaseUrl(baseUrl) == null) {
            return "PiKVM address: enter something like https://192.168.1.50 (http:// is not allowed)."
        }
        val count = normalizedPin().length
        if (count != 64) {
            return "Certificate fingerprint: found $count of the 64 hex characters (0-9, A-F) it needs. Tap \"Read from PiKVM\" to fill it in automatically."
        }
        // The same names that PiKVM accepts (kvmd/validators/auth.py).
        if (pikvmUser.isNotEmpty() && !Regex("[a-z_]([a-z0-9@._-]{0,126}[a-z0-9_-])?").matches(pikvmUser)) {
            return "PiKVM user name: small letters, digits and . _ - @ only, for example admin. Leave it empty if PiKVM asks for no login."
        }
        val anySsh = nasSshTarget.isNotBlank() || nasSshUser.isNotBlank() || nasSshHostKey.isNotBlank()
        if (anySsh) {
            if (NasSsh.withoutPassword(nasSshTarget) != nasSshTarget) {
                return "NAS address for shutdown: leave the password out of it. It has a field of its own at the end of this page."
            }
            if (NasSsh.parseTarget(nasSshTarget) == null) return "NAS address for shutdown: enter something like 192.168.1.20. The SSH port is a number from 1 to 65535, or empty for 22."
            if (nasSshUser.isBlank() || nasSshUser.any { it.isWhitespace() }) return "NAS username for shutdown: enter your Linux login name on the NAS."
            if (NasSsh.normalizeFingerprint(nasSshHostKey).length != 43) {
                return "NAS SSH host key: tap \"Read from NAS\" to fill it in (it looks like SHA256: followed by 43 characters)."
            }
        }
        return null
    }

    companion object {
        /** Accepts "192.168.1.50", "https://192.168.1.50/" or "https://host/kvm/" and returns "https://host[:port]". */
        fun normalizeBaseUrl(input: String): String? {
            var text = input.trim()
            if (text.isEmpty()) return null
            if (!text.contains("://")) {
                // "https:/192.168.1.50": a slash is missing, and "https" would become the name of the host.
                if (Regex("https?:", RegexOption.IGNORE_CASE).matchesAt(text, 0)) return null
                text = "https://$text"
            }
            val parsed = runCatching { java.net.URL(text) }.getOrNull() ?: return null
            if (!parsed.protocol.equals("https", ignoreCase = true)) return null
            if (parsed.host.isNullOrBlank() || parsed.userInfo != null) return null
            if (parsed.port != -1 && parsed.port !in 1..65535) return null
            val port = if (parsed.port == -1 || parsed.port == 443) "" else ":${parsed.port}"
            return "https://${parsed.host}$port"
        }
    }
}

/** The secrets: the LUKS passphrase, the password for Stop NAS and the one for PiKVM's login. */
data class PiKvmSecrets(
    val luksPassphrase: String,
    /** NAS login password for SSH shutdown; empty means "same as the LUKS passphrase". */
    val nasPassword: String = "",
    /** The password that belongs to [AppConfig.pikvmUser]; empty without a login. */
    val pikvmPassword: String = ""
) {
    val effectiveNasPassword: String get() = nasPassword.ifEmpty { luksPassphrase }

    /**
     * Null if these secrets can be saved, otherwise the message about the first mistake. [pikvmUser] is the user name that
     * is saved with them. The message never holds a part of a secret.
     */
    fun validate(pikvmUser: String): String? = when {
        luksPassphrase.isEmpty() -> "Enter the LUKS passphrase."
        luksPassphrase.any { it !in ' '..'~' } ->
            "LUKS passphrase: it has a character that PiKVM cannot type, because a US keyboard does not have it: an umlaut, an accent, a euro sign, a line break or the like. PiKVM would leave it out and submit a wrong passphrase. The manual says what to do about it (\"First-time setup\")."
        luksPassphrase.length > LONGEST_PASSPHRASE -> "LUKS passphrase: PiKVM types $LONGEST_PASSPHRASE characters at most."
        nasPassword.any { it.isISOControl() } -> "NAS login password: it has a line break or another character that cannot be typed at a login."
        pikvmUser.isEmpty() && pikvmPassword.isNotEmpty() -> "PiKVM user name: enter it too, or leave the PiKVM password empty."
        pikvmUser.isNotEmpty() && pikvmPassword.isEmpty() -> "PiKVM password: enter the password of the user \"$pikvmUser\", or leave the user name empty."
        pikvmPassword.any { it !in ' '..'~' } || pikvmPassword != pikvmPassword.trim() || pikvmPassword.length > 512 ->
            "PiKVM password: PiKVM takes only letters without accents, digits and the signs of a US keyboard, and no blank at the beginning or the end."
        else -> null
    }

    /** The text that [SecureVault] encrypts. The names in it are fixed (see the top of this file). */
    fun encode(): ByteArray = JSONObject()
        .put("luksPassphrase", luksPassphrase)
        .put("nasPassword", nasPassword)
        .put("pikvmPassword", pikvmPassword)
        .toString()
        .toByteArray(Charsets.UTF_8)

    companion object {
        /** PiKVM cuts off a longer text (kvmd/apps/kvmd/api/hid.py, "limit"). */
        private const val LONGEST_PASSPHRASE = 1024

        /** Other forms of characters that PiKVM types as ' " and - by itself (kvmd/keyboard/printer.py), and the Tab key. */
        private const val TYPED_AS_OTHERS = "\u201a\u2018\u2019\u201e\u201c\u201d\u2013\t"

        /**
         * Can PiKVM type this passphrase completely? [validate] is stricter, but a passphrase that an older version has
         * saved, and that has worked until now, goes on working.
         */
        fun canBeTyped(passphrase: String): Boolean =
            passphrase.length in 1..LONGEST_PASSPHRASE && passphrase.all { it in ' '..'~' || it in TYPED_AS_OTHERS }

        /**
         * The way back from [encode]. A password that an older version did not know counts as empty. A line break at the
         * end was pasted along and saved by an older version; it belongs to no password.
         */
        fun decode(bytes: ByteArray): PiKvmSecrets {
            val obj = JSONObject(String(bytes, Charsets.UTF_8))
            return PiKvmSecrets(
                luksPassphrase = obj.getString("luksPassphrase").trimEnd('\r', '\n'),
                nasPassword = obj.optString("nasPassword", "").trimEnd('\r', '\n'),
                pikvmPassword = obj.optString("pikvmPassword", "")
            )
        }
    }
}

/** The app's private storage: the settings as they are, the secrets only as the encrypted text of [SecureVault]. */
object AppStore {
    private const val PREFS = "nas_start_settings"
    private const val KEY_URL = "pikvm_url"
    private const val KEY_PIN = "pikvm_cert_sha256"
    private const val KEY_MARKER = "prompt_marker"
    private const val KEY_SECRET_BLOB = "encrypted_secrets"
    private const val KEY_SSH_TARGET = "nas_ssh_target"
    private const val KEY_SSH_USER = "nas_ssh_user"
    private const val KEY_SSH_HOSTKEY = "nas_ssh_hostkey"
    private const val KEY_PIKVM_USER = "pikvm_user"

    /** The storage for the settings and the encrypted secrets; the key for them is in Android's Keystore. */
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Saves the settings, the address and the fingerprint in their normal form, together with the text that
     * [SecureVault.encrypt] returned: either all of it or nothing. That takes a moment: not for the main thread.
     */
    fun save(context: Context, config: AppConfig, blob: String) {
        val written = prefs(context).edit()
            .putString(KEY_URL, AppConfig.normalizeBaseUrl(config.baseUrl) ?: config.baseUrl.trim())
            .putString(KEY_PIN, config.normalizedPin())
            .putString(KEY_MARKER, config.extraPromptMarker.trim())
            .putString(KEY_SSH_TARGET, config.nasSshTarget.trim())
            .putString(KEY_SSH_USER, config.nasSshUser.trim())
            .putString(KEY_SSH_HOSTKEY, config.nasSshHostKey.trim())
            .putString(KEY_PIKVM_USER, config.pikvmUser.trim())
            .putString(KEY_SECRET_BLOB, blob)
            .commit()
        // Android keeps the new values in its memory all the same.
        if (!written) throw IOException("Android could not write them to the phone's storage. Is it full? The app uses them only until it is closed: make room, then save again.")
    }

    /**
     * The saved settings, or null if nothing was saved yet. Up to 2026-12_01 the app saved the NAS's address as it was
     * typed, also with a password in it: that is deleted here.
     */
    fun loadConfig(context: Context): AppConfig? {
        val p = prefs(context)
        val url = p.getString(KEY_URL, null) ?: return null
        val pin = p.getString(KEY_PIN, null) ?: return null
        val savedTarget = p.getString(KEY_SSH_TARGET, "") ?: ""
        val target = NasSsh.withoutPassword(savedTarget)
        if (target != savedTarget) p.edit().putString(KEY_SSH_TARGET, target).apply()
        return AppConfig(
            url, pin, p.getString(KEY_MARKER, "") ?: "",
            nasSshTarget = target,
            nasSshUser = p.getString(KEY_SSH_USER, "") ?: "",
            nasSshHostKey = p.getString(KEY_SSH_HOSTKEY, "") ?: "",
            pikvmUser = p.getString(KEY_PIKVM_USER, "") ?: ""
        )
    }

    /** The text for [SecureVault.decrypt], or null if nothing was saved yet. */
    fun encryptedSecrets(context: Context): String? = prefs(context).getString(KEY_SECRET_BLOB, null)

    /** Are there settings and encrypted secrets? Without them the app opens its settings page. */
    fun isConfigured(context: Context): Boolean = loadConfig(context) != null && encryptedSecrets(context) != null

    /** Deletes the settings and the encrypted secrets; the key in the Keystore stays. Nothing calls this. */
    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
