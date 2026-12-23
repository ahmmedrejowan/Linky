package com.rejowan.linky.util

private val SCHEME_AND_AUTHORITY = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*://)([^/?#]*)(.*)$", RegexOption.DOT_MATCHES_ALL)

/**
 * Two addresses with the same key lead to the same place. The scheme and the host do not
 * care about capitals; the path and what follows do, as in a video's id.
 */
fun addressKey(url: String): String {
    val (scheme, authority, rest) = SCHEME_AND_AUTHORITY.matchEntire(url)?.destructured ?: return url
    val user = authority.substringBeforeLast('@', "")
    val host = authority.substringAfterLast('@').lowercase()
    return scheme.lowercase() + (if (user.isEmpty()) "" else "$user@") + host + rest
}
