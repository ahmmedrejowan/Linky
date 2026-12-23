package com.rejowan.linky.util

import android.net.Uri

/**
 * Utility object for extracting and validating URLs from text
 * Uses improved regex for better URL detection
 */
object UrlExtractor {

    private const val HOST = """[-a-zA-Z0-9@:%._+~#=]{1,256}\.[a-zA-Z0-9()]"""

    // A host, then anything up to white space or a character an address cannot hold.
    // A comma right before another "http" separates two addresses.
    private val URL_REGEX = Regex(
        // Long endings only after http or www: "done.Nothing" is a missing space
        """(?:(?:https?://(?:www\.)?|www\.)$HOST{1,24}|$HOST{1,6})\b""" +
            """(?:[/?#:](?:(?!,https?://)[^\s<>"`{}|\\^\u201C\u201D\u00AB\u00BB\u3001\u3002\uFF0C])*)?""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Extract all URLs from text
     * @param text The text to extract URLs from
     * @return List of unique, normalized URLs
     */
    fun extractUrls(text: String): List<String> {
        return URL_REGEX.findAll(text)
            .map { normalizeUrl(trimPunctuation(it.value)) }
            .distinct() // Remove duplicates from paste
            .filter { isValidUrl(it) } // Additional validation
            .toList()
    }

    // Punctuation of the sentence around an address is not part of it. A closing bracket is,
    // when the address opened it.
    private fun trimPunctuation(url: String): String {
        var end = url.length
        while (end > 0) {
            val last = url[end - 1]
            val part = url.substring(0, end)
            val loose = last in ".,;:!?'" ||
                (last == ')' && part.count { it == ')' } > part.count { it == '(' }) ||
                (last == ']' && part.count { it == ']' } > part.count { it == '[' })
            if (!loose) break
            end--
        }
        return url.substring(0, end)
    }

    /**
     * Normalize a URL by ensuring it has a scheme
     * @param url The URL to normalize
     * @return Normalized URL with https:// scheme
     */
    fun normalizeUrl(url: String): String {
        return when {
            url.startsWith("http://") || url.startsWith("https://") -> url
            else -> "https://$url"
        }
    }

    /**
     * Check if a URL is valid
     * @param url The URL to validate
     * @return true if valid, false otherwise
     */
    fun isValidUrl(url: String): Boolean {
        return try {
            val uri = Uri.parse(url)
            uri.scheme != null && uri.host != null
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Extract domain from URL
     * @param url The URL to extract domain from
     * @return Domain name without www prefix
     */
    fun extractDomain(url: String): String {
        return try {
            val uri = Uri.parse(url)
            uri.host?.removePrefix("www.") ?: url
        } catch (e: Exception) {
            url
        }
    }
}
