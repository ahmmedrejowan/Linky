package com.rejowan.linky.data.security

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VaultInstallTimeTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    // The system cannot answer for a package it does not know.
    private val failing = object : ContextWrapper(context) {
        override fun getPackageName() = "no.such.package"
    }

    private fun installedAt(time: Long) {
        shadowOf(context.packageManager)
            .getInternalMutablePackageInfo(context.packageName).firstInstallTime = time
    }

    private fun setUpPin(on: Context): ByteArray {
        val crypto = VaultCryptoManager(on)
        assertTrue(crypto.setupPin("1111"))
        return crypto.deriveKeyFromPin("1111")!!.encoded
    }

    private fun assertStillOpens(on: Context, key: ByteArray) {
        val crypto = VaultCryptoManager(on)
        assertTrue(crypto.verifyPin("1111"))
        assertArrayEquals(key, crypto.deriveKeyFromPin("1111")!!.encoded)
    }

    @Test
    fun `a failed install time lookup clears nothing`() {
        installedAt(1_000L)
        val key = setUpPin(context)

        assertStillOpens(failing, key)
        assertStillOpens(context, key)
    }

    @Test
    fun `an install time of zero clears nothing`() {
        installedAt(0L)
        val key = setUpPin(context)

        assertStillOpens(context, key)
        assertStillOpens(context, key)
    }

    @Test
    fun `a PIN set while the lookup fails is still there once it works`() {
        installedAt(1_000L)
        val key = setUpPin(failing)

        assertStillOpens(context, key)
        assertStillOpens(context, key)
    }
}
