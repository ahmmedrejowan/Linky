package com.rejowan.linky.data.repository

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import com.rejowan.linky.data.local.database.entity.VaultLinkEntity
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import javax.crypto.SecretKey
import com.rejowan.linky.data.security.EncryptedData
import android.content.Context
import com.rejowan.linky.data.local.database.dao.PendingVaultLinkDao
import com.rejowan.linky.data.local.database.dao.VaultLinkDao
import com.rejowan.linky.data.local.database.entity.PendingVaultLinkEntity
import com.rejowan.linky.data.mapper.VaultLinkMapper
import com.rejowan.linky.data.security.AutoLockTimeout
import com.rejowan.linky.data.security.VaultCryptoManager
import com.rejowan.linky.data.security.VaultSessionManager
import com.rejowan.linky.domain.model.Link
import com.rejowan.linky.domain.model.VaultLink
import com.rejowan.linky.domain.repository.VaultRepository
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Implementation of VaultRepository.
 * Handles encryption/decryption transparently.
 */
class VaultRepositoryImpl(
    private val context: Context,
    private val vaultLinkDao: VaultLinkDao,
    private val pendingVaultLinkDao: PendingVaultLinkDao,
    private val cryptoManager: VaultCryptoManager,
    private val sessionManager: VaultSessionManager
) : VaultRepository {

    companion object {
        private const val PREFS_NAME = "vault_settings"
        private const val KEY_AUTO_LOCK_TIMEOUT = "auto_lock_timeout"
    }

    private val pinMutex = Mutex()

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    init {
        sessionManager.autoLockTimeoutMs = getAutoLockTimeout().timeoutMs

        // Nothing is deleted here. A PIN that cannot be found, after a move to another
        // phone or with unreadable settings, is no reason to remove the links.
        @OptIn(DelicateCoroutinesApi::class)
        GlobalScope.launch(Dispatchers.IO) {
            settlePinChange()
        }
    }

    // ============ PIN Management ============

    override fun isPinSetup(): Boolean {
        return cryptoManager.isPinSetup()
    }

    override suspend fun setupPin(pin: String): Result<Unit> = withContext(Dispatchers.Default) {
        pinMutex.withLock {
            val existing = vaultLinkDao.getAllVaultLinks().first().map { it.id }.toSet()
            val lost = if (cryptoManager.hasEncryptionSalt()) emptySet() else existing
            if (cryptoManager.setupPin(pin, lost)) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalArgumentException("PIN must be 4-6 digits"))
            }
        }
    }

    override suspend fun verifyPin(pin: String): Boolean = withContext(Dispatchers.Default) {
        settlePinChange()
        cryptoManager.verifyPin(pin)
    }

    // Not cancellable, like the recovery below: leaving the screen must not stop a change of key half way
    override suspend fun changePin(oldPin: String, newPin: String): Result<Unit> = withContext(Dispatchers.Default + NonCancellable) {
        settlePinChange()
        if (!cryptoManager.verifyPin(oldPin) || newPin.length !in 4..6) {
            return@withContext Result.failure(IllegalArgumentException("Invalid current PIN or new PIN format"))
        }
        val wasOpen = sessionManager.isUnlocked.value
        // Noted here: after a failed save the preferences in memory look as if it had worked
        var linksMoved = false
        try {
            pinMutex.withLock {
                try {
                    reEncrypt(oldPin, newPin) { linksMoved = true }
                    // Before anything else is written: an open vault goes on with the new key
                    if (sessionManager.isUnlocked.value) sessionManager.unlock(newPin)
                } catch (e: Exception) {
                    // Nothing more may be saved under the old key
                    if (linksMoved) sessionManager.lock()
                    throw e
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Timber.e(e, "PIN change stopped part way")
            val settled = settlePinChange()
            when {
                !linksMoved -> Result.failure(IllegalStateException("The PIN was not changed"))
                settled == Settled.FINISHED -> {
                    if (wasOpen) sessionManager.unlock(newPin)
                    Result.success(Unit)
                }
                else -> Result.failure(
                    IllegalStateException(
                        "Your links are already under the new PIN, but saving it failed. " +
                            "Restart the app and unlock with the new PIN."
                    )
                )
            }
        }
    }

    private suspend fun reEncrypt(oldPin: String, newPin: String, onLinksMoved: () -> Unit) {
        val oldKey = checkNotNull(cryptoManager.deriveKeyFromPin(oldPin))
        val newKey = checkNotNull(cryptoManager.deriveKeyFromPin(newPin))
        // A link the old PIN cannot read is left exactly as it is.
        val moved = vaultLinkDao.getAllVaultLinks().first().mapNotNull { link ->
            move(link, oldKey, newKey)
        }
        if (moved.isEmpty()) {
            check(cryptoManager.replacePin(newPin))
            return
        }
        check(cryptoManager.beginPinChange(newPin, moved.first().id, moved.first().iv))
        vaultLinkDao.updateVaultLinks(moved)
        onLinksMoved()
        check(cryptoManager.finishPinChange())
    }

    // The same link under another key, or null if [from] is not its key.
    private fun move(link: VaultLinkEntity, from: SecretKey, to: SecretKey): VaultLinkEntity? {
        val plain = cryptoManager.decrypt(EncryptedData(link.encryptedData, link.iv), from) ?: return null
        val sealed = checkNotNull(cryptoManager.encrypt(plain, to))
        return link.copy(encryptedData = sealed.ciphertext, iv = sealed.iv)
    }

    /** Finishes or undoes a PIN change that the app did not get to the end of. */
    private suspend fun settlePinChange(): Settled = pinMutex.withLock {
        val (id, iv) = cryptoManager.pendingPinChange() ?: return@withLock Settled.NOTHING
        if (vaultLinkDao.getVaultLinkById(id)?.iv != iv) {
            cryptoManager.abandonPinChange()
            Settled.UNDONE
        } else if (cryptoManager.finishPinChange()) {
            Settled.FINISHED
        } else {
            Settled.NOT_SAVED
        }
    }

    private enum class Settled { NOTHING, UNDONE, FINISHED, NOT_SAVED }

    override fun getUnreadableLinkCount(): Flow<Int> =
        combine(vaultLinkDao.getAllVaultLinks(), sessionManager.keyGeneration) { links, _ ->
            if (!sessionManager.isUnlocked.value) 0
            else links.count { sessionManager.decrypt(EncryptedData(it.encryptedData, it.iv)) == null }
        }.flowOn(Dispatchers.Default)

    override fun getLostLinkCount(): Flow<Int> =
        combine(vaultLinkDao.getAllVaultLinks(), sessionManager.keyGeneration) { links, _ ->
            val lost = cryptoManager.lostLinks()
            links.count { it.id in lost }
        }.flowOn(Dispatchers.Default)

    override suspend fun removeLostLinks() = pinMutex.withLock {
        if (sessionManager.isUnlocked.value) {
            cryptoManager.lostLinks().forEach { vaultLinkDao.deleteVaultLink(it) }
            cryptoManager.forgetLostLinks()
        }
    }

    override suspend fun recoverWithEarlierPin(earlierPin: String): Int = withContext(Dispatchers.Default + NonCancellable) {
        if (!sessionManager.isUnlocked.value) return@withContext 0
        val earlierKey = cryptoManager.deriveKeyFromPin(earlierPin) ?: return@withContext 0
        pinMutex.withLock {
            val currentKey = sessionManager.getKey() ?: return@withLock 0
            val moved = vaultLinkDao.getAllVaultLinks().first()
                .filter { sessionManager.decrypt(EncryptedData(it.encryptedData, it.iv)) == null }
                .mapNotNull { move(it, earlierKey, currentKey) }
            if (moved.isNotEmpty()) vaultLinkDao.updateVaultLinks(moved)
            moved.size
        }
    }

    // ============ Session Management ============

    override val isUnlocked: StateFlow<Boolean>
        get() = sessionManager.isUnlocked

    override suspend fun unlock(pin: String): Boolean = withContext(Dispatchers.Default) {
        settlePinChange()
        sessionManager.unlock(pin)
    }

    override fun lock() {
        sessionManager.lock()
    }

    override fun onAppHidden() {
        sessionManager.onAppHidden()
    }

    override fun checkAutoLock(): Boolean {
        return sessionManager.checkAutoLock()
    }

    override fun recordActivity() {
        sessionManager.recordActivity()
    }

    override fun getAutoLockTimeout(): AutoLockTimeout {
        val ms = prefs.getLong(KEY_AUTO_LOCK_TIMEOUT, AutoLockTimeout.FIVE_MINUTES.timeoutMs)
        return AutoLockTimeout.fromMs(ms)
    }

    override fun setAutoLockTimeout(timeout: AutoLockTimeout) {
        prefs.edit().putLong(KEY_AUTO_LOCK_TIMEOUT, timeout.timeoutMs).apply()
        sessionManager.autoLockTimeoutMs = timeout.timeoutMs
    }

    // ============ Vault Links ============

    override fun getAllVaultLinks(): Flow<List<VaultLink>> {
        return combine(vaultLinkDao.getAllVaultLinks(), sessionManager.keyGeneration) { entities, _ ->
            if (!sessionManager.isUnlocked.value) {
                emptyList()
            } else {
                entities.mapNotNull { entity ->
                    VaultLinkMapper.toDomain(entity, sessionManager)
                }
            }
        }.flowOn(Dispatchers.Default)
    }

    override suspend fun getVaultLinkById(id: String): VaultLink? {
        if (!sessionManager.isUnlocked.value) return null

        val entity = vaultLinkDao.getVaultLinkById(id) ?: return null
        return VaultLinkMapper.toDomain(entity, sessionManager)
    }

    override suspend fun addVaultLink(vaultLink: VaultLink): Result<Unit> = pinMutex.withLock {
        if (!sessionManager.isUnlocked.value) {
            return@withLock Result.failure(IllegalStateException("Vault is locked"))
        }

        val entity = VaultLinkMapper.toEntity(vaultLink, sessionManager)
            ?: return@withLock Result.failure(IllegalStateException("Encryption failed"))

        vaultLinkDao.insertVaultLink(entity)
        Result.success(Unit)
    }

    override suspend fun moveToVault(link: Link): Result<VaultLink> = pinMutex.withLock {
        if (!sessionManager.isUnlocked.value) {
            return@withLock Result.failure(IllegalStateException("Vault is locked"))
        }

        val vaultLink = VaultLinkMapper.fromLink(link)
        val entity = VaultLinkMapper.toEntity(vaultLink, sessionManager)
            ?: return@withLock Result.failure(IllegalStateException("Encryption failed"))

        vaultLinkDao.insertVaultLink(entity)
        Result.success(vaultLink)
    }

    override suspend fun updateVaultLink(vaultLink: VaultLink): Result<Unit> = pinMutex.withLock {
        if (!sessionManager.isUnlocked.value) {
            return@withLock Result.failure(IllegalStateException("Vault is locked"))
        }

        val entity = VaultLinkMapper.toEntity(vaultLink.copy(updatedAt = System.currentTimeMillis()), sessionManager)
            ?: return@withLock Result.failure(IllegalStateException("Encryption failed"))

        vaultLinkDao.updateVaultLink(entity)
        Result.success(Unit)
    }

    override suspend fun deleteVaultLink(id: String): Result<Unit> = pinMutex.withLock {
        if (!sessionManager.isUnlocked.value) {
            return@withLock Result.failure(IllegalStateException("Vault is locked"))
        }

        vaultLinkDao.deleteVaultLink(id)
        Result.success(Unit)
    }

    override fun getVaultLinkCount(): Flow<Int> {
        return vaultLinkDao.getVaultLinkCount()
    }

    // ============ Queue Operations ============

    override suspend fun queueForVault(link: Link): Result<Unit> {
        return try {
            val pendingEntity = PendingVaultLinkEntity(
                id = link.id,
                url = link.url,
                title = link.title,
                description = link.description,
                notes = link.note,
                createdAt = link.createdAt
            )
            pendingVaultLinkDao.insertPendingLink(pendingEntity)
            Timber.d("Link queued for vault: ${link.id}")
            Result.success(Unit)
        } catch (e: Exception) {
            Timber.e(e, "Failed to queue link for vault")
            Result.failure(e)
        }
    }

    override suspend fun processPendingVaultLinks(): Int = pinMutex.withLock {
        if (!sessionManager.isUnlocked.value) {
            Timber.w("Cannot process pending vault links - vault is locked")
            return@withLock 0
        }

        val pendingLinks = pendingVaultLinkDao.getAllPendingLinks()
        if (pendingLinks.isEmpty()) {
            return@withLock 0
        }

        Timber.d("Processing ${pendingLinks.size} pending vault links")
        var processedCount = 0

        pendingLinks.forEach { pending ->
            try {
                // Create VaultLink from pending data
                val vaultLink = VaultLink(
                    id = pending.id,
                    url = pending.url,
                    title = pending.title,
                    description = pending.description,
                    notes = pending.notes,
                    createdAt = pending.createdAt,
                    updatedAt = System.currentTimeMillis()
                )

                // Encrypt and insert
                val entity = VaultLinkMapper.toEntity(vaultLink, sessionManager)
                if (entity != null) {
                    vaultLinkDao.insertVaultLink(entity)
                    pendingVaultLinkDao.deletePendingLink(pending.id)
                    processedCount++
                    Timber.d("Processed pending vault link: ${pending.id}")
                } else {
                    Timber.e("Failed to encrypt pending vault link: ${pending.id}")
                }
            } catch (e: Exception) {
                Timber.e(e, "Error processing pending vault link: ${pending.id}")
            }
        }

        Timber.d("Processed $processedCount/${pendingLinks.size} pending vault links")
        processedCount
    }

    // ============ Vault Management ============

    override suspend fun clearVault(): Result<Unit> = pinMutex.withLock {
        try {
            vaultLinkDao.deleteAllVaultLinks()
            pendingVaultLinkDao.deleteAllPendingLinks()
            cryptoManager.clearVault()
            sessionManager.lock()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
