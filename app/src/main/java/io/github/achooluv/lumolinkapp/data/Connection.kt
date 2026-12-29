package io.github.achooluv.lumolinkapp.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Windows shares only an address. Never take credentials or arbitrary schemes from a QR code.
fun normalizeAddress(value: String, scanned: Boolean = false): String? {
    val raw = value.trim()
    if (raw.isEmpty() || raw.any { it.isISOControl() } || 92.toChar() in raw) return null
    val explicit = raw.startsWith("https://", true) || raw.startsWith("http://", true)
    if (!explicit && (scanned || "://" in raw || raw.startsWith('/'))) return null
    val url = (if (explicit) raw else "http://$raw").toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
    return (if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()).toString()
}

fun matchingProfile(servers: List<DavServer>, address: String): DavServer? =
    servers.singleOrNull { it.baseUrl == address }

internal fun profileForLogin(servers: List<DavServer>, editing: DavServer?, address: String, username: String): DavServer? =
    editing?.takeIf { it.baseUrl == address && it.username == username }
        ?: servers.firstOrNull { it.baseUrl == address && it.username == username }
