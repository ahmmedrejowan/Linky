package com.rejowan.linky.data.security

import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import io.mockk.spyk
import io.mockk.every
import com.rejowan.linky.domain.model.Link
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineScope
import com.rejowan.linky.data.local.database.dao.VaultLinkDao
import android.app.Application
import androidx.room.Room
import com.rejowan.linky.data.local.database.AppDatabase
import com.rejowan.linky.data.local.database.entity.VaultLinkEntity
import com.rejowan.linky.data.repository.VaultRepositoryImpl
import com.rejowan.linky.domain.model.VaultLink
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VaultPinChangeTest {

    private val context = RuntimeEnvironment.getApplication()
    private lateinit var database: AppDatabase

    @Before
    fun setUp() {
        // The vault clears itself when it cannot tell when the app was installed.
        shadowOf(context.packageManager)
            .getInternalMutablePackageInfo(context.packageName).firstInstallTime = 1_000L
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = database.close()

    // A new set of objects, as after the app was stopped and started again.
    private fun start(): VaultRepositoryImpl {
        val crypto = VaultCryptoManager(context)
        return VaultRepositoryImpl(
            context, database.vaultLinkDao(), database.pendingVaultLinkDao(),
            crypto, VaultSessionManager(crypto)
        )
    }

    private suspend fun vaultWithTwoLinks(): VaultRepositoryImpl {
        VaultCryptoManager(context).setupPin("1111")
        val vault = start()
        assertTrue(vault.unlock("1111"))
        vault.addVaultLink(VaultLink(url = "https://example.com/a", title = "A")).getOrThrow()
        vault.addVaultLink(VaultLink(url = "https://example.com/b", title = "B")).getOrThrow()
        return vault
    }

    private suspend fun VaultRepositoryImpl.titles() = getAllVaultLinks().first().map { it.title }.sorted()

    @Test
    fun `the links can be read after the PIN is changed`() = runBlocking {
        vaultWithTwoLinks().changePin("1111", "2222").getOrThrow()

        val later = start()

        assertFalse(later.unlock("1111"))
        assertTrue(later.unlock("2222"))
        assertEquals(listOf("A", "B"), later.titles())
    }

    @Test
    fun `stopped before the database changed, the old PIN still opens everything`() = runBlocking {
        vaultWithTwoLinks()
        val first = database.vaultLinkDao().getAllVaultLinks().first().first()
        VaultCryptoManager(context).beginPinChange("2222", first.id, "an IV that was never written")

        val later = start()

        assertFalse(later.unlock("2222"))
        assertTrue(later.unlock("1111"))
        assertEquals(listOf("A", "B"), later.titles())
    }

    @Test
    fun `stopped after the database changed, the new PIN opens everything`() = runBlocking {
        vaultWithTwoLinks()
        val crypto = VaultCryptoManager(context)
        val newKey = crypto.deriveKeyFromPin("2222")!!
        val oldKey = crypto.deriveKeyFromPin("1111")!!
        val moved = database.vaultLinkDao().getAllVaultLinks().first().map { link: VaultLinkEntity ->
            val plain = crypto.decrypt(EncryptedData(link.encryptedData, link.iv), oldKey)!!
            val sealed = crypto.encrypt(plain, newKey)!!
            link.copy(encryptedData = sealed.ciphertext, iv = sealed.iv)
        }
        crypto.beginPinChange("2222", moved.first().id, moved.first().iv)
        database.vaultLinkDao().updateVaultLinks(moved)

        val later = start()

        assertFalse(later.unlock("1111"))
        assertTrue(later.unlock("2222"))
        assertEquals(listOf("A", "B"), later.titles())
    }

    @Test
    fun `links left behind by an earlier PIN change are counted and can be brought back`() = runBlocking {
        vaultWithTwoLinks()
        // What the app used to do: only the PIN check changed.
        VaultCryptoManager(context).replacePin("2222")
        val later = start()
        assertTrue(later.unlock("2222"))

        assertEquals(2, later.getUnreadableLinkCount().first())
        assertEquals(0, later.recoverWithEarlierPin("9999"))
        assertEquals(2, later.getVaultLinkCount().first())

        assertEquals(2, later.recoverWithEarlierPin("1111"))
        assertEquals(0, later.getUnreadableLinkCount().first())
        assertEquals(listOf("A", "B"), later.titles())
    }

    @Test
    fun `a link under an even older PIN is left as it was`() = runBlocking {
        vaultWithTwoLinks()
        VaultCryptoManager(context).replacePin("2222")
        val vault = start()
        assertTrue(vault.unlock("2222"))
        vault.addVaultLink(VaultLink(url = "https://example.com/c", title = "C")).getOrThrow()
        val before = database.vaultLinkDao().getAllVaultLinks().first().associateBy { it.id }

        vault.changePin("2222", "3333").getOrThrow()

        val after = database.vaultLinkDao().getAllVaultLinks().first()
        assertEquals(1, after.count { it.iv != before.getValue(it.id).iv })
        assertEquals(listOf("C"), vault.titles())
        assertEquals(2, vault.recoverWithEarlierPin("1111"))
        assertEquals(listOf("A", "B", "C"), vault.titles())
    }

    @Test
    fun `links stay when the PIN check is gone but the key's salt is there`() = runBlocking {
        vaultWithTwoLinks()
        context.getSharedPreferences("linky_vault_secure_prefs", 0).edit()
            .remove("pin_hash").remove("pin_salt").commit()

        val vault = start()
        vault.setupPin("2222").getOrThrow()
        assertTrue(vault.unlock("2222"))

        assertEquals(emptyList<String>(), vault.titles())
        assertEquals(2, vault.getUnreadableLinkCount().first())
        assertEquals(0, vault.getLostLinkCount().first())
        assertEquals(0, vault.recoverWithEarlierPin("2222"))
        assertEquals(2, vault.recoverWithEarlierPin("1111"))
    }

    @Test
    fun `links stay, and are called lost, when the key's salt is gone too`() = runBlocking {
        vaultWithTwoLinks()
        context.getSharedPreferences("linky_vault_secure_prefs", 0).edit().clear().commit()

        val vault = start()
        // Long enough for anything that runs at start
        delay(300)
        vault.setupPin("1111").getOrThrow()
        assertTrue(vault.unlock("1111"))

        assertEquals(2, vault.getVaultLinkCount().first())
        assertEquals(2, vault.getLostLinkCount().first())

        // Only when asked, and only the lost ones
        vault.addVaultLink(VaultLink(url = "https://example.com/c", title = "C")).getOrThrow()
        vault.removeLostLinks()

        assertEquals(listOf("C"), vault.titles())
        assertEquals(1, vault.getVaultLinkCount().first())
        assertEquals(0, vault.getLostLinkCount().first())
    }

    @Test
    fun `a vault restored or reinstalled still opens with its PIN`() = runBlocking {
        vaultWithTwoLinks()
        context.getSharedPreferences("linky_vault_secure_prefs", 0).edit()
            .putLong("install_time", 1L).commit()

        val later = start()

        assertTrue(later.unlock("1111"))
        assertEquals(listOf("A", "B"), later.titles())
    }

    @Test
    fun `clearing the vault removes links, waiting links, PIN and salt`() = runBlocking {
        val vault = vaultWithTwoLinks()
        vault.queueForVault(Link(id = "w", title = "W", url = "https://example.com/w")).getOrThrow()

        vault.clearVault().getOrThrow()

        assertEquals(0, database.vaultLinkDao().getVaultLinkCountSync())
        assertEquals(0, database.pendingVaultLinkDao().getPendingLinkCount())
        assertFalse(VaultCryptoManager(context).isPinSetup())
        assertFalse(VaultCryptoManager(context).hasEncryptionSalt())
    }

    @Test
    fun `a link added while the PIN is changing is saved under the new PIN`() = runBlocking {
        vaultWithTwoLinks()
        lateinit var vault: VaultRepositoryImpl
        var adding: Deferred<Result<Unit>>? = null
        val real = database.vaultLinkDao()
        val slow = object : VaultLinkDao by real {
            override suspend fun updateVaultLinks(vaultLinks: List<VaultLinkEntity>) {
                adding = CoroutineScope(Dispatchers.Default).async {
                    vault.addVaultLink(VaultLink(url = "https://example.com/c", title = "C"))
                }
                delay(300)
                real.updateVaultLinks(vaultLinks)
            }
        }
        val crypto = VaultCryptoManager(context)
        vault = VaultRepositoryImpl(
            context, slow, database.pendingVaultLinkDao(), crypto, VaultSessionManager(crypto)
        )
        assertTrue(vault.unlock("1111"))

        vault.changePin("1111", "2222").getOrThrow()
        adding!!.await().getOrThrow()

        val later = start()
        assertTrue(later.unlock("2222"))
        assertEquals(listOf("A", "B", "C"), later.titles())
    }

    // The database changes, and saving the new PIN check fails the first [failures] times.
    private suspend fun changeWithFailingSave(failures: Int): Result<Unit> {
        vaultWithTwoLinks()
        val crypto = spyk(VaultCryptoManager(context))
        var left = failures
        every { crypto.finishPinChange() } answers {
            if (left-- > 0) false else callOriginal()
        }
        val vault = VaultRepositoryImpl(
            context, database.vaultLinkDao(), database.pendingVaultLinkDao(),
            crypto, VaultSessionManager(crypto)
        )
        return vault.changePin("1111", "2222")
    }

    @Test
    fun `a change that can be finished after all is reported as done`() = runBlocking {
        assertTrue(changeWithFailingSave(1).isSuccess)
        assertTrue(start().unlock("2222"))
    }

    @Test
    fun `when the new PIN cannot be saved the message says where the links are`() = runBlocking {
        val result = changeWithFailingSave(100)

        assertTrue(result.exceptionOrNull()!!.message!!.contains("already under the new PIN"))
        val later = start()
        assertTrue(later.unlock("2222"))
        assertEquals(listOf("A", "B"), later.titles())
    }

    // What Android does: commit() changes what is in memory, then says the file was not written.
    @Test
    fun `after a failed save that already shows in memory the vault locks and says so`() = runBlocking {
        vaultWithTwoLinks()
        val crypto = spyk(VaultCryptoManager(context))
        every { crypto.finishPinChange() } answers {
            callOriginal()
            false
        }
        val vault = VaultRepositoryImpl(
            context, database.vaultLinkDao(), database.pendingVaultLinkDao(),
            crypto, VaultSessionManager(crypto)
        )
        assertTrue(vault.unlock("1111"))

        val result = vault.changePin("1111", "2222")

        assertTrue(result.exceptionOrNull()!!.message!!.contains("already under the new PIN"))
        assertFalse(vault.isUnlocked.value)
        val later = start()
        assertTrue(later.unlock("2222"))
        assertEquals(listOf("A", "B"), later.titles())
    }

    @Test
    fun `leaving the screen during a change does not stop it`() = runBlocking {
        vaultWithTwoLinks()
        val moved = CompletableDeferred<Unit>()
        val carryOn = CompletableDeferred<Unit>()
        val real = database.vaultLinkDao()
        val slow = object : VaultLinkDao by real {
            override suspend fun updateVaultLinks(vaultLinks: List<VaultLinkEntity>) {
                real.updateVaultLinks(vaultLinks)
                moved.complete(Unit)
                carryOn.await()
            }
        }
        val crypto = VaultCryptoManager(context)
        val vault = VaultRepositoryImpl(
            context, slow, database.pendingVaultLinkDao(), crypto, VaultSessionManager(crypto)
        )
        assertTrue(vault.unlock("1111"))

        val screen = launch { vault.changePin("1111", "2222") }
        moved.await()
        screen.cancel()
        carryOn.complete(Unit)
        screen.join()
        vault.addVaultLink(VaultLink(url = "https://example.com/c", title = "C")).getOrThrow()

        val later = start()
        assertTrue(later.unlock("2222"))
        assertEquals(listOf("A", "B", "C"), later.titles())
    }

    @Test
    fun `a wrong current PIN changes nothing`() = runBlocking {
        val vault = vaultWithTwoLinks()

        assertTrue(vault.changePin("9999", "2222").isFailure)

        assertTrue(start().unlock("1111"))
    }
}
