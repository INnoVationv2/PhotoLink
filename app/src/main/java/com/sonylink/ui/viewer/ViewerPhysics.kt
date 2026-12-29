package com.sonylink.ui.viewer

import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.model.TransportType

/**
 * Pure physics and policy rules for the PhotoViewerScreen:
 * - Decides when to auto-load full-resolution originals in USB MTP mode without retry loops.
 * - Computes 1:1 continuous vertical drag displacement (with gentle overscroll resistance).
 * - Decides spring settle target (open/closed) from release velocity and revealed height fraction.
 */
object ViewerPhysics {
    const val FLICK_VELOCITY_THRESHOLD_PX_PER_SEC = 520f
    const val OPEN_DISTANCE_FRACTION = 0.32f
    private const val OVERSCROLL_RESISTANCE = 0.18f
    private const val MAX_OVERSCROLL_FACTOR = 1.12f

    fun shouldAutoLoadOriginal(
        photo: PhotoItem,
        alreadyTriggeredIds: Set<String>
    ): Boolean {
        return photo.sourceType == TransportType.USB_MTP &&
            photo.mtpObjectHandle != null &&
            photo.originalStatus == OriginalStatus.NOT_DOWNLOADED &&
            photo.id !in alreadyTriggeredIds
    }

    /**
     * Applies an upward drag delta (positive = dragging finger upward, revealing more of the EXIF sheet).
     * Tracks 1:1 inside [0f, sheetHeightPx], clamps bottom at 0f, and resists overscroll above sheetHeightPx.
     */
    fun applyDragDelta(
        currentPx: Float,
        deltaUpPx: Float,
        sheetHeightPx: Float
    ): Float {
        if (sheetHeightPx <= 0f) return 0f
        val rawNext = currentPx + deltaUpPx
        return when {
            rawNext <= 0f -> 0f
            rawNext <= sheetHeightPx -> rawNext
            else -> {
                val excess = rawNext - sheetHeightPx
                val maxReveal = sheetHeightPx * MAX_OVERSCROLL_FACTOR
                (sheetHeightPx + excess * OVERSCROLL_RESISTANCE).coerceAtMost(maxReveal)
            }
        }
    }

    /**
     * Determines whether the EXIF sheet should settle open after the user releases a drag.
     * Fast flicks override distance; slow releases settle by [OPEN_DISTANCE_FRACTION].
     */
    fun shouldSnapExifOpen(
        currentRevealPx: Float,
        sheetHeightPx: Float,
        upwardVelocityPxPerSec: Float
    ): Boolean {
        if (sheetHeightPx <= 0f) return false
        if (upwardVelocityPxPerSec >= FLICK_VELOCITY_THRESHOLD_PX_PER_SEC) return true
        if (upwardVelocityPxPerSec <= -FLICK_VELOCITY_THRESHOLD_PX_PER_SEC) return false
        return (currentRevealPx / sheetHeightPx) >= OPEN_DISTANCE_FRACTION
    }
}
