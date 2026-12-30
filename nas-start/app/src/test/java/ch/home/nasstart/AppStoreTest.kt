/*
 * AppStoreTest.kt: the names under which the app stores its settings on the phone
 * are fixed: after an update the app must read what an older version has saved.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AppStoreTest {
    private val phone = FakePhone()
    private val settings = phone.storage("nas_start_settings")

    /** What version 1.4.0 has stored after "Save securely". */
    private val stored = mapOf(
        "pikvm_url" to "https://192.168.1.50",
        "pikvm_cert_sha256" to "0123456789abcdef".repeat(4),
        "prompt_marker" to "cryptroot",
        "nas_ssh_target" to "192.168.1.20:2222",
        "nas_ssh_user" to "somebody",
        "nas_ssh_hostkey" to "SHA256:" + "A".repeat(43),
        "encrypted_secrets" to "DAAAAAAAAAAAAAAAAAAA"
    )

    /** What later versions store besides, with its default. [stored] never changes. */
    private val addedLater = mapOf("pikvm_user" to "")

    private val config = AppConfig(
        baseUrl = "https://192.168.1.50",
        certificateSha256 = "0123456789abcdef".repeat(4),
        extraPromptMarker = "cryptroot",
        nasSshTarget = "192.168.1.20:2222",
        nasSshUser = "somebody",
        nasSshHostKey = "SHA256:" + "A".repeat(43)
    )

    @Test
    fun theSettingsOfAnOlderVersionCanBeRead() {
        settings.values.putAll(stored)
        assertEquals(config, AppStore.loadConfig(phone))
        assertEquals("DAAAAAAAAAAAAAAAAAAA", AppStore.encryptedSecrets(phone))
        assertTrue(AppStore.isConfigured(phone))
    }

    @Test
    fun theSettingsAreStoredUnderTheSameNames() {
        AppStore.save(phone, config.copy(baseUrl = " 192.168.1.50/ ", certificateSha256 = config.certificateSha256.uppercase()), "DAAAAAAAAAAAAAAAAAAA")
        assertEquals("these names, and nothing else in the clear", stored + addedLater, settings.values)
        assertEquals("nothing is stored elsewhere", setOf("nas_start_settings"), phone.names)
    }

    /** Without this error the app would say that it has saved them. */
    @Test
    fun aPhoneThatCannotStoreTheSettingsSaysSo() {
        settings.full = true
        val error = assertThrows(IOException::class.java) { AppStore.save(phone, config, "DAAAAAAAAAAAAAAAAAAA") }
        assertTrue(error.message, "The app uses them only until it is closed" in error.message.orEmpty())
        assertEquals("one write, so nothing is stored in part", 1, settings.commits)
        assertTrue("until then it uses all of them", AppStore.isConfigured(phone))
    }

    /** "Stop NAS" came later: the settings of a version without it are complete. */
    @Test
    fun settingsWithoutStopNasCanBeRead() {
        settings.values.putAll(stored.filterKeys { !it.startsWith("nas_ssh_") })
        assertEquals(config.copy(nasSshTarget = "", nasSshUser = "", nasSshHostKey = ""), AppStore.loadConfig(phone))
        assertTrue(AppStore.isConfigured(phone))
    }

    /** Up to 2026-12_01 the address was saved as it was typed. */
    @Test
    fun aPasswordInTheSavedAddressIsDeleted() {
        settings.values.putAll(stored + ("nas_ssh_target" to "me:secret@192.168.1.20:2222"))
        assertEquals("me@192.168.1.20:2222", AppStore.loadConfig(phone)?.nasSshTarget)
        assertEquals("me@192.168.1.20:2222", settings.values["nas_ssh_target"])
    }

    @Test
    fun withoutSettingsOrSecretsTheAppIsNotSetUp() {
        assertNull(AppStore.loadConfig(phone))
        assertFalse(AppStore.isConfigured(phone))
        settings.values.putAll(stored - "encrypted_secrets")
        assertFalse(AppStore.isConfigured(phone))
    }
}

/** A stand-in for the phone: its private storage is kept in memory. */
private class FakePhone : ContextWrapper(null) {
    private val storages = mutableMapOf<String, FakeStorage>()

    val names: Set<String> get() = storages.keys

    fun storage(name: String) = storages.getOrPut(name) { FakeStorage() }

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        assertEquals("the storage is private", Context.MODE_PRIVATE, mode)
        return storage(name)
    }
}

/**
 * One storage: texts under their names. The app stores nothing else. As on Android, a change counts only after apply() or
 * commit(); on a phone that is [full] it counts too, until the app is closed, and only commit() says so.
 */
private class FakeStorage : SharedPreferences, SharedPreferences.Editor {
    val values = mutableMapOf<String, String>()
    var full = false
    var commits = 0
    private val changes = mutableMapOf<String, String>()

    override fun getString(key: String, defValue: String?): String? = values[key] ?: defValue
    override fun contains(key: String): Boolean = key in values
    override fun getAll(): MutableMap<String, *> = values
    override fun edit(): SharedPreferences.Editor = also { changes.clear() }

    override fun putString(key: String, value: String?): SharedPreferences.Editor {
        changes[key] = requireNotNull(value)
        return this
    }

    override fun apply() = values.putAll(changes)
    override fun commit(): Boolean = !full.also { apply(); commits++ }

    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = unexpected()
    override fun getInt(key: String, defValue: Int): Int = unexpected()
    override fun getLong(key: String, defValue: Long): Long = unexpected()
    override fun getFloat(key: String, defValue: Float): Float = unexpected()
    override fun getBoolean(key: String, defValue: Boolean): Boolean = unexpected()
    override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = unexpected()
    override fun putInt(key: String, value: Int): SharedPreferences.Editor = unexpected()
    override fun putLong(key: String, value: Long): SharedPreferences.Editor = unexpected()
    override fun putFloat(key: String, value: Float): SharedPreferences.Editor = unexpected()
    override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = unexpected()
    override fun remove(key: String): SharedPreferences.Editor = unexpected()
    override fun clear(): SharedPreferences.Editor = unexpected()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener): Unit = unexpected()
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener): Unit = unexpected()

    private fun unexpected(): Nothing = throw UnsupportedOperationException("the app stores only texts")
}
