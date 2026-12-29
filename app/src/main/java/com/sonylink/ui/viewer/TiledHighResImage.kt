package com.sonylink.ui.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class BaseDecodedImage(
    val bitmap: Bitmap,
    val rawWidth: Int,
    val rawHeight: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val rotationDegrees: Int
)

private data class HighResRegionTile(
    val bitmap: Bitmap,
    val displayRect: Rect
)

/**
 * Color-managed, subsampling tile-based zoomable image viewer for 33MP (7008x4672) Sony A7C II JPEGs.
 *
 * - State ([baseImage], [scale], [offsetX], [offsetY]) and gesture detectors are keyed on stable
 *   [photoId] rather than [imagePath] so seamless thumbnail -> original upgrades never flash black,
 *   reset zoom, or interrupt an active touch gesture.
 * - Preserves embedded ICC ColorSpace (sRGB / Display P3 / AdobeRGB) via Android native BitmapFactory.
 * - Base layer decodes a fast screen-sized overview (~8MB) for zero-lag swiping.
 * - When zoomed in (> 1.18f) on a full-resolution JPEG, uses [BitmapRegionDecoder] to decode ONLY
 *   the visible viewport at true 1:1 pixel fidelity without OutOfMemoryError.
 * - At 1x scale, horizontal drags pass through to HorizontalPager while vertical drags stream 1:1
 *   finger deltas and release velocity for the native Gallery-style EXIF sheet.
 */
