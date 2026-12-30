/*
 * SecureVault.kt: encrypts and decrypts the secrets with a key that stays in
 * Android's Keystore and works only after a strong biometric, each time.
 *
 * The key's name, the algorithm and the layout of the encrypted text are fixed:
 * after an update the app must still read what an older version saved.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

package ch.home.nasstart

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the LUKS passphrase with an AES key held by Android Keystore.
 * Every encryption/decryption operation requires a fresh strong-biometric prompt.
 */
object SecureVault {
    private const val KEY_ALIAS = "nas-start-biometric-aes-v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12

    /** Why this phone cannot protect the secrets, or null if it can. */
    fun problem(context: Context): String? {
        val can = BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        if (can == BiometricManager.BIOMETRIC_SUCCESS) return null
        return "A registered strong biometric is required. Set up a strong biometric in Android Settings first."
    }

    /**
     * Encrypts [plaintext] after a biometric and hands over the text to store: base64 of one byte (the length of
     * the IV), the IV, and the ciphertext with its tag. [plaintext] is overwritten with zeros, whatever the result is.
     */
    fun encrypt(
        activity: FragmentActivity,
        plaintext: ByteArray,
        onSuccess: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val failed = { message: String ->
            plaintext.fill(0)
            onError(message)
        }
        problem(activity)?.let { return failed(it) }
        val cipher = try {
            newCipher(Cipher.ENCRYPT_MODE, null)
        } catch (e: Exception) {
            return failed("Could not prepare secure storage: ${safeMessage(e)}")
        }
        authenticate(
            activity = activity,
            cipher = cipher,
            title = "Protect NAS passwords",
            onAuthenticated = { authenticatedCipher ->
                try {
                    val encrypted = authenticatedCipher.doFinal(plaintext)
                    val iv = authenticatedCipher.iv
                    val packed = ByteBuffer.allocate(1 + iv.size + encrypted.size)
                        .put(iv.size.toByte())
                        .put(iv)
                        .put(encrypted)
                        .array()
                    plaintext.fill(0)
                    onSuccess(Base64.getEncoder().encodeToString(packed))
                } catch (e: Exception) {
                    failed("Could not encrypt the passphrase: ${safeMessage(e)}")
                }
            },
            onError = failed
        )
    }

    /** Asks for the biometric and hands over what [encrypt] was given. The receiver overwrites it after use. */
    fun decrypt(
        activity: FragmentActivity,
        encodedBlob: String,
        onSuccess: (ByteArray) -> Unit,
        onError: (String) -> Unit
    ) {
        val packed = try {
            Base64.getDecoder().decode(encodedBlob)
        } catch (_: Exception) {
            onError("The encrypted credential store is damaged. Re-enter your passphrase in Settings.")
            return
        }
        if (packed.isEmpty()) {
            onError("The encrypted credential store is empty. Re-enter your passphrase in Settings.")
            return
        }
        val ivLength = packed[0].toInt() and 0xff
        if (ivLength != IV_LENGTH || packed.size <= 1 + ivLength) {
            onError("The encrypted credential store is invalid. Re-enter your passphrase in Settings.")
            return
        }
        problem(activity)?.let { return onError(it) }
        val iv = packed.copyOfRange(1, 1 + ivLength)
        val ciphertext = packed.copyOfRange(1 + ivLength, packed.size)
        val cipher = try {
            newCipher(Cipher.DECRYPT_MODE, iv)
        } catch (e: Exception) {
            onError("Secure storage is unavailable. Your biometric enrollment may have changed; re-enter your passphrase. ${safeMessage(e)}")
            return
        }
        authenticate(
            activity = activity,
            cipher = cipher,
            title = "Unlock NAS passwords",
            onAuthenticated = { authenticatedCipher ->
                try {
                    onSuccess(authenticatedCipher.doFinal(ciphertext))
                } catch (e: Exception) {
                    onError("Could not unlock the stored passphrase. Re-enter them in Settings. ${safeMessage(e)}")
                } finally {
                    packed.fill(0)
                    ciphertext.fill(0)
                    iv.fill(0)
                }
            },
            onError = onError
        )
    }

    /** Shows Android's biometric prompt for this one use of the key. Only a strong biometric is accepted. */
    private fun authenticate(
        activity: FragmentActivity,
        cipher: Cipher,
        title: String,
        onAuthenticated: (Cipher) -> Unit,
        onError: (String) -> Unit
    ) {
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle("The LUKS passphrase is protected by this phone's biometric security")
            .setNegativeButtonText("Cancel")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authenticated = result.cryptoObject?.cipher
                    if (authenticated == null) {
                        onError("Biometric authentication did not unlock the encryption operation.")
                    } else {
                        onAuthenticated(authenticated)
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError("Biometric authentication cancelled or failed: $errString")
                }

                override fun onAuthenticationFailed() {
                    // The system prompt remains active and allows another biometric attempt.
                }
            }
        )
        prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
    }

    /** A cipher that waits for the biometric: with a new random IV to encrypt, with the stored [iv] to decrypt. */
    private fun newCipher(mode: Int, iv: ByteArray?): Cipher {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            val key = getOrCreateKey()
            if (mode == Cipher.ENCRYPT_MODE) {
                cipher.init(mode, key)
            } else {
                cipher.init(mode, key, GCMParameterSpec(128, requireNotNull(iv)))
            }
        } catch (e: GeneralSecurityException) {
            // Old data cannot be decrypted after biometric enrollment changes. On the next
            // save, discard the unusable key and create a new one for newly entered secrets.
            if (mode != Cipher.ENCRYPT_MODE || !isLost(e)) throw e
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            // Android 10 and 11 delete such a key and report an error all the same. If it is still there, the next line fails.
            runCatching { keyStore.deleteEntry(KEY_ALIAS) }
            cipher.init(mode, getOrCreateKey())
        }
        return cipher
    }

    /**
     * Has Android given up the key for good, because the screen lock or the biometrics have changed? Up to Android 11 the app
     * can learn it already when it asks for the key: on 10 and 11 from an error without a cause, on 9 from the words of the
     * cause. Any other error can pass, and then the key has to stay: without it nobody can read the saved passwords.
     */
    internal fun isLost(e: GeneralSecurityException): Boolean = e is KeyPermanentlyInvalidatedException ||
        (e is UnrecoverableKeyException && e.cause.let { it == null || it.message.orEmpty().startsWith("Key blob corrupted") })

    /** The key in Android's Keystore; the first use makes it. */
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(
                0,
                KeyProperties.AUTH_BIOMETRIC_STRONG
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    /** The kind of error, without its text. */
    private fun safeMessage(error: Exception): String =
        error.javaClass.simpleName.ifBlank { "secure storage error" }
}
