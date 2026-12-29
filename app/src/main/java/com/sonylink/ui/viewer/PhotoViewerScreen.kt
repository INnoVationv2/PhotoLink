package com.sonylink.ui.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sonylink.core.model.FavoriteQuality
import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.model.TransportType
import com.sonylink.ui.MainViewModel
import com.sonylink.ui.ViewerSource
import com.sonylink.ui.album.BoxedMonoRow
import com.sonylink.ui.album.SlateBoxedList
import com.sonylink.ui.theme.SlateColors
import com.sonylink.ui.theme.SlateDeleteConfirmDialog
import com.sonylink.ui.theme.horizontalSafeCutoutPadding
import com.sonylink.ui.theme.slateClickable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

@Composable
fun PhotoViewerScreen(
    viewerSource: ViewerSource,
    photos: List<PhotoItem>,
    initialPhotoId: String,
    doubleTapZoomScale: Float,
    onBack: () -> Unit,
    onAutoLoadOriginal: (PhotoItem) -> Unit,
    onLoadOriginal: (PhotoItem) -> Unit,
    onToggleFavorite: (PhotoItem) -> Unit,
    onRestorePhoto: (PhotoItem) -> Unit,
    onSaveToGallery: (PhotoItem) -> Unit,
    onDeletePhoto: (PhotoItem) -> Unit,
    onPermanentDeletePhoto: (PhotoItem) -> Unit
) {
    val scope = rememberCoroutineScope()
    var sheetHeightPx by remember { mutableFloatStateOf(0f) }
    val exifRevealPx = remember { Animatable(0f) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val openProgress = if (sheetHeightPx > 0f) {
        (exifRevealPx.value / sheetHeightPx).coerceIn(0f, 1f)
    } else {
        0f
    }
    val isExifOpen = openProgress > 0.02f

    fun dragExifBy(deltaUpPx: Float) {
        if (sheetHeightPx <= 0f) return
        val next = ViewerPhysics.applyDragDelta(exifRevealPx.value, deltaUpPx, sheetHeightPx)
        scope.launch { exifRevealPx.snapTo(next) }
    }

    fun settleExifSheet(upwardVelocityPxPerSec: Float) {
        if (sheetHeightPx <= 0f) return
        val shouldOpen = ViewerPhysics.shouldSnapExifOpen(
            currentRevealPx = exifRevealPx.value,
            sheetHeightPx = sheetHeightPx,
            upwardVelocityPxPerSec = upwardVelocityPxPerSec
        )
        val target = if (shouldOpen) sheetHeightPx else 0f
        scope.launch {
            exifRevealPx.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                ),
                initialVelocity = upwardVelocityPxPerSec
            )
        }
    }

    fun animateExifOpen(open: Boolean) {
        if (sheetHeightPx <= 0f) return
        val target = if (open) sheetHeightPx else 0f
        scope.launch {
            exifRevealPx.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
        }
    }

    BackHandler {
        if (isExifOpen) {
            animateExifOpen(false)
        } else {
            onBack()
        }
    }

    if (photos.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val initialIndex = remember(initialPhotoId) {
        photos.indexOfFirst { it.id == initialPhotoId }.coerceAtLeast(0)
    }

    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceAtMost(photos.lastIndex),
        pageCount = { photos.size }
    )

    var immersiveMode by remember { mutableStateOf(false) }

    // Switch to pure neutral #000000 black in immersive mode for zero color-bias calibration
    val backdropColor by animateColorAsState(
        targetValue = if (immersiveMode && !isExifOpen) SlateColors.PureBlack else SlateColors.BgDeep,
        animationSpec = tween(durationMillis = 150),
        label = "viewerBackdrop"
    )

    val currentIndex = pagerState.currentPage.coerceIn(0, photos.lastIndex)
    val currentPhoto = photos[currentIndex]

    // Auto-load full-resolution JPEG in USB MTP mode upon opening or settling on a swiped photo.
    // Guarded by autoTriggeredIds so a failed transfer never loops infinitely.
    val autoTriggeredIds = remember { mutableSetOf<String>() }
    LaunchedEffect(currentPhoto.id, pagerState.isScrollInProgress) {
        if (pagerState.isScrollInProgress) return@LaunchedEffect
        if (ViewerPhysics.shouldAutoLoadOriginal(currentPhoto, autoTriggeredIds)) {
            if (currentPhoto.id != initialPhotoId) {
                delay(80L)
            }
            autoTriggeredIds.add(currentPhoto.id)
            onAutoLoadOriginal(currentPhoto)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backdropColor)
    ) {
        // Photo lifts smoothly upward in sync with the EXIF sheet reveal like native Android Gallery
        HorizontalPager(
            state = pagerState,
            key = { page -> photos[page].id },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = -openProgress * (sheetHeightPx * 0.40f)
                },
            beyondViewportPageCount = 1
        ) { page ->
            val item = photos[page]
            TiledHighResImage(
                photoId = item.id,
                imagePath = item.bestDisplayPath,
                doubleTapZoomScale = doubleTapZoomScale,
                isExifSheetOpen = isExifOpen,
                onSingleTap = {
                    if (isExifOpen) {
                        animateExifOpen(false)
                    } else {
                        immersiveMode = !immersiveMode
                    }
                },
                onVerticalDragDelta = { deltaUp ->
                    if (deltaUp > 0f) immersiveMode = false
                    dragExifBy(deltaUp)
                },
                onVerticalDragEnd = { velocityUp ->
                    settleExifSheet(velocityUp)
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Top floating header bar (clean filename + index + optional info icon; EXIF hidden until swipe-up)
        AnimatedVisibility(
            visible = !immersiveMode,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateColors.SurfaceBar.copy(alpha = 0.92f))
                    .statusBarsPadding()
                    .horizontalSafeCutoutPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .slateClickable(onClick = onBack),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(SlateColors.SurfaceChip)
                                    .border(1.dp, SlateColors.BorderSubtle, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = "返回",
                                    tint = SlateColors.TextStrong,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        Text(
                            text = currentPhoto.fileName,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SlateColors.TextStrong,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )

                        if (viewerSource == ViewerSource.ALBUM_DELETED) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "已删除",
                                fontSize = 10.sp,
                                color = SlateColors.TextMuted,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(SlateColors.SurfaceChip)
                                    .border(1.dp, SlateColors.BorderSubtle, RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${currentIndex + 1} / ${photos.size}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = SlateColors.TextCode,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(SlateColors.SurfaceChip)
                                .border(1.dp, SlateColors.BorderSubtle, RoundedCornerShape(999.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )

                        // Circular ghost info toggle (handy when image is zoomed in >1x)
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .slateClickable { animateExifOpen(!isExifOpen) },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(if (isExifOpen) SlateColors.SurfaceSelected else SlateColors.SurfaceChip)
                                    .border(
                                        width = 1.dp,
                                        color = if (isExifOpen) SlateColors.BorderAccentMuted else SlateColors.BorderSubtle,
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Info,
                                    contentDescription = "拍摄参数",
                                    tint = if (isExifOpen) SlateColors.Accent else SlateColors.TextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            }
        }

        // Bottom floating action bar fades and shifts smoothly as EXIF sheet is pulled up
        AnimatedVisibility(
            visible = !immersiveMode,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            val barInteractive = openProgress < 0.4f
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .horizontalSafeCutoutPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .graphicsLayer {
                        alpha = (1f - openProgress * 2.4f).coerceIn(0f, 1f)
                        translationY = openProgress * 28f
                    }
                    .clip(RoundedCornerShape(8.dp))
                    .background(SlateColors.SurfaceBar.copy(alpha = 0.94f))
                    .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
                    .exifVerticalDrag(
                        enabled = barInteractive,
                        allowDragDown = false,
                        onDeltaUp = { deltaUp ->
                            if (deltaUp > 0f) immersiveMode = false
                            dragExifBy(deltaUp)
                        },
                        onDragEnd = { velocityUp ->
                            settleExifSheet(velocityUp)
                        }
                    )
            ) {
                if (currentPhoto.originalStatus == OriginalStatus.DOWNLOADING) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = SlateColors.Accent,
                        trackColor = SlateColors.SurfaceChip
                    )
                }

                // Subtle upward pull pill indicator at top of bottom bar (like Android Gallery)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(28.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(SlateColors.BorderCard)
                    )
                }

                // Uniform 42dp action buttons: 原图 | 收藏 | 保存 | 删除
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val (origText, origHighlight, origClickable) = when (currentPhoto.originalStatus) {
                        OriginalStatus.NOT_DOWNLOADED -> Triple("显示原图", true, true)
                        OriginalStatus.DOWNLOADING -> Triple("加载中…", true, false)
                        OriginalStatus.READY -> Triple("已就绪", false, false)
                        OriginalStatus.PREVIEW_2M -> Triple("2M 预览", false, false)
                    }

                    ViewerActionButton(
                        icon = Icons.Outlined.HighQuality,
                        text = origText,
                        accentColor = if (origHighlight) SlateColors.Accent else SlateColors.TextMuted,
                        borderColor = if (origHighlight) SlateColors.BorderAccentMuted else SlateColors.BorderSubtle,
                        backgroundColor = if (origHighlight) SlateColors.SurfaceSelected else SlateColors.SurfaceChip,
                        enabled = barInteractive && origClickable,
                        onClick = { onLoadOriginal(currentPhoto) },
                        modifier = Modifier.weight(1.12f)
                    )

                    if (viewerSource == ViewerSource.ALBUM_DELETED) {
                        ViewerActionButton(
                            icon = Icons.Outlined.RestoreFromTrash,
                            text = "恢复",
                            accentColor = SlateColors.Accent,
                            borderColor = SlateColors.BorderAccentMuted,
                            backgroundColor = SlateColors.SurfaceSelected,
                            enabled = barInteractive,
                            onClick = { onRestorePhoto(currentPhoto) },
                            modifier = Modifier.weight(0.96f)
                        )
                    } else {
                        val favLabel = if (currentPhoto.isFavorite) "已收藏" else "收藏"

                        ViewerActionButton(
                            icon = if (currentPhoto.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            text = favLabel,
                            accentColor = if (currentPhoto.isFavorite) SlateColors.Heart else SlateColors.TextPrimary,
                            borderColor = if (currentPhoto.isFavorite) SlateColors.Heart.copy(alpha = 0.55f) else SlateColors.BorderCard,
                            backgroundColor = SlateColors.SurfaceChip,
                            enabled = barInteractive,
                            onClick = { onToggleFavorite(currentPhoto) },
                            modifier = Modifier.weight(0.96f)
                        )
                    }

                    ViewerActionButton(
                        icon = Icons.Outlined.Download,
                        text = "保存",
                        accentColor = SlateColors.TextPrimary,
                        borderColor = SlateColors.BorderCard,
                        backgroundColor = SlateColors.SurfaceChip,
                        enabled = barInteractive,
                        onClick = { onSaveToGallery(currentPhoto) },
                        modifier = Modifier.weight(0.88f)
                    )

                    // Destructive archetype: neutral chip surface, coral-tinted icon only (DESIGN.md §4.6)
                    val isPermanent = viewerSource == ViewerSource.ALBUM_DELETED
                    ViewerActionButton(
                        icon = Icons.Outlined.DeleteOutline,
                        text = if (isPermanent) "彻底删除" else "删除",
                        iconTint = SlateColors.Heart,
                        accentColor = SlateColors.TextPrimary,
                        borderColor = SlateColors.BorderCard,
                        backgroundColor = SlateColors.SurfaceChip,
                        enabled = barInteractive,
                        onClick = {
                            if (viewerSource == ViewerSource.ALBUM) {
                                onDeletePhoto(currentPhoto)
                            } else {
                                showDeleteConfirm = true
                            }
                        },
                        modifier = Modifier.weight(if (isPermanent) 1.06f else 0.88f)
                    )
                }
            }
        }

        // Always-composed, pre-measured EXIF sheet translated smoothly 1:1 with the finger
        SwipeUpExifSheet(
            photo = currentPhoto,
            isInteractive = isExifOpen,
            onVerticalDragDelta = { dragExifBy(it) },
            onVerticalDragEnd = { settleExifSheet(it) },
            onDismiss = { animateExifOpen(false) },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { size ->
                    if (size.height > 0) {
                        sheetHeightPx = size.height.toFloat()
                    }
                }
                .graphicsLayer {
                    translationY = if (sheetHeightPx > 0f) {
                        sheetHeightPx - exifRevealPx.value
                    } else {
                        10_000f
                    }
                    alpha = if (sheetHeightPx > 0f && exifRevealPx.value > 0.5f) 1f else 0f
                }
        )
    }

    if (showDeleteConfirm) {
        val isFav = viewerSource == ViewerSource.FAVORITES
        SlateDeleteConfirmDialog(
            title = if (isFav) "从收藏夹删除 ${currentPhoto.fileName}？" else "彻底删除 ${currentPhoto.fileName}？",
            description = if (isFav) {
                "该照片将从本地离线收藏夹中移除"
            } else {
                "将清除本地缓存并保留在黑名单中；若相机仍保留此文件，下次连接会直接归入「已删除」栏（已收藏副本不受影响）"
            },
            confirmLabel = if (isFav) "删除" else "彻底删除",
            onConfirm = {
                showDeleteConfirm = false
                if (isFav) {
                    onDeletePhoto(currentPhoto)
                } else {
                    onPermanentDeletePhoto(currentPhoto)
                }
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

/**
 * Reusable 1:1 vertical drag tracker with VelocityTracker and system touchSlop
 * shared by both the bottom action bar and the EXIF drawer itself.
 */
private fun Modifier.exifVerticalDrag(
    enabled: Boolean,
    allowDragDown: Boolean,
    onDeltaUp: (Float) -> Unit,
    onDragEnd: (Float) -> Unit
): Modifier = composed {
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val currentEnabled by rememberUpdatedState(enabled)
    val currentAllowDragDown by rememberUpdatedState(allowDragDown)
    val currentOnDeltaUp by rememberUpdatedState(onDeltaUp)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)

    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!currentEnabled) return@awaitEachGesture

            val velocityTracker = VelocityTracker()
            velocityTracker.addPosition(down.uptimeMillis, down.position)
            var totalDx = 0f
            var totalDy = 0f
            var lockedVertical = false
            var cancelled = false

            do {
                val event = awaitPointerEvent()
                val activeChange = event.changes.firstOrNull { it.pressed }
                val pan = event.calculatePan()
                if (activeChange != null) {
                    velocityTracker.addPosition(activeChange.uptimeMillis, activeChange.position)
                }

                if (!lockedVertical && !cancelled) {
                    totalDx += pan.x
                    totalDy += pan.y
                    val absX = abs(totalDx)
                    val absY = abs(totalDy)
                    if (absX > touchSlop && absX >= absY) {
                        cancelled = true
                    } else if (absY > touchSlop && absY > absX) {
                        val draggingUp = totalDy < 0f
                        if (draggingUp || currentAllowDragDown) {
                            lockedVertical = true
                            currentOnDeltaUp(-totalDy)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else {
                            cancelled = true
                        }
                    }
                } else if (lockedVertical) {
                    if (pan.y != 0f) {
                        currentOnDeltaUp(-pan.y)
                    }
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            } while (event.changes.any { it.pressed })

            if (lockedVertical) {
                val velocityUp = -velocityTracker.calculateVelocity().y
                currentOnDragEnd(velocityUp)
            }
        }
    }
}

@Composable
private fun SwipeUpExifSheet(
    photo: PhotoItem,
    isInteractive: Boolean,
    onVerticalDragDelta: (Float) -> Unit,
    onVerticalDragEnd: (Float) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
            .background(SlateColors.SurfaceCard.copy(alpha = 0.97f))
            .border(
                width = 1.dp,
                color = SlateColors.BorderCard,
                shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
            )
            .exifVerticalDrag(
                enabled = isInteractive,
                allowDragDown = true,
                onDeltaUp = onVerticalDragDelta,
                onDragEnd = onVerticalDragEnd
            )
            .navigationBarsPadding()
            .horizontalSafeCutoutPadding()
            .padding(horizontal = 18.dp)
            .padding(top = 10.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Drag handle pill
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(SlateColors.BorderCard)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "拍摄参数",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SlateColors.TextStrong
                )
                Text(
                    text = photo.fileName,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = SlateColors.TextMuted
                )
            }

            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(SlateColors.SurfaceChip)
                    .border(1.dp, SlateColors.BorderSubtle, CircleShape)
                    .slateClickable(enabled = isInteractive, onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "收起拍摄参数",
                    tint = SlateColors.TextPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // 4-cell camera exposure parameter strip: 焦段 | 光圈 | 快门 | ISO
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ExposureStatCell(
                label = "焦段",
                value = photo.exif.focalLength ?: "--",
                modifier = Modifier.weight(1f)
            )
            ExposureStatCell(
                label = "光圈",
                value = photo.exif.aperture ?: "--",
                modifier = Modifier.weight(1f)
            )
            ExposureStatCell(
                label = "快门",
                value = photo.exif.shutterSpeed ?: "--",
                modifier = Modifier.weight(1f)
            )
            ExposureStatCell(
                label = "感光度",
                value = photo.exif.iso?.removePrefix("ISO ") ?: "--",
                modifier = Modifier.weight(1f)
            )
        }

        // Detailed metadata BoxedList
        SlateBoxedList {
            BoxedMonoRow(
                label = "拍摄时间",
                value = photo.exif.capturedAtText ?: "未知"
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            val resolutionText = if (photo.exif.width > 0 && photo.exif.height > 0) {
                val mp = (photo.exif.width.toDouble() * photo.exif.height.toDouble()) / 1_000_000.0
                String.format(Locale.US, "%d × %d (%.1f MP)", photo.exif.width, photo.exif.height, mp)
            } else {
                "待读取原图"
            }
            BoxedMonoRow(
                label = "像素尺寸",
                value = resolutionText
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            BoxedMonoRow(
                label = "色彩空间",
                value = photo.exif.colorSpaceLabel ?: "sRGB"
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            val qualityDesc = when {
                photo.isFavorite && photo.favoriteQuality == FavoriteQuality.ORIGINAL -> "已收藏完整原图"
                photo.isFavorite && photo.favoriteQuality == FavoriteQuality.THUMBNAIL -> "已收藏缩略图"
                photo.originalStatus == OriginalStatus.READY -> "原图已就绪"
                photo.originalStatus == OriginalStatus.PREVIEW_2M -> "2M 无线预览图"
                else -> "缩略图缓存"
            }
            val sizePrefix = if (photo.fileSizeBytes > 0L) {
                "${MainViewModel.formatBytes(photo.fileSizeBytes)} · "
            } else {
                ""
            }
            BoxedMonoRow(
                label = "文件状态",
                value = "$sizePrefix$qualityDesc"
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            BoxedMonoRow(
                label = "传输来源",
                value = when (photo.sourceType) {
                    TransportType.USB_MTP -> "USB-C 有线 (MTP)"
                    TransportType.WIFI_FTP -> "无线 Wi-Fi (FTP)"
                    TransportType.WIFI_PTPIP -> "无线 Wi-Fi (PTP/IP)"
                }
            )
        }
    }
}

@Composable
private fun ExposureStatCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(SlateColors.BgDeep)
            .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
            .padding(vertical = 10.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = SlateColors.TextMuted
        )
        Text(
            text = value,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = SlateColors.TextCode,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ViewerActionButton(
    icon: ImageVector,
    text: String,
    accentColor: Color,
    borderColor: Color,
    backgroundColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconTint: Color = accentColor
) {
    Row(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(backgroundColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .slateClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = text,
            tint = iconTint,
            modifier = Modifier.size(15.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = text,
            fontSize = 12.sp,
            color = accentColor,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
