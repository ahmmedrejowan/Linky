package com.rejowan.linky.data.security

import android.os.Build
import android.content.pm.PackageManager
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import timber.log.Timber
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Manages encryption/decryption for the Vault feature.
 * Uses AES-256-GCM for data encryption and PBKDF2 for PIN-based key derivation.
 *
 * Storage strategy:
 * - PIN hash and salts are stored in regular SharedPreferences (hash is secure, salts are random)
 * - Vault link data is encrypted with PIN-derived keys using AES-GCM
 * - Reinstall detection uses app's first install time from PackageManager
 */
class VaultCryptoManager(private val context: Context) {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val VAULT_KEY_ALIAS = "linky_vault_secure_key"
        private const val PREFS_NAME = "linky_vault_secure_prefs"

        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_ENCRYPTION_SALT = "encryption_salt"
        private const val KEY_INSTALL_TIME = "install_time"
        private const val KEY_INSTALL_TIME_UNKNOWN = "install_time_unknown"
        private const val KEY_LOST_LINKS = "lost_links"
        private const val KEY_NEW_PIN_HASH = "new_pin_hash"
        private const val KEY_NEW_PIN_SALT = "new_pin_salt"
        private const val KEY_PROOF_ID = "new_pin_proof_id"
        private const val KEY_PROOF_IV = "new_pin_proof_iv"

