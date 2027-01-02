package io.github.achooluv.lumolinkapp.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MediaOrderTest {
    @Test fun parsesHttpModificationTimeAndLeavesMissingDatesUnknown() {
        assertEquals(784111777000L, parseModifiedAt("Sun, 06 Nov 1994 08:49:37 GMT"))
        assertNull(parseModifiedAt(""))
        assertNull(parseModifiedAt("invalid date"))
    }

    @Test fun allMediaAndFolderMediaUseModificationTimeDescending() = runBlocking {
        val first = DavEntry("A", "http://example.test/A/", true, 0, "", LibrarySettings("image", 2))
        val second = first.copy(name = "B", url = "http://example.test/B/")
        val old = DavEntry("a.jpg", first.url + "a.jpg", false, 0, "image/jpeg", modifiedAt = 100L)
        val latest = old.copy(name = "z.jpg", url = second.url + "z.jpg", modifiedAt = 200L)
        val sameTime = old.copy(name = "b.jpg", url = first.url + "b.jpg", modifiedAt = 100L)
        val unknown = old.copy(name = "0.jpg", url = first.url + "0.jpg", modifiedAt = null)
        var result = MediaLibrary()
        scanLibrary(listOf(first, second), { if (it == first.url) listOf(unknown, sameTime, old) else listOf(latest) }) { images, _ -> result = images }
        assertEquals(listOf(latest, old, sameTime, unknown), result.all)
        assertEquals(listOf(old, sameTime, unknown), result.folders.first().items)
    }
}
