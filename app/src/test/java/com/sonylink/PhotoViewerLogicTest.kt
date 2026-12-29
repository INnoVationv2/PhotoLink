package com.sonylink

import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.model.TransportType
import com.sonylink.ui.viewer.ViewerPhysics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoViewerLogicTest {

    private fun photo(
        id: String = "p1",
        sourceType: TransportType = TransportType.USB_MTP,
        originalStatus: OriginalStatus = OriginalStatus.NOT_DOWNLOADED,
        mtpHandle: Int? = 101
    ) = PhotoItem(
        id = id,
        fileName = "DSC0001.JPG",
        sourceType = sourceType,
        capturedEpochMs = 1_000L,
        fileSizeBytes = 10_000_000L,
        thumbnailPath = "/tmp/thumb.jpg",
        originalPath = null,
        originalStatus = originalStatus,
        mtpObjectHandle = mtpHandle
    )

    @Test
    fun `shouldAutoLoadOriginal accepts only fresh USB MTP NOT_DOWNLOADED photos with handle`() {
        assertTrue(ViewerPhysics.shouldAutoLoadOriginal(photo(), emptySet()))

        // Already triggered ID must not re-trigger (prevents infinite retry loop on failed transfer)
        assertFalse(ViewerPhysics.shouldAutoLoadOriginal(photo(id = "p1"), setOf("p1")))

        // Non-eligible statuses
        assertFalse(
            ViewerPhysics.shouldAutoLoadOriginal(
                photo(originalStatus = OriginalStatus.DOWNLOADING),
                emptySet()
            )
        )
        assertFalse(
            ViewerPhysics.shouldAutoLoadOriginal(
                photo(originalStatus = OriginalStatus.READY),
                emptySet()
            )
        )
        assertFalse(
            ViewerPhysics.shouldAutoLoadOriginal(
                photo(originalStatus = OriginalStatus.PREVIEW_2M),
                emptySet()
            )
        )

        // Wireless FTP and missing handle
        assertFalse(
            ViewerPhysics.shouldAutoLoadOriginal(
                photo(sourceType = TransportType.WIFI_FTP),
                emptySet()
            )
        )
        assertFalse(
            ViewerPhysics.shouldAutoLoadOriginal(
                photo(mtpHandle = null),
                emptySet()
            )
        )
    }

    @Test
    fun `applyDragDelta tracks 1-to-1 inside bounds clamps at zero and resists overscroll`() {
        val height = 400f

        // 1:1 tracking inside 0..height
        assertEquals(150f, ViewerPhysics.applyDragDelta(100f, 50f, height), 0.001f)
        assertEquals(40f, ViewerPhysics.applyDragDelta(100f, -60f, height), 0.001f)

        // Bottom clamped strictly at 0
        assertEquals(0f, ViewerPhysics.applyDragDelta(30f, -120f, height), 0.001f)

        // Overscroll above sheetHeight gets rubber-band resistance and caps at 1.12x
        val resisted = ViewerPhysics.applyDragDelta(height, 100f, height)
        assertTrue("Overscroll should exceed sheetHeight", resisted > height)
        assertTrue("Overscroll should be less than raw 1:1", resisted < height + 100f)
        assertEquals(height + 100f * 0.18f, resisted, 0.001f)

        val capped = ViewerPhysics.applyDragDelta(height, 1_000f, height)
        assertEquals(height * 1.12f, capped, 0.001f)

        // Zero/negative sheet height stays 0
        assertEquals(0f, ViewerPhysics.applyDragDelta(50f, 20f, 0f), 0.001f)
    }

    @Test
    fun `shouldSnapExifOpen honors flick velocity over distance and uses 32 percent threshold otherwise`() {
        val height = 500f

        // Fast upward flick opens even from 10% revealed
        assertTrue(
            ViewerPhysics.shouldSnapExifOpen(
                currentRevealPx = height * 0.10f,
                sheetHeightPx = height,
                upwardVelocityPxPerSec = 600f
            )
        )

        // Fast downward flick closes even from 90% revealed
        assertFalse(
            ViewerPhysics.shouldSnapExifOpen(
                currentRevealPx = height * 0.90f,
                sheetHeightPx = height,
                upwardVelocityPxPerSec = -600f
            )
        )

        // Slow release past 32% opens; below 32% closes
        assertTrue(
            ViewerPhysics.shouldSnapExifOpen(
                currentRevealPx = height * 0.35f,
                sheetHeightPx = height,
                upwardVelocityPxPerSec = 0f
            )
        )
        assertFalse(
            ViewerPhysics.shouldSnapExifOpen(
                currentRevealPx = height * 0.25f,
                sheetHeightPx = height,
                upwardVelocityPxPerSec = 100f
            )
        )

        // Unmeasured sheet stays closed
        assertFalse(
            ViewerPhysics.shouldSnapExifOpen(
                currentRevealPx = 200f,
                sheetHeightPx = 0f,
                upwardVelocityPxPerSec = 900f
            )
        )
    }
}
