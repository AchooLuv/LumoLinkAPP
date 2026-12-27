package io.github.achooluv.lumolinkapp.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun sameFolderMedia(selected: DavEntry, candidates: List<DavEntry>): List<DavEntry> {
    val folder = selected.url.toHttpUrlOrNull()?.resolve(".") ?: return listOf(selected)
    return (candidates + selected).distinctBy { it.url }.filter {
        (if (selected.isVideo) it.isVideo else it.isAudio) && it.url.toHttpUrlOrNull()?.resolve(".") == folder
    }
}
