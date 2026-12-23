package com.rejowan.linky.data.security

import android.app.Application
import android.content.Context
import com.rejowan.linky.data.repository.VaultRepositoryImpl
import io.mockk.mockk
import org.junit.Assert.assertEquals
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

    @Test
    fun `the vault can be read after opening it with Immediately chosen`() {
        val crypto = VaultCryptoManager(context)
        crypto.setupPin("1111")
        val session = VaultSessionManager(crypto)
        session.autoLockTimeoutMs = AutoLockTimeout.IMMEDIATE.timeoutMs
        session.unlock("1111")
        Thread.sleep(20)

        assertTrue(session.getKey() != null)
    }
}
