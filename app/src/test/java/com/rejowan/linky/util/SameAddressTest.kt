package com.rejowan.linky.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SameAddressTest {

    @Test
    fun `capitals do not matter in the scheme and the host`() {
        assertEquals(addressKey("https://example.com/a"), addressKey("HTTPS://Example.COM/a"))
    }

    @Test
    fun `capitals matter after the host`() {
        assertNotEquals(addressKey("https://youtu.be/abcD"), addressKey("https://youtu.be/ABcd"))
        assertNotEquals(addressKey("https://example.com?v=a"), addressKey("https://example.com?v=A"))
        assertNotEquals(addressKey("https://Ann@example.com"), addressKey("https://ann@example.com"))
    }
}
