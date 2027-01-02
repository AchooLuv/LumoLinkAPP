package io.github.achooluv.lumolinkapp.data

import coil.disk.DiskCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.io.IOException
import java.io.DataInputStream
import java.io.DataOutputStream

private val DavServer.cacheScope get() = "$id\u0000$baseUrl\u0000$username"
internal fun previewKey(server: DavServer, item: DavEntry) =
    "${server.cacheScope}\u0000${item.url}\u0000${item.size}\u0000${item.revision}"

// 验证根目录和挂载范围后才复用列表，子目录在后台重新扫描。
internal fun DavListing.mountKey() = buildString {
    append(library)
    for (entry in entries) if (entry.directory) {
        append('\u0000').append(entry.url).append('\u0000').append(entry.name).append('\u0000').append(entry.library)
    }
}.encodeUtf8().sha256().hex()

// 文件只保存一次，文件夹引用下标，保留「全部」和各目录的原始顺序。
internal fun DataOutputStream.writeLibrary(library: MediaLibrary) {
    val indices = HashMap<String, Int>(library.all.size)
    writeInt(library.all.size)
    library.all.forEachIndexed { index, item ->
        indices[item.url] = index
        writeUTF(item.name)
        writeUTF(item.url)
        writeLong(item.size)
        writeUTF(item.contentType)
        writeUTF(item.revision)
        writeBoolean(item.modifiedAt != null)
        item.modifiedAt?.let { writeLong(it) }
    }
    writeInt(library.folders.size)
    for (folder in library.folders) {
        writeUTF(folder.url)
        writeUTF(folder.name)
        writeInt(folder.items.size)
        for (item in folder.items) writeInt(indices.getValue(item.url))
    }
}

internal fun DataInputStream.readLibrary(): MediaLibrary {
    val files = List(readInt()) { DavEntry(readUTF(), readUTF(), false, readLong(), readUTF(), revision = readUTF(),
        modifiedAt = if (readBoolean()) readLong() else null) }
    val folders = List(readInt()) { MediaFolder(readUTF(), readUTF(), List(readInt()) { files[readInt()] }) }
    return MediaLibrary(files, folders)
}

@OptIn(coil.annotation.ExperimentalCoilApi::class)
internal class LibraryCache(private val disk: DiskCache?) {
    private val indexIO = Dispatchers.IO.limitedParallelism(1)
    private val DavServer.indexKey get() = "library-v2|$cacheScope"

    suspend fun read(server: DavServer, mountKey: String) = withContext(indexIO) {
        readFile(server.indexKey) { file ->
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readUTF() == mountKey) input.readLibrary() to input.readLibrary() else null
            }
        }
    }

    suspend fun write(server: DavServer, mountKey: String, images: MediaLibrary, videos: MediaLibrary) = withContext(indexIO) {
        writeFile(server.indexKey) { file ->
            DataOutputStream(file.outputStream().buffered()).use {
                it.writeUTF(mountKey)
                it.writeLibrary(images)
                it.writeLibrary(videos)
            }
        }
    }

    suspend fun invalidate(server: DavServer, entry: DavEntry? = null) = withContext(indexIO) {
        disk?.remove(server.indexKey)
        if (entry != null) disk?.remove(previewKey(server, entry))
    }

    fun <T> readFile(key: String, read: (File) -> T): T? = try {
        disk?.openSnapshot(key)?.use { read(it.data.toFile()) }
    } catch (_: IOException) {
        null
    }

    fun writeFile(key: String, write: (File) -> Unit) {
        val editor = disk?.openEditor(key) ?: return
        try {
            write(editor.data.toFile())
            editor.commit()
        } catch (_: IOException) {
            editor.abort()
        }
    }
}
