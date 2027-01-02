package io.github.achooluv.lumolinkapp.data

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibraryCacheTest {
    private val server = DavServer("a", "Test", "http://example.test/", "alice", "")
    private val image = DavEntry("照片.jpg", server.baseUrl + "1.jpg", false, 123, "image/jpeg", revision = "r1", modifiedAt = 123456789L)
    private val folder = DavEntry("照片", server.baseUrl + "photos/", true, 0, "", LibrarySettings("image", 2))

    @Test fun keysSeparateProfilesUsersAndFileRevisions() {
        val key = previewKey(server, image)
        assertNotEquals(key, previewKey(server.copy(id = "b"), image))
        assertNotEquals(key, previewKey(server.copy(username = "bob"), image))
        assertNotEquals(key, previewKey(server.copy(baseUrl = "http://other.test/"), image))
        assertNotEquals(key, previewKey(server, image.copy(revision = "r2")))
        assertEquals(key, previewKey(server.copy(name = "重命名"), image))
    }

    @Test fun scopeChangesInvalidateTheOldIndex() {
        val top = DavListing(listOf(folder))
        val video = folder.copy(library = LibrarySettings("video", 2))
        assertNotEquals(top.mountKey(), DavListing(listOf(video)).mountKey())
        assertNotEquals(top.mountKey(), DavListing(emptyList()).mountKey())
    }

    @Test fun roundTripPreservesFileOrderEmptyFoldersAndRevision() {
        val second = image.copy(url = folder.url + "2.jpg")
        val original = MediaLibrary(listOf(image, second), listOf(
            MediaFolder(folder.url, folder.name, listOf(second)), MediaFolder("empty", "空目录", emptyList())))
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeLibrary(original) }
        val result = DataInputStream(bytes.toByteArray().inputStream()).use { it.readLibrary() }
        assertEquals(original, result)
        assertSame(result.all.last(), result.folders.first().items.single())
    }

    @Test fun warmScanPublishesOnlyTheFinishedList() = runBlocking {
        val results = mutableListOf<MediaLibrary>()
        scanLibrary(listOf(folder), { listOf(image) }, incremental = false) { images, _ -> results += images }
        assertEquals(listOf(image), results.single().all)
    }
}
