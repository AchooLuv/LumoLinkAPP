package io.github.achooluv.lumolinkapp.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

// Only LumoLink mounts carry these properties. Standard DAV roots can contain both media types.
data class LibrarySettings(val scope: String, val maxDepth: Int?, val serverFiltered: Boolean = false)

internal fun matchesLibrary(entry: DavEntry, scope: String): Boolean = if (entry.directory) {
    entry.library?.scope?.let { it == scope } ?: true
} else if (scope == "image") entry.isImage else entry.isVideo
data class MediaFolder(val url: String, val name: String, val items: List<DavEntry>)

internal val recentMediaFirst = compareByDescending<DavEntry> { it.modifiedAt }.thenBy { it.name.lowercase() }.thenBy { it.url }
data class MediaLibrary(val all: List<DavEntry> = emptyList(), val folders: List<MediaFolder> = emptyList()) {
    fun folder(url: String?) = folders.firstOrNull { it.url == url }

    fun excluding(urls: Set<String>) = if (urls.isEmpty()) this else MediaLibrary(
        all.filterNot { it.url in urls },
        folders.map { folder -> folder.copy(items = folder.items.filterNot { it.url in urls }) },
    )
}

@ConsistentCopyVisibility
data class ImageSequence private constructor(val items: List<DavEntry>, val index: Int) {
    val selected: DavEntry get() = items[index]

    fun select(index: Int, url: String): ImageSequence? =
        if (items.getOrNull(index)?.url == url) copy(index = index) else null

    fun previewWindow(): List<DavEntry> = listOfNotNull(selected, items.getOrNull(index - 1), items.getOrNull(index + 1))

    fun removeSelected(): ImageSequence? = items.filterIndexed { i, _ -> i != index }
        .takeIf { it.isNotEmpty() }?.let { ImageSequence(it, index.coerceAtMost(it.lastIndex)) }

    companion object {
        fun open(entry: DavEntry, source: List<DavEntry>): ImageSequence {
            val images = source.filter { it.isImage }.distinctBy { it.url }
            val index = images.indexOfFirst { it.url == entry.url }
            return if (index >= 0) ImageSequence(images, index) else ImageSequence(listOf(entry), 0)
        }
    }
}

private class Index(roots: List<DavEntry>, scope: String) {
    private val entries = mutableListOf<DavEntry>()
    private val groups = roots.filter { it.library?.scope == scope }
        .associateWithTo(linkedMapOf()) { mutableListOf<DavEntry>() }

    fun add(root: DavEntry?, file: DavEntry) {
        entries.add(file)
        if (root != null) groups.getOrPut(root) { mutableListOf() }.add(file)
    }

    fun snapshot() = MediaLibrary(entries.sortedWith(recentMediaFirst), groups.map { (root, files) ->
        MediaFolder(root.url, root.name, files.sortedWith(recentMediaFirst))
    })
}

private fun MediaLibrary.retainingFailedDirectories(
    previous: MediaLibrary, failed: Set<String>, mounts: List<DavEntry>,
): MediaLibrary {
    if (failed.isEmpty()) return this
    val known = all.mapTo(hashSetOf()) { it.url }
    val failedPaths = failed.mapTo(hashSetOf()) { it.substringBefore('#').substringBefore('?') }
    val retained = previous.all.filter { item ->
        val path = item.url.substringBefore('#').substringBefore('?')
        var end = path.lastIndexOf('/')
        while (end >= 0 && path.substring(0, end + 1) !in failedPaths) end = path.lastIndexOf('/', end - 1)
        end >= 0 && item.url !in known
    }
    if (retained.isEmpty()) return this
    val retainedUrls = retained.mapTo(hashSetOf()) { it.url }
    val groups = folders.associateByTo(linkedMapOf()) { it.url }
    val mountNames = mounts.associate { it.url to it.name }
    for (folder in previous.folders) {
        val name = mountNames[folder.url] ?: continue
        val items = folder.items.filter { it.url in retainedUrls }
        if (items.isNotEmpty()) groups[folder.url] = MediaFolder(folder.url, name, (groups[folder.url]?.items.orEmpty() + items).sortedWith(recentMediaFirst))
    }
    return MediaLibrary((all + retained).sortedWith(recentMediaFirst), groups.values.toList())
}

private data class Directory(val root: DavEntry, val url: String, val depth: Int)

internal suspend fun scanLibrary(
    top: List<DavEntry>,
    list: suspend (String) -> List<DavEntry>,
    mountedRoot: DavEntry? = null,
    incremental: Boolean = true,
    cached: Pair<MediaLibrary, MediaLibrary>? = null,
    publish: suspend (MediaLibrary, MediaLibrary) -> Unit,
): Int {
    val mounts = if (mountedRoot == null) top else listOf(mountedRoot)
    val images = Index(mounts, "image")
    val videos = Index(mounts, "video")
    val queue = ArrayDeque<Directory>()
    val visited = mutableSetOf<String>()
    val unavailable = mutableSetOf<String>()
    var skipped = 0
    var changed = true
    fun collect(entries: List<DavEntry>, parent: Directory?) {
        val root = parent?.root
        val settings = root?.library
        for (entry in entries) {
            if (!visited.add(entry.url)) continue
            when {
                entry.directory -> {
                    val depth = if (parent == null) 0 else parent.depth + 1
                    // Version 1 advertised depth but didn't apply Windows' directory counting.
                    // Filtered listings already enforce it on the server.
                    if (settings?.serverFiltered == true || settings?.maxDepth == null || depth <= settings.maxDepth) {
                        queue.add(Directory(root ?: entry, entry.url, depth))
                    }
                }
                settings?.scope != "video" && entry.isImage -> { images.add(root, entry); changed = true }
                settings?.scope != "image" && entry.isVideo -> { videos.add(root, entry); changed = true }
            }
        }
    }
    collect(top, mountedRoot?.let { Directory(it, it.url, 0) })
    var lastUpdate = System.nanoTime()
    if (incremental && queue.isNotEmpty()) {
        publish(images.snapshot(), videos.snapshot())
        changed = false
    }
    while (queue.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val directory = queue.removeFirst()
        val entries = try {
            list(directory.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            skipped++
            if (e is IOException || e is DavStatusError && (e.status in 500..599 || e.status == 429)) {
                unavailable.add(directory.url)
            }
            continue
        }
        collect(entries, directory)
        val now = System.nanoTime()
        if (incremental && changed && now - lastUpdate >= 400_000_000L && queue.isNotEmpty()) {
            publish(images.snapshot(), videos.snapshot())
            lastUpdate = now
            changed = false
        }
    }
    val imageIndex = images.snapshot()
    val videoIndex = videos.snapshot()
    publish(
        if (cached == null) imageIndex else imageIndex.retainingFailedDirectories(cached.first, unavailable, mounts),
        if (cached == null) videoIndex else videoIndex.retainingFailedDirectories(cached.second, unavailable, mounts),
    )
    return skipped
}
