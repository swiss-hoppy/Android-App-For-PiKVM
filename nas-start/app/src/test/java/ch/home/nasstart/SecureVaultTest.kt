/*
 * SecureVaultTest.kt: when the app gives up its key in Android's Keystore. The
 * encryption itself needs a phone.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException

/** The errors are those of Android's source code, versions 9 to 11. */
class SecureVaultTest {
    /** Without its key nobody can read the saved passwords. */
    @Test
    fun onlyAKeyThatIsLostIsReplaced() {
        assertTrue("Android 10 and 11", SecureVault.isLost(UnrecoverableKeyException("User changed or deleted their auth credentials")))
        assertTrue("Android 9", SecureVault.isLost(noKey("Key blob corrupted")))
        for (passing in listOf("System error", "Keystore not initialized", "User authentication required", null)) {
            assertFalse("$passing", SecureVault.isLost(noKey(passing)))
        }
        assertFalse(SecureVault.isLost(InvalidKeyException("Keystore operation failed")))
    }

    /** What Android says when the app asks for its key and gets none, with Android's [reason]. */
    private fun noKey(reason: String?) =
        UnrecoverableKeyException("Failed to obtain information about key").apply { initCause(KeyStoreException(reason)) }
}
