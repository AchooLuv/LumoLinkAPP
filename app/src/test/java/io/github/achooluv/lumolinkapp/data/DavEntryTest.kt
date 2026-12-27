package io.github.achooluv.lumolinkapp.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DavEntryTest {
    @Test fun identifiesCommonVideoExtensionsEvenWithoutMimeType() {
        listOf("film.mp4", "film.MKV", "film.webm", "film.mov", "film.m2ts").forEach { name ->
            assertTrue(name, DavEntry(name, "https://example.test/$name", false, 1, "").isVideo)
        }
    }

    @Test fun doesNotClassifyDirectoriesOrImagesAsVideo() {
        assertFalse(DavEntry("Movies", "https://example.test/Movies/", true, 0, "").isVideo)
        assertFalse(DavEntry("cover.jpg", "https://example.test/cover.jpg", false, 1, "image/jpeg").isVideo)
    }

    @Test fun scanKeepsWindowsLibraryScopeAndDepth() = kotlinx.coroutines.runBlocking {
        val photos = DavEntry("旅行", "https://example.test/旅行/", true, 0, "",
            LibrarySettings("image", 1))
        val videos = DavEntry("电影", "https://example.test/电影/", true, 0, "",
            LibrarySettings("video", 1))
        val photo = DavEntry("旅行.jpg", "https://example.test/旅行/旅行.jpg", false, 7, "image/jpeg")
        val nested = DavEntry("更深", "https://example.test/旅行/更深/", true, 0, "")
        val tooDeep = DavEntry("超深.jpg", "https://example.test/旅行/更深/超深.jpg", false, 8, "image/jpeg")
        val video = DavEntry("短片.mp4", "https://example.test/电影/短片.mp4", false, 10, "video/mp4")
        val crossImage = DavEntry("封面.jpg", "https://example.test/电影/封面.jpg", false, 11, "image/jpeg")
        val snapshots = mutableListOf<Pair<MediaLibrary, MediaLibrary>>()
        val skipped = scanLibrary(listOf(photos, videos), {
            when (it) {
                photos.url -> listOf(photo, nested)
                videos.url -> listOf(video, crossImage)
                nested.url -> listOf(tooDeep)
                else -> emptyList()
            }
        }) { images, foundVideos -> snapshots += images to foundVideos }
        assertEquals(0, skipped)
        val (images, foundVideos) = snapshots.last()
        assertEquals(listOf(photo.url), images.all.map { it.url })
        assertEquals(listOf(video.url), foundVideos.all.map { it.url })
        assertEquals(listOf(photos.url), images.folders.map { it.url })
        assertEquals(listOf(videos.url), foundVideos.folders.map { it.url })
    }
}
