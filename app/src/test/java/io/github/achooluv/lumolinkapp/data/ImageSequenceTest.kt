package io.github.achooluv.lumolinkapp.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImageSequenceTest {
    private fun entry(name: String) = DavEntry(name, "https://example.test/$name", false, 1, "")
    private val first = entry("first.png")
    private val second = entry("second.jpg")
    private val third = entry("third.webp")

    @Test fun followsSourceOrderAndSkipsOtherMedia() {
        val source = listOf(third, entry("clip.mp4"), first, first, second)
        val middle = ImageSequence.open(first, source)
        assertEquals(1, middle.index)
        assertEquals(listOf(third, first, second), middle.items)
        val start = requireNotNull(middle.select(0, third.url))
        val end = requireNotNull(middle.select(2, second.url))
        assertEquals(third, start.selected)
        assertEquals(second, end.selected)
        assertNull(start.select(-1, first.url))
        assertNull(end.select(3, third.url))
        assertNull(middle.select(1, third.url))
    }

    @Test fun previewsOnlyTheSelectedImageAndItsImmediateNeighbors() {
        val fourth = entry("fourth.png")
        val source = listOf(first, second, third, fourth)
        val start = ImageSequence.open(first, source)
        assertEquals(listOf(first, second), start.previewWindow())
        assertEquals(listOf(second, first, third), start.select(1, second.url)?.previewWindow())
        assertEquals(listOf(fourth, third), start.select(3, fourth.url)?.previewWindow())
        assertNull(start.select(0, "missing"))
    }

    @Test fun choosesNextThenPreviousAndClosesWhenEmpty() {
        val source = listOf(first, second, third)
        assertEquals(third, ImageSequence.open(second, source).removeSelected()?.selected)
        assertEquals(second, ImageSequence.open(third, source).removeSelected()?.selected)
        assertNull(ImageSequence.open(first, emptyList()).removeSelected())
    }

    @Test fun removesDeletedItemFromAllImagesAndFolderViews() {
        val folder = MediaFolder("https://example.test/", "Folder", listOf(first, second))
        val updated = MediaLibrary(listOf(first, second, third), listOf(folder)).excluding(setOf(first.url))
        assertEquals(listOf(second, third), updated.all)
        assertEquals(listOf(second), updated.folder(folder.url)?.items)
    }
}
