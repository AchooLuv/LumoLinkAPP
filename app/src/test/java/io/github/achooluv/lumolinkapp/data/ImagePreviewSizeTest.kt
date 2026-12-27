package io.github.achooluv.lumolinkapp.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ImagePreviewSizeTest {
    @Test fun smallImagesKeepTheirDimensions() {
        assertEquals(320 to 240, fitPreview(320, 240))
    }

    @Test fun previewFitsWithinLimitAndKeepsAspect() {
        assertEquals(2048 to 1536, fitPreview(8000, 6000))
        assertEquals(1536 to 2048, fitPreview(6000, 8000))
        assertEquals(1200 to 1600, fitPreview(6000, 8000, maxEdge = 1600))
        assertEquals(2048 to 1, fitPreview(Int.MAX_VALUE, 1))
    }
}