        private const val AES_KEY_SIZE = 256
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH = 128
        private const val PBKDF2_ITERATIONS = 10000
        private const val SALT_LENGTH = 32
    }

    private val secureRandom = SecureRandom()

    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val keystoreKey: SecretKey? by lazy {
        getOrCreateKeystoreKey()
    }

    init {
        // Detect reinstall by checking first install time
        detectReinstall()
    }

    /**
     * Detect reinstall by comparing stored install time with actual first install time.
     * This is more reliable than keystore-based detection since PackageManager data
     * is always reset on uninstall.
     */
    private fun detectReinstall() {
        // Without an answer nothing can be told apart, so nothing is cleared or stored.
        val actualInstallTime = getFirstInstallTime() ?: return
        val storedInstallTime = prefs.getLong(KEY_INSTALL_TIME, 0L)
        val hasPinData = prefs.contains(KEY_PIN_HASH)

        Timber.d("detectReinstall: actualInstallTime=$actualInstallTime, storedInstallTime=$storedInstallTime, hasPinData=$hasPinData")

        when {
            storedInstallTime == 0L && hasPinData && !prefs.getBoolean(KEY_INSTALL_TIME_UNKNOWN, false) -> {
                // Edge case: PIN data exists but no install time (restored from backup or migration)
                Timber.w("PIN data exists without install time - clearing vault (likely restored backup)")
                prefs.edit { clear() }
                prefs.edit { putLong(KEY_INSTALL_TIME, actualInstallTime) }
            }
            storedInstallTime == 0L -> {
                // First run - store the install time
                Timber.d("First app run, storing install time: $actualInstallTime")
                prefs.edit { putLong(KEY_INSTALL_TIME, actualInstallTime) }
            }
            storedInstallTime != actualInstallTime -> {
                // Install time mismatch - this is a reinstall with restored prefs
                Timber.w("Reinstall detected (stored=$storedInstallTime, actual=$actualInstallTime), clearing vault")
                clearVault()
                // Store new install time
                prefs.edit { putLong(KEY_INSTALL_TIME, actualInstallTime) }
            }
            else -> {
                // Install time matches - normal launch
                Timber.d("Normal launch, install time matches")
            }
        }
    }

    /**
     * Get the first install time of the app from PackageManager.
     * This is reset when the app is uninstalled.
     */
    private fun getFirstInstallTime(): Long? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                ).firstInstallTime
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
            }.takeIf { it != 0L }
        } catch (e: Exception) {
            Timber.e(e, "Failed to get first install time")
            null
        }
    }

    /**
     * Get or create a key in AndroidKeyStore for additional encryption
     */
    private fun getOrCreateKeystoreKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)

            // Return existing key if available
            keyStore.getKey(VAULT_KEY_ALIAS, null)?.let {
                return it as SecretKey
            }

            // Create new key
            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE
            )

            val keySpec = KeyGenParameterSpec.Builder(
                VAULT_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(AES_KEY_SIZE)
                .build()

            keyGenerator.init(keySpec)
            keyGenerator.generateKey()
        } catch (e: Exception) {
            Timber.e(e, "Failed to get/create keystore key")
            null
        }
    }

    /**
     * Check if PIN is already set up
     */
    fun isPinSetup(): Boolean {
        val result = prefs.contains(KEY_PIN_HASH)
        Timber.d("isPinSetup() called, returning: $result")
        return result
    }

    /**
     * Setup a new PIN for the vault
     * @param pin The PIN to set (4-6 digits)
     * @param lost links this new PIN's key can never open, saved in the same step as the PIN
     * @return true if setup was successful
     */
    fun setupPin(pin: String, lost: Set<String> = emptySet()): Boolean {
        if (pin.length < 4 || pin.length > 6) return false

        val salt = generateSalt()
        val hash = hashPin(pin, salt)

        // The key is the PIN with this salt. A salt that is still there is kept, so that
        // links saved before can be brought back with the earlier PIN.
        val encryptionSalt = prefs.getString(KEY_ENCRYPTION_SALT, null)
            ?.let { Base64.decode(it, Base64.NO_WRAP) }
            ?: generateSalt()

        // A PIN saved while the install time is unknown must not look like a restored one later.
        val noInstallTime = !prefs.contains(KEY_INSTALL_TIME)
        val installTime = if (noInstallTime) getFirstInstallTime() else null

        prefs.edit(commit = true) {
            if (installTime != null) putLong(KEY_INSTALL_TIME, installTime)
            if (noInstallTime && installTime == null) putBoolean(KEY_INSTALL_TIME_UNKNOWN, true)
            if (lost.isNotEmpty()) putStringSet(KEY_LOST_LINKS, lostLinks() + lost)
            putString(KEY_PIN_HASH, hash)
                .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString(
                    KEY_ENCRYPTION_SALT,
                    Base64.encodeToString(encryptionSalt, Base64.NO_WRAP)
                )
        }

        return true
    }

    /**
     * Verify a PIN against the stored hash
     * @param pin The PIN to verify
     * @return true if PIN matches
     */
    fun verifyPin(pin: String): Boolean {
        val storedHash = prefs.getString(KEY_PIN_HASH, null) ?: return false
        val saltString = prefs.getString(KEY_PIN_SALT, null) ?: return false
        val salt = Base64.decode(saltString, Base64.NO_WRAP)

        val hash = hashPin(pin, salt)
        return hash == storedHash
    }

    /**
     * A new PIN is kept apart while the links are re-encrypted. The links are in the database
     * and the PIN check is here, so no transaction covers both: [proofIv] is what the link
     * [proofId] will have once the database has changed. If the app is stopped in between,
     * that tells which of the two PINs the links are under.
     */
    fun beginPinChange(newPin: String, proofId: String, proofIv: String): Boolean {
        val salt = generateSalt()
        return prefs.edit()
            .putString(KEY_NEW_PIN_HASH, hashPin(newPin, salt))
            .putString(KEY_NEW_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_PROOF_ID, proofId)
            .putString(KEY_PROOF_IV, proofIv)
            .commit()
    }

    /** The link and IV that show an unfinished PIN change has reached the database. */
    fun pendingPinChange(): Pair<String, String>? {
        val id = prefs.getString(KEY_PROOF_ID, null) ?: return null
        val iv = prefs.getString(KEY_PROOF_IV, null) ?: return null
        return id to iv
    }

    fun finishPinChange(): Boolean {
        val hash = prefs.getString(KEY_NEW_PIN_HASH, null) ?: return false
        val salt = prefs.getString(KEY_NEW_PIN_SALT, null) ?: return false
        return prefs.edit()
            .putString(KEY_PIN_HASH, hash)
            .putString(KEY_PIN_SALT, salt)
            .dropPendingPinChange()
            .commit()
    }

    fun abandonPinChange() {
        prefs.edit().dropPendingPinChange().commit()
    }

    private fun SharedPreferences.Editor.dropPendingPinChange() = this
        .remove(KEY_NEW_PIN_HASH)
        .remove(KEY_NEW_PIN_SALT)
        .remove(KEY_PROOF_ID)
        .remove(KEY_PROOF_IV)

    /** Sets the PIN where there is nothing to re-encrypt. */
    fun replacePin(newPin: String): Boolean {
        val salt = generateSalt()
        return prefs.edit()
            .putString(KEY_PIN_HASH, hashPin(newPin, salt))
            .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .commit()
    }

    /**
     * Derive an encryption key from the PIN
     * This key is used to encrypt/decrypt vault data
     * @param pin The PIN to derive key from
     * @return The derived SecretKey or null if derivation fails
     */
    fun deriveKeyFromPin(pin: String): SecretKey? {
        val saltString = prefs.getString(KEY_ENCRYPTION_SALT, null) ?: return null
        val salt = Base64.decode(saltString, Base64.NO_WRAP)

        return try {
            val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, AES_KEY_SIZE)
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val keyBytes = factory.generateSecret(spec).encoded
            SecretKeySpec(keyBytes, "AES")
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Encrypt data using AES-256-GCM
     * @param plaintext The data to encrypt
     * @param key The encryption key
     * @return EncryptedData containing ciphertext and IV, or null on failure
     */
    fun encrypt(plaintext: String, key: SecretKey): EncryptedData? {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = ByteArray(GCM_IV_LENGTH)
            secureRandom.nextBytes(iv)

            val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.ENCRYPT_MODE, key, spec)

            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))

            EncryptedData(
                ciphertext = Base64.encodeToString(ciphertext, Base64.NO_WRAP),
                iv = Base64.encodeToString(iv, Base64.NO_WRAP)
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Decrypt data using AES-256-GCM
     * @param encryptedData The encrypted data with IV
     * @param key The decryption key
     * @return The decrypted plaintext or null on failure
     */
    fun decrypt(encryptedData: EncryptedData, key: SecretKey): String? {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = Base64.decode(encryptedData.iv, Base64.NO_WRAP)
            val ciphertext = Base64.decode(encryptedData.ciphertext, Base64.NO_WRAP)

            val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.DECRYPT_MODE, key, spec)

            val plaintext = cipher.doFinal(ciphertext)
            String(plaintext, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Clear all vault data (PIN, salts, etc.)
     * WARNING: This will make all encrypted vault links unrecoverable
     */
    fun clearVault() {
        val installTime = prefs.getLong(KEY_INSTALL_TIME, 0L)
        prefs.edit { clear() }
        // Restore install time after clear so we don't trigger reinstall detection again
        if (installTime != 0L) {
            prefs.edit { putLong(KEY_INSTALL_TIME, installTime) }
        }
    }

    fun hasEncryptionSalt(): Boolean = prefs.contains(KEY_ENCRYPTION_SALT)

    fun forgetLostLinks() {
        prefs.edit().remove(KEY_LOST_LINKS).commit()
    }

    /** Links saved under a key this phone does not have any more. They are kept. */
    fun lostLinks(): Set<String> = prefs.getStringSet(KEY_LOST_LINKS, emptySet()).orEmpty().toSet()

    /**
     * Generate a random salt
     */
    private fun generateSalt(): ByteArray {
        val salt = ByteArray(SALT_LENGTH)
        secureRandom.nextBytes(salt)
        return salt
    }

    /**
     * Hash a PIN using PBKDF2
     */
    private fun hashPin(pin: String, salt: ByteArray): String {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val hash = factory.generateSecret(spec).encoded
        return Base64.encodeToString(hash, Base64.NO_WRAP)
    }
}

/**
 * Container for encrypted data
 */
data class EncryptedData(
    val ciphertext: String,
    val iv: String
)
