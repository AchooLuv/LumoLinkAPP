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
        val nestedPhoto = DavEntry("子目录.jpg", "https://example.test/旅行/更深/子目录.jpg", false, 8, "image/jpeg")
        val tooDeep = DavEntry("超深", "https://example.test/旅行/更深/超深/", true, 0, "")
        val video = DavEntry("短片.mp4", "https://example.test/电影/短片.mp4", false, 10, "video/mp4")
        val crossImage = DavEntry("封面.jpg", "https://example.test/电影/封面.jpg", false, 11, "image/jpeg")
        val snapshots = mutableListOf<Pair<MediaLibrary, MediaLibrary>>()
        val skipped = scanLibrary(listOf(photos, videos), {
            when (it) {
                photos.url -> listOf(photo, nested)
                videos.url -> listOf(video, crossImage)
                nested.url -> listOf(nestedPhoto, tooDeep)
                tooDeep.url -> error("超出 Windows 扫描深度")
                else -> emptyList()
            }
        }) { images, foundVideos -> snapshots += images to foundVideos }
        assertEquals(0, skipped)
        val (images, foundVideos) = snapshots.last()
        assertEquals(setOf(photo.url, nestedPhoto.url), images.all.map { it.url }.toSet())
        assertEquals(listOf(video.url), foundVideos.all.map { it.url })
        assertEquals(listOf(photos.url), images.folders.map { it.url })
        assertEquals(listOf(videos.url), foundVideos.folders.map { it.url })
    }

    @Test fun scanSeparatesTwoMountsOfTheSameMixedFolder() = kotlinx.coroutines.runBlocking {
        val pictures = DavEntry("A", "https://example.test/A/", true, 0, "", LibrarySettings("image", 1))
        val movies = pictures.copy(url = "https://example.test/A%20(2)/", library = LibrarySettings("video", 1))
        suspend fun scan(mounts: List<DavEntry>): Pair<MediaLibrary, MediaLibrary> {
            var result = MediaLibrary() to MediaLibrary()
            scanLibrary(mounts, { url ->
                listOf(DavEntry("photo.jpg", url + "photo.jpg", false, 1, "image/jpeg"),
                    DavEntry("movie.mp4", url + "movie.mp4", false, 1, "video/mp4"))
            }) { images, videos -> result = images to videos }
            return result
        }
        val (imagesOnly, emptyVideos) = scan(listOf(pictures))
        assertEquals(listOf("photo.jpg"), imagesOnly.all.map { it.name })
        assertTrue(emptyVideos.all.isEmpty())
        assertTrue(emptyVideos.folders.isEmpty())

        val (images, videos) = scan(listOf(pictures, movies))
        assertEquals(listOf(pictures.url + "photo.jpg"), images.all.map { it.url })
        assertEquals(listOf(movies.url + "movie.mp4"), videos.all.map { it.url })
        assertEquals(listOf("A"), images.folders.map { it.name })
        assertEquals(listOf("A"), videos.folders.map { it.name })
        assertFalse(matchesLibrary(pictures, "video"))
        assertFalse(matchesLibrary(movies, "image"))
    }

    @Test fun scanUsesScopeWhenTheConnectionStartsInsideAMount() = kotlinx.coroutines.runBlocking {
        val mount = DavEntry("A", "https://example.test/A/", true, 0, "", LibrarySettings("video", 0, true))
        val video = DavEntry("clip.mp4", mount.url + "clip.mp4", false, 1, "video/mp4")
        val image = DavEntry("cover.jpg", mount.url + "cover.jpg", false, 1, "image/jpeg")
        scanLibrary(listOf(video, image), { error("No nested directories") }, mount) { images, videos ->
            assertTrue(images.all.isEmpty())
            assertEquals(listOf(video), videos.all)
            assertEquals(listOf(mount.url), videos.folders.map { it.url })
        }
        Unit
    }

    @Test fun scanContinuesAfterFiveUnreadableFolders() = kotlinx.coroutines.runBlocking {
        val folders = (1..6).map { DavEntry("Folder $it", "https://example.test/$it/", true, 0, "") }
        val photo = DavEntry("photo.jpg", folders.last().url + "photo.jpg", false, 1, "image/jpeg")
        val snapshots = mutableListOf<MediaLibrary>()
        val skipped = scanLibrary(folders, { url ->
            if (url == folders.last().url) listOf(photo) else throw java.io.IOException("Directory unavailable")
        }) { images, _ -> snapshots += images }
        assertEquals(5, skipped)
        assertEquals(listOf(photo), snapshots.last().all)
    }

    @Test fun refreshRetainsOnlyTemporarilyUnavailableSubtrees() = kotlinx.coroutines.runBlocking {
        val mount = DavEntry("图片库", "https://example.test/photos/", true, 0, "", LibrarySettings("image", 2))
        fun directory(name: String) = DavEntry(name, mount.url + name + "/", true, 0, "")
        fun photo(path: String) = DavEntry("photo.jpg", mount.url + path, false, 1, "image/jpeg")
        val offline = directory("album").let { it.copy(url = it.url + "?view=local") }
        val limited = directory("busy")
        val forbidden = directory("private")
        val missing = directory("missing")
        val refreshed = directory("album-old")
        val retained = photo("album/nested/old.jpg?token=/private/")
        val busyPhoto = photo("busy/cached.jpg")
        val stale = listOf(retained, busyPhoto, photo("private/stale.jpg"), photo("missing/stale.jpg"), photo("album-old/stale.jpg"))
        val fresh = photo("album-old/fresh.jpg")
        val cache = MediaLibrary(stale, listOf(MediaFolder(mount.url, mount.name, stale)))
        var images = MediaLibrary()
        val skipped = scanLibrary(listOf(mount), { url ->
            when (url) {
                mount.url -> listOf(offline, limited, forbidden, missing, refreshed)
                offline.url -> throw java.io.IOException("Connection lost")
                limited.url -> throw DavStatusError(503, "Unavailable")
                forbidden.url -> throw DavStatusError(403, "Forbidden")
                missing.url -> throw DavStatusError(404, "Missing")
                refreshed.url -> listOf(fresh)
                else -> error("Unexpected directory $url")
            }
        }, incremental = false, cached = cache to MediaLibrary()) { found, videos ->
            images = found
            assertTrue(videos.all.isEmpty())
        }
        assertEquals(4, skipped)
        assertEquals(listOf(fresh, retained, busyPhoto), images.all)
        assertEquals(images.all, images.folder(mount.url)?.items)
    }
}
