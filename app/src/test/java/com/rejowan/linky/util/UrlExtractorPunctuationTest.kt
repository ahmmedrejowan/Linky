package com.rejowan.linky.util

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UrlExtractorPunctuationTest {

    private fun only(text: String) = UrlExtractor.extractUrls(text).single()

    @Test
    fun `characters an address may hold do not cut it`() {
        for (url in listOf(
            "https://www.google.com/maps/@23.81,90.41,15z",
            "https://example.com/a!b*c'd\$e;f[1]",
            "https://example.technology/page",
            "https://example.com:8080/x"
        )) {
            assertEquals(url, only("see $url today"))
        }
    }

    @Test
    fun `the punctuation of the sentence is left out`() {
        assertEquals("https://example.com/a", only("Read https://example.com/a."))
        assertEquals("https://example.com/a", only("Really, https://example.com/a?!"))
        assertEquals("https://example.com/a", only("(see https://example.com/a)"))
        assertEquals("https://example.com", only("\"https://example.com\","))
        assertEquals(
            "https://en.wikipedia.org/wiki/Set_(maths)",
            only("(https://en.wikipedia.org/wiki/Set_(maths))")
        )
    }

    @Test
    fun `a long ending needs http or www in front`() {
        assertEquals(emptyList<String>(), UrlExtractor.extractUrls("It's done.Nothing else"))
        assertEquals("https://www.example.technology", only("see www.example.technology"))
        assertEquals("https://example.technology", only("see https://example.technology"))
        assertEquals("https://example.com", only("see example.com"))
    }

    @Test
    fun `a list separated by commas is still a list`() {
        assertEquals(
            listOf("https://a.com/x", "https://b.com"),
            UrlExtractor.extractUrls("https://a.com/x,https://b.com")
        )
    }
}
