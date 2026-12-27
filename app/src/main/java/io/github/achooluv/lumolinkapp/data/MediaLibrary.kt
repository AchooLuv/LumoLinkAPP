package io.github.achooluv.lumolinkapp.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Only LumoLink mounts carry these properties. Standard DAV roots can contain both media types.
data class LibrarySettings(val scope: String, val maxDepth: Int?)
data class MediaFolder(val url: String, val name: String, val items: List<DavEntry>)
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

    fun snapshot() = MediaLibrary(entries.toList(), groups.map { (root, files) ->
        MediaFolder(root.url, root.name, files.toList())
    })
}

private data class Directory(val root: DavEntry, val url: String, val depth: Int)

internal suspend fun scanLibrary(
    top: List<DavEntry>,
    list: suspend (String) -> List<DavEntry>,
    publish: suspend (MediaLibrary, MediaLibrary) -> Unit,
): Int {
    val images = Index(top, "image")
    val videos = Index(top, "video")
    val queue = ArrayDeque<Directory>()
    val visited = mutableSetOf<String>()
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
                    // maxDepth counts directories below the mounted folder.
                    // A depth-1 library includes files directly in its mount.
                    if (settings?.maxDepth == null || depth < settings.maxDepth) {
                        queue.add(Directory(root ?: entry, entry.url, depth))
                    }
                }
                settings?.scope != "video" && entry.isImage -> { images.add(root, entry); changed = true }
                settings?.scope != "image" && entry.isVideo -> { videos.add(root, entry); changed = true }
            }
        }
    }
    collect(top, null)
    var lastUpdate = System.nanoTime()
    if (queue.isNotEmpty()) {
        publish(images.snapshot(), videos.snapshot())
        changed = false
    }
    while (queue.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val directory = queue.removeFirst()
        try {
            collect(list(directory.url), directory)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (++skipped >= 5) break
        }
        val now = System.nanoTime()
        if (changed && now - lastUpdate >= 400_000_000L && queue.isNotEmpty()) {
            publish(images.snapshot(), videos.snapshot())
            lastUpdate = now
            changed = false
        }
    }
    publish(images.snapshot(), videos.snapshot())
    return skipped
}
