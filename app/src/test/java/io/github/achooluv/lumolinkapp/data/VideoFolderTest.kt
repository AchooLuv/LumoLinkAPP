package io.github.achooluv.lumolinkapp.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoFolderTest {
    private fun entry(path: String, origin: String = "https://example.test") =
        DavEntry(path.substringAfterLast('/'), origin + path, false, 1, "application/octet-stream")

    @Test fun onlyVideosInTheSamePhysicalFolderAppear() {
        val selected = entry("/shares/QA%20Videos/First.mp4")
        val other = entry("/shares/QA%20Videos/Second.webm")
        assertEquals(listOf(other, selected), sameFolderMedia(selected, listOf(
            other, selected, entry("/shares/QA%20Videos/nested/Third.mp4"),
            entry("/shares/QA%20Videos/Song.mp3"), entry("/shares/Other/Fourth.mp4"),
            entry("/shares/QA%20Videos/Unrelated.mp4", "https://elsewhere.test"), other,
        )))
    }

    @Test fun includesSelectedMediaEvenIfLibraryHasNotIndexedIt() {
        val selected = entry("/Song.mp3")
        assertEquals(listOf(selected), sameFolderMedia(selected, listOf(entry("/Video.mp4"))))
    }
}