@Composable
fun TiledHighResImage(
    photoId: String,
    imagePath: String?,
    doubleTapZoomScale: Float = 2.6f,
    isExifSheetOpen: Boolean = false,
    onSingleTap: () -> Unit,
    onVerticalDragDelta: (deltaUpPx: Float) -> Unit = {},
    onVerticalDragEnd: (upwardVelocityPxPerSec: Float) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val touchSlop = LocalViewConfiguration.current.touchSlop

    val currentDoubleTapZoom by rememberUpdatedState(doubleTapZoomScale)
    val currentIsExifOpen by rememberUpdatedState(isExifSheetOpen)
    val currentOnSingleTap by rememberUpdatedState(onSingleTap)
    val currentOnVerticalDragDelta by rememberUpdatedState(onVerticalDragDelta)
    val currentOnVerticalDragEnd by rememberUpdatedState(onVerticalDragEnd)

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var baseImage by remember(photoId) { mutableStateOf<BaseDecodedImage?>(null) }
    var highResTile by remember(photoId) { mutableStateOf<HighResRegionTile?>(null) }

    var scale by remember(photoId) { mutableFloatStateOf(1f) }
    var offsetX by remember(photoId) { mutableFloatStateOf(0f) }
    var offsetY by remember(photoId) { mutableFloatStateOf(0f) }

    // Decode overview whenever imagePath changes; keep previous baseImage on screen until new one is ready
    LaunchedEffect(photoId, imagePath) {
        highResTile = null
        val path = imagePath ?: return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            decodeBaseOverview(File(path))
        }
        if (decoded != null) {
            baseImage = decoded
        }
    }

    DisposableEffect(photoId) {
        onDispose {
            highResTile = null
            baseImage = null
        }
    }

    // Debounced 1:1 high-res viewport region decoding when zoomed in on a high-res file
    LaunchedEffect(photoId, imagePath, baseImage, scale, offsetX, offsetY, containerSize) {
        val base = baseImage ?: return@LaunchedEffect
        val path = imagePath ?: return@LaunchedEffect
        if (containerSize.width <= 0 || containerSize.height <= 0) return@LaunchedEffect

        val isHighResSource = max(base.displayWidth, base.displayHeight) > 2200
        if (scale <= 1.18f || !isHighResSource) {
            highResTile = null
            return@LaunchedEffect
        }

        delay(85L)

        val tile = withContext(Dispatchers.IO) {
            decodeVisibleHighResRegion(
                file = File(path),
                base = base,
                containerWidth = containerSize.width,
                containerHeight = containerSize.height,
                scale = scale,
                offsetX = offsetX,
                offsetY = offsetY
            )
        }
        highResTile = tile
    }

    fun clampOffset(targetScale: Float, rawX: Float, rawY: Float): Offset {
        val base = baseImage ?: return Offset.Zero
        if (containerSize.width <= 0 || containerSize.height <= 0 || targetScale <= 1.01f) {
            return Offset.Zero
        }
        val fitScale = min(
            containerSize.width.toFloat() / base.displayWidth.toFloat(),
            containerSize.height.toFloat() / base.displayHeight.toFloat()
        )
        val drawnW = base.displayWidth * fitScale * targetScale
        val drawnH = base.displayHeight * fitScale * targetScale
        val maxX = max(0f, (drawnW - containerSize.width) / 2f)
        val maxY = max(0f, (drawnH - containerSize.height) / 2f)
        return Offset(
            x = rawX.coerceIn(-maxX, maxX),
            y = rawY.coerceIn(-maxY, maxY)
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(photoId) {
                detectTapGestures(
                    onTap = { currentOnSingleTap() },
                    onDoubleTap = { tapPos ->
                        if (currentIsExifOpen) {
                            currentOnSingleTap()
                            return@detectTapGestures
                        }
                        val startScale = scale
                        val targetScale = if (startScale > 1.2f) 1f else currentDoubleTapZoom.coerceIn(1.5f, 4.5f)
                        val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
                        val targetOffset = if (targetScale == 1f) {
                            Offset.Zero
                        } else {
                            val dx = (center.x - tapPos.x) * (targetScale - 1f)
                            val dy = (center.y - tapPos.y) * (targetScale - 1f)
                            clampOffset(targetScale, dx, dy)
                        }
                        val startOffset = Offset(offsetX, offsetY)
                        scope.launch {
                            val anim = Animatable(0f)
                            anim.animateTo(1f, animationSpec = tween(durationMillis = 200)) {
                                val f = value
                                scale = startScale + (targetScale - startScale) * f
                                offsetX = startOffset.x + (targetOffset.x - startOffset.x) * f
                                offsetY = startOffset.y + (targetOffset.y - startOffset.y) * f
                            }
                        }
                    }
                )
            }
            .pointerInput(photoId) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    var unzoomedDx = 0f
                    var unzoomedDy = 0f
                    // 0 = undecided, 1 = horizontal (pager), 2 = vertical (EXIF sheet), 3 = zoomed/multi
                    var lockedAxis = 0

                    do {
                        val event = awaitPointerEvent()
                        val pointerCount = event.changes.count { it.pressed }
                        val activeChange = event.changes.firstOrNull { it.pressed }

                        if (pointerCount >= 2) {
                            if (lockedAxis == 2) {
                                currentOnVerticalDragEnd(0f)
                            }
                            lockedAxis = 3
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = false)
                            val newScale = (scale * zoomChange).coerceIn(1f, 4.5f)
                            val scaleRatio = if (scale > 0f) newScale / scale else 1f

                            val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
                            val focusShiftX = (centroid.x - center.x - offsetX) * (1f - scaleRatio)
                            val focusShiftY = (centroid.y - center.y - offsetY) * (1f - scaleRatio)

                            val clamped = clampOffset(
                                targetScale = newScale,
                                rawX = offsetX + panChange.x + focusShiftX,
                                rawY = offsetY + panChange.y + focusShiftY
                            )
                            scale = newScale
                            offsetX = clamped.x
                            offsetY = clamped.y
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (pointerCount == 1 && scale > 1.02f) {
                            if (lockedAxis == 2) {
                                currentOnVerticalDragEnd(0f)
                            }
                            lockedAxis = 3
                            val panChange = event.calculatePan()
                            val next = clampOffset(scale, offsetX + panChange.x, offsetY + panChange.y)
                            val movedHorizontally = abs(next.x - offsetX) > 0.5f
                            val verticalDominant = abs(panChange.y) > abs(panChange.x)
                            offsetX = next.x
                            offsetY = next.y
                            if (movedHorizontally || verticalDominant) {
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } else if (pointerCount == 1 && scale <= 1.02f) {
                            val panChange = event.calculatePan()
                            if (activeChange != null) {
                                velocityTracker.addPosition(activeChange.uptimeMillis, activeChange.position)
                            }

                            when (lockedAxis) {
                                0 -> {
                                    unzoomedDx += panChange.x
                                    unzoomedDy += panChange.y
                                    val absX = abs(unzoomedDx)
                                    val absY = abs(unzoomedDy)

                                    if (absX > touchSlop && absX >= absY) {
                                        lockedAxis = 1
                                    } else if (absY > touchSlop && absY > absX) {
                                        val draggingUp = unzoomedDy < 0f
                                        if (draggingUp || currentIsExifOpen) {
                                            lockedAxis = 2
                                            currentOnVerticalDragDelta(-unzoomedDy)
                                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                                        }
                                    }
                                }

                                2 -> {
                                    if (panChange.y != 0f) {
                                        currentOnVerticalDragDelta(-panChange.y)
                                    }
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    if (lockedAxis == 2) {
                        val velocityUp = -velocityTracker.calculateVelocity().y
                        currentOnVerticalDragEnd(velocityUp)
                    }
                }
            }
    ) {
        val base = baseImage
        if (base != null && containerSize.width > 0 && containerSize.height > 0) {
            val tile = highResTile
            Canvas(modifier = Modifier.fillMaxSize()) {
                val fitScale = min(
                    size.width / base.displayWidth.toFloat(),
                    size.height / base.displayHeight.toFloat()
                )
                val effectiveScale = fitScale * scale
                val drawnW = base.displayWidth * effectiveScale
                val drawnH = base.displayHeight * effectiveScale
                val left = (size.width - drawnW) / 2f + offsetX
                val top = (size.height - drawnH) / 2f + offsetY

                drawImage(
                    image = base.bitmap.asImageBitmap(),
                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                    dstSize = IntSize(drawnW.roundToInt().coerceAtLeast(1), drawnH.roundToInt().coerceAtLeast(1))
                )

                if (tile != null) {
                    val tileLeft = left + tile.displayRect.left * effectiveScale
                    val tileTop = top + tile.displayRect.top * effectiveScale
                    val tileW = tile.displayRect.width() * effectiveScale
                    val tileH = tile.displayRect.height() * effectiveScale
                    drawImage(
                        image = tile.bitmap.asImageBitmap(),
                        dstOffset = IntOffset(tileLeft.roundToInt(), tileTop.roundToInt()),
                        dstSize = IntSize(tileW.roundToInt().coerceAtLeast(1), tileH.roundToInt().coerceAtLeast(1))
                    )
                }
            }
        }
    }
}

private fun decodeBaseOverview(file: File): BaseDecodedImage? {
    if (!file.exists() || file.length() <= 0L) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val rotation = readRotationDegrees(file)
        var sampleSize = 1
        val longest = max(rawW, rawH)
        while (longest / (sampleSize * 2) >= 2048) {
            sampleSize *= 2
        }

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
            // Preserve embedded ICC profile ColorSpace (sRGB / Display P3 / AdobeRGB) automatically
        }
        val rawBmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val rotatedBmp = rotateBitmapIfNeeded(rawBmp, rotation)
        val dispW = if (rotation == 90 || rotation == 270) rawH else rawW
        val dispH = if (rotation == 90 || rotation == 270) rawW else rawH

        BaseDecodedImage(
            bitmap = rotatedBmp,
            rawWidth = rawW,
            rawHeight = rawH,
            displayWidth = dispW,
            displayHeight = dispH,
            rotationDegrees = rotation
        )
    }.getOrNull()
}

private fun decodeVisibleHighResRegion(
    file: File,
    base: BaseDecodedImage,
    containerWidth: Int,
    containerHeight: Int,
    scale: Float,
    offsetX: Float,
    offsetY: Float
): HighResRegionTile? {
    if (!file.exists()) return null
    return runCatching {
        val fitScale = min(
            containerWidth.toFloat() / base.displayWidth.toFloat(),
            containerHeight.toFloat() / base.displayHeight.toFloat()
        )
        val effectiveScale = fitScale * scale
        val drawnW = base.displayWidth * effectiveScale
        val drawnH = base.displayHeight * effectiveScale
        val imgLeftOnScreen = (containerWidth - drawnW) / 2f + offsetX
        val imgTopOnScreen = (containerHeight - drawnH) / 2f + offsetY

        val visLeft = ((0f - imgLeftOnScreen) / effectiveScale).roundToInt().coerceIn(0, base.displayWidth)
        val visTop = ((0f - imgTopOnScreen) / effectiveScale).roundToInt().coerceIn(0, base.displayHeight)
        val visRight = ((containerWidth - imgLeftOnScreen) / effectiveScale).roundToInt().coerceIn(0, base.displayWidth)
        val visBottom = ((containerHeight - imgTopOnScreen) / effectiveScale).roundToInt().coerceIn(0, base.displayHeight)

        if (visRight - visLeft < 16 || visBottom - visTop < 16) return null
        val displayRect = Rect(visLeft, visTop, visRight, visBottom)
        val rawRect = mapDisplayRectToRawRect(
            rect = displayRect,
            rawW = base.rawWidth,
            rawH = base.rawHeight,
            rotationDegrees = base.rotationDegrees
        )

        var regionSample = 1
        val maxRegionDim = max(rawRect.width(), rawRect.height())
        while (maxRegionDim / regionSample > 2500) {
            regionSample *= 2
        }

        val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(file.absolutePath)
        } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(file.absolutePath, false)
        } ?: return null

        val rawTile = try {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = regionSample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            decoder.decodeRegion(rawRect, opts)
        } finally {
            decoder.recycle()
        } ?: return null

        val orientedTile = rotateBitmapIfNeeded(rawTile, base.rotationDegrees)
        HighResRegionTile(bitmap = orientedTile, displayRect = displayRect)
    }.getOrNull()
}

private fun mapDisplayRectToRawRect(
    rect: Rect,
    rawW: Int,
    rawH: Int,
    rotationDegrees: Int
): Rect {
    val raw = when (rotationDegrees) {
        90 -> Rect(rect.top, rawH - rect.right, rect.bottom, rawH - rect.left)
        180 -> Rect(rawW - rect.right, rawH - rect.bottom, rawW - rect.left, rawH - rect.top)
        270 -> Rect(rawW - rect.bottom, rect.left, rawW - rect.top, rect.right)
        else -> Rect(rect.left, rect.top, rect.right, rect.bottom)
    }
    return Rect(
        raw.left.coerceIn(0, rawW - 1),
        raw.top.coerceIn(0, rawH - 1),
        raw.right.coerceIn(1, rawW),
        raw.bottom.coerceIn(1, rawH)
    )
}

private fun readRotationDegrees(file: File): Int {
    val orientation = runCatching {
        ExifInterface(file).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    return when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }
}

private fun rotateBitmapIfNeeded(bitmap: Bitmap, degrees: Int): Bitmap {
    if (degrees == 0) return bitmap
    val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
    return runCatching {
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        rotated
    }.getOrDefault(bitmap)
}
