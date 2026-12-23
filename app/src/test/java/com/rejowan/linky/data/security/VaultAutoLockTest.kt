package com.rejowan.linky.data.security

import android.app.Application
import android.content.Context
import com.rejowan.linky.data.repository.VaultRepositoryImpl
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VaultAutoLockTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    private fun start(session: VaultSessionManager) =
        VaultRepositoryImpl(context, mockk(relaxed = true), mockk(relaxed = true), VaultCryptoManager(context), session)

    @Test
    fun `the chosen time is still in force after a restart`() {
        start(VaultSessionManager(VaultCryptoManager(context))).setAutoLockTimeout(AutoLockTimeout.ONE_MINUTE)

        val session = VaultSessionManager(VaultCryptoManager(context))
        start(session)

        assertEquals(AutoLockTimeout.ONE_MINUTE.timeoutMs, session.autoLockTimeoutMs)
    }

    private fun opened(timeout: AutoLockTimeout): VaultSessionManager {
        val crypto = VaultCryptoManager(context)
        crypto.setupPin("1111")
        return VaultSessionManager(crypto).apply {
            autoLockTimeoutMs = timeout.timeoutMs
            unlock("1111")
        }
    }

    @Test
    fun `with Immediately the open vault stays open however long it is read`() {
        val session = opened(AutoLockTimeout.IMMEDIATE)
        Thread.sleep(20)

        assertTrue(session.getKey() != null)
    }

    @Test
    fun `with Immediately leaving the app locks`() {
        val session = opened(AutoLockTimeout.IMMEDIATE)

        session.onAppHidden()

        assertFalse(session.isUnlocked.value)
    }

    @Test
    fun `with a time chosen leaving the app does not lock at once`() {
        val session = opened(AutoLockTimeout.FIVE_MINUTES)

        session.onAppHidden()

        assertTrue(session.isUnlocked.value)
    }
}
