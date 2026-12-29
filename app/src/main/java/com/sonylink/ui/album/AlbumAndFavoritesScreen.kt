package com.sonylink.ui.album

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.sonylink.core.model.ConnectionState
import com.sonylink.core.model.FavoriteQuality
import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoItem
import com.sonylink.data.cache.CacheQuotaManager
import com.sonylink.ui.MainTab
import com.sonylink.ui.SelectionScope
import com.sonylink.ui.SonyLinkUiState
import com.sonylink.ui.ViewerSource
import com.sonylink.ui.theme.SlateColors
import com.sonylink.ui.theme.SlateDeleteConfirmDialog
import com.sonylink.ui.theme.horizontalSafeCutoutPadding
import com.sonylink.ui.theme.slateClickable
import com.sonylink.ui.theme.slateCombinedClickable
import java.io.File

@Composable
fun AlbumAndFavoritesScreen(
    uiState: SonyLinkUiState,
    onSelectTab: (MainTab) -> Unit,
    onPhotoClick: (ViewerSource, String) -> Unit,
    onToggleDeletedSection: () -> Unit,
    onEnterSelectionMode: (SelectionScope, String) -> Unit,
    onTogglePhotoSelection: (String) -> Unit,
    onToggleSelectAll: () -> Unit,
    onExitSelectionMode: () -> Unit,
    onSoftDeleteSelectedPhotos: () -> Unit,
    onRestoreSelectedDeletedPhotos: () -> Unit,
    onPermanentDeleteSelectedDeletedPhotos: () -> Unit,
    onDeleteSelectedFavoritePhotos: () -> Unit,
    onOpenGuideSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit,
    onRetryConnection: () -> Unit
) {
    BackHandler(enabled = uiState.isSelectionMode) {
        onExitSelectionMode()
    }

    var showBatchDeleteConfirm by remember { mutableStateOf(false) }

    val selectionScope = uiState.selectionScope
    val currentScopePhotos = when (selectionScope) {
        SelectionScope.ALBUM_NORMAL -> uiState.albumPhotos
        SelectionScope.ALBUM_DELETED -> uiState.deletedAlbumPhotos
        SelectionScope.FAVORITES -> uiState.favoritePhotos
        null -> emptyList()
    }
    val allSelected = currentScopePhotos.isNotEmpty() &&
        uiState.selectedPhotoIds.size == currentScopePhotos.size

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateColors.BgPrimary)
    ) {
        if (uiState.isSelectionMode && selectionScope != null) {
            SlateSelectionTopBar(
                selectedCount = uiState.selectedPhotoIds.size,
                scopeLabel = when (selectionScope) {
                    SelectionScope.ALBUM_DELETED -> "已删除"
                    SelectionScope.FAVORITES -> "收藏夹"
                    SelectionScope.ALBUM_NORMAL -> null
                },
                allSelected = allSelected,
                onToggleSelectAll = onToggleSelectAll,
                onCancelSelection = onExitSelectionMode
            )
        } else {
            SlateTopBar(
                connectionState = uiState.connectionState,
                onStatusClick = onOpenGuideSheet,
                onSettingsClick = onOpenSettingsSheet
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when (uiState.activeTab) {
                MainTab.ALBUM -> {
                    if (uiState.albumPhotos.isEmpty() && uiState.deletedAlbumPhotos.isEmpty()) {
                        EmptyAlbumGuideCard(
                            connectionState = uiState.connectionState,
                            onOpenSetupSheet = onOpenGuideSheet,
                            onRetryConnection = onRetryConnection
                        )
                    } else {
                        AlbumWithDeletedGrid(
                            normalPhotos = uiState.albumPhotos,
                            deletedPhotos = uiState.deletedAlbumPhotos,
                            isDeletedExpanded = uiState.isDeletedSectionExpanded,
                            columns = uiState.settings.gridColumns,
                            selectionScope = selectionScope,
                            selectedPhotoIds = uiState.selectedPhotoIds,
                            showFilenameFooter = uiState.settings.showFileNameInAlbumGrid,
                            onToggleDeletedExpanded = onToggleDeletedSection,
                            onNormalPhotoClick = { photo -> onPhotoClick(ViewerSource.ALBUM, photo.id) },
                            onDeletedPhotoClick = { photo -> onPhotoClick(ViewerSource.ALBUM_DELETED, photo.id) },
                            onEnterSelectionMode = onEnterSelectionMode,
                            onTogglePhotoSelection = onTogglePhotoSelection
                        )
                    }
                }

                MainTab.FAVORITES -> {
                    if (uiState.favoritePhotos.isEmpty()) {
                        EmptyFavoritesCard()
                    } else {
                        PhotoGrid(
                            photos = uiState.favoritePhotos,
                            columns = uiState.settings.gridColumns,
                            isSelectionMode = selectionScope == SelectionScope.FAVORITES,
                            selectedPhotoIds = uiState.selectedPhotoIds,
                            showFilenameFooter = true,
                            showFavoriteQualityTag = true,
                            onPhotoClick = { photo -> onPhotoClick(ViewerSource.FAVORITES, photo.id) },
                            onEnterSelectionMode = { id -> onEnterSelectionMode(SelectionScope.FAVORITES, id) },
                            onTogglePhotoSelection = onTogglePhotoSelection
                        )
                    }
                }
            }
        }

        if (uiState.isSelectionMode && selectionScope != null) {
            SlateBatchActionBar(
                selectionScope = selectionScope,
                selectedCount = uiState.selectedPhotoIds.size,
                onSoftDeleteClick = onSoftDeleteSelectedPhotos,
                onRestoreClick = onRestoreSelectedDeletedPhotos,
                onPermanentOrFavoriteDeleteClick = {
                    if (uiState.selectedPhotoIds.isNotEmpty()) {
                        showBatchDeleteConfirm = true
                    }
                }
            )
        } else {
            SlateBottomNavBar(
                activeTab = uiState.activeTab,
                albumCount = uiState.albumPhotos.size,
                favoritesCount = uiState.favoritePhotos.size,
                onSelectTab = onSelectTab
            )
        }
    }

    if (showBatchDeleteConfirm && selectionScope != null) {
        val count = uiState.selectedPhotoIds.size
        val isFav = selectionScope == SelectionScope.FAVORITES
        SlateDeleteConfirmDialog(
            title = if (isFav) "从收藏夹删除 $count 张照片？" else "彻底删除选中的 $count 张照片？",
            description = if (isFav) {
                "所选照片将从本地离线收藏夹中永久移除"
            } else {
                "将清除本地缓存并保留在黑名单中；若相机仍保留这些文件，下次连接会直接归入「已删除」栏（已收藏副本不受影响）"
            },
            confirmLabel = if (isFav) "删除 ($count)" else "彻底删除 ($count)",
            onConfirm = {
                showBatchDeleteConfirm = false
                if (isFav) {
                    onDeleteSelectedFavoritePhotos()
                } else {
                    onPermanentDeleteSelectedDeletedPhotos()
                }
            },
            onDismiss = { showBatchDeleteConfirm = false }
        )
    }
}

@Composable
private fun SlateTopBar(
    connectionState: ConnectionState,
    onStatusClick: () -> Unit,
    onSettingsClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateColors.SurfaceBar)
            .statusBarsPadding()
            .horizontalSafeCutoutPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "SonyLink",
                    style = MaterialTheme.typography.titleMedium,
                    color = SlateColors.TextStrong
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "A7C II",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = SlateColors.TextMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(SlateColors.SurfaceChip)
                        .border(1.dp, SlateColors.BorderSubtle, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ConnectionStatusPill(
                    state = connectionState,
                    onClick = onStatusClick
                )

                // Circular ghost icon button with 40dp touch target (DESIGN.md §4.5 & §7)
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .slateClickable(onClick = onSettingsClick),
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
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = "连接与缓存设置",
                            tint = SlateColors.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
    }
}

@Composable
private fun SlateSelectionTopBar(
    selectedCount: Int,
    scopeLabel: String?,
    allSelected: Boolean,
    onToggleSelectAll: () -> Unit,
    onCancelSelection: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateColors.SurfaceBar)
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .slateClickable(onClick = onCancelSelection),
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
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "退出选择",
                            tint = SlateColors.TextStrong,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (selectedCount > 0) "已选择 $selectedCount 张" else "点击照片进行选择",
                    style = MaterialTheme.typography.titleMedium,
                    color = SlateColors.TextStrong
                )
                if (scopeLabel != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = scopeLabel,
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

            Box(
                modifier = Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(SlateColors.SurfaceChip)
                    .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(999.dp))
                    .slateClickable(onClick = onToggleSelectAll)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (allSelected) "取消全选" else "全选",
                    fontSize = 12.sp,
                    color = SlateColors.TextPrimary,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
    }
}

@Composable
private fun SlateBatchActionBar(
    selectionScope: SelectionScope,
    selectedCount: Int,
    onSoftDeleteClick: () -> Unit,
    onRestoreClick: () -> Unit,
    onPermanentOrFavoriteDeleteClick: () -> Unit
) {
    val enabled = selectedCount > 0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateColors.SurfaceBar)
            .navigationBarsPadding()
            .horizontalSafeCutoutPadding()
    ) {
        HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            when (selectionScope) {
                SelectionScope.ALBUM_NORMAL -> {
                    Text(
                        text = "可随时在「已删除」中恢复",
                        fontSize = 12.sp,
                        color = SlateColors.TextMuted
                    )
                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (enabled) SlateColors.SurfaceChip else SlateColors.BgDeep)
                            .border(
                                width = 1.dp,
                                color = if (enabled) SlateColors.BorderCard else SlateColors.BorderSubtle,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .slateClickable(enabled = enabled, onClick = onSoftDeleteClick)
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "移至已删除",
                            tint = if (enabled) SlateColors.Heart else SlateColors.TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (enabled) "移至已删除 ($selectedCount)" else "移至已删除",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (enabled) SlateColors.TextStrong else SlateColors.TextMuted
                        )
                    }
                }

                SelectionScope.ALBUM_DELETED -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (enabled) SlateColors.SurfaceSelected else SlateColors.BgDeep)
                                .border(
                                    width = 1.dp,
                                    color = if (enabled) SlateColors.BorderAccentMuted else SlateColors.BorderSubtle,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .slateClickable(enabled = enabled, onClick = onRestoreClick),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestoreFromTrash,
                                contentDescription = "恢复所选",
                                tint = if (enabled) SlateColors.Accent else SlateColors.TextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (enabled) "恢复 ($selectedCount)" else "恢复",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (enabled) SlateColors.Accent else SlateColors.TextMuted
                            )
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (enabled) SlateColors.SurfaceChip else SlateColors.BgDeep)
                                .border(
                                    width = 1.dp,
                                    color = if (enabled) SlateColors.Heart.copy(alpha = 0.55f) else SlateColors.BorderSubtle,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .slateClickable(enabled = enabled, onClick = onPermanentOrFavoriteDeleteClick),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "彻底删除所选",
                                tint = if (enabled) SlateColors.Heart else SlateColors.TextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (enabled) "彻底删除 ($selectedCount)" else "彻底删除",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (enabled) SlateColors.TextStrong else SlateColors.TextMuted
                            )
                        }
                    }
                }

                SelectionScope.FAVORITES -> {
                    Text(
                        text = "从收藏夹批量移除",
                        fontSize = 12.sp,
                        color = SlateColors.TextMuted
                    )
                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (enabled) SlateColors.SurfaceChip else SlateColors.BgDeep)
                            .border(
                                width = 1.dp,
                                color = if (enabled) SlateColors.Heart.copy(alpha = 0.55f) else SlateColors.BorderSubtle,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .slateClickable(enabled = enabled, onClick = onPermanentOrFavoriteDeleteClick)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "删除所选",
                            tint = if (enabled) SlateColors.Heart else SlateColors.TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (enabled) "删除 ($selectedCount)" else "删除",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (enabled) SlateColors.TextStrong else SlateColors.TextMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusPill(
    state: ConnectionState,
    onClick: () -> Unit
) {
    val (dotColor, label) = when (state) {
        is ConnectionState.ConnectedUsb -> SlateColors.OnlineMint to "USB 已连接"
        is ConnectionState.ConnectedWifi -> SlateColors.OnlineMint to "Wi-Fi 已连接"
        is ConnectionState.Waiting -> SlateColors.Accent to "等待相机"
        is ConnectionState.Hibernated -> SlateColors.TextMuted to "省电待机"
    }

    Row(
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(SlateColors.SurfaceChip)
            .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(999.dp))
            .slateClickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            color = SlateColors.TextCode,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun AlbumWithDeletedGrid(
    normalPhotos: List<PhotoItem>,
    deletedPhotos: List<PhotoItem>,
    isDeletedExpanded: Boolean,
    columns: Int,
    selectionScope: SelectionScope?,
    selectedPhotoIds: Set<String>,
    showFilenameFooter: Boolean,
    onToggleDeletedExpanded: () -> Unit,
    onNormalPhotoClick: (PhotoItem) -> Unit,
    onDeletedPhotoClick: (PhotoItem) -> Unit,
    onEnterSelectionMode: (SelectionScope, String) -> Unit,
    onTogglePhotoSelection: (String) -> Unit
) {
    val isNormalSelecting = selectionScope == SelectionScope.ALBUM_NORMAL
    val isDeletedSelecting = selectionScope == SelectionScope.ALBUM_DELETED

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceIn(2, 4)),
        modifier = Modifier
            .fillMaxSize()
            .horizontalSafeCutoutPadding(),
        contentPadding = PaddingValues(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (normalPhotos.isNotEmpty()) {
            items(items = normalPhotos, key = { "normal_${it.id}" }) { photo ->
                PhotoGridTile(
                    photo = photo,
                    isSelectionMode = isNormalSelecting,
                    isSelected = isNormalSelecting && (photo.id in selectedPhotoIds),
                    showFilenameFooter = showFilenameFooter,
                    showFavoriteQualityTag = false,
                    onClick = {
                        when (selectionScope) {
                            SelectionScope.ALBUM_NORMAL -> onTogglePhotoSelection(photo.id)
                            SelectionScope.ALBUM_DELETED -> Unit
                            else -> onNormalPhotoClick(photo)
                        }
                    },
                    onLongClick = {
                        when (selectionScope) {
                            null -> onEnterSelectionMode(SelectionScope.ALBUM_NORMAL, photo.id)
                            SelectionScope.ALBUM_NORMAL -> onTogglePhotoSelection(photo.id)
                            else -> Unit
                        }
                    }
                )
            }
        } else {
            item(key = "normal_empty_hint", span = { GridItemSpan(maxLineSpan) }) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "暂无正常照片",
                        fontSize = 13.sp,
                        color = SlateColors.TextMuted
                    )
                }
            }
        }

        if (deletedPhotos.isNotEmpty()) {
            item(key = "deleted_section_header", span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 10.dp)
                        .height(46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SlateColors.SurfaceCard)
                        .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
                        .slateClickable(onClick = onToggleDeletedExpanded)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (isDeletedExpanded) {
                                Icons.Outlined.KeyboardArrowUp
                            } else {
                                Icons.Outlined.KeyboardArrowDown
                            },
                            contentDescription = if (isDeletedExpanded) "收起已删除" else "展开已删除",
                            tint = SlateColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "已删除",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = SlateColors.TextPrimary
                        )
                        Text(
                            text = deletedPhotos.size.toString(),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = SlateColors.TextCode,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(SlateColors.SurfaceChip)
                                .border(1.dp, SlateColors.BorderSubtle, RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }

                    Text(
                        text = if (isDeletedExpanded) "收起" else "展开",
                        fontSize = 12.sp,
                        color = SlateColors.TextMuted
                    )
                }
            }

            if (isDeletedExpanded) {
                items(items = deletedPhotos, key = { "deleted_${it.id}" }) { photo ->
                    PhotoGridTile(
                        photo = photo,
                        isSelectionMode = isDeletedSelecting,
                        isSelected = isDeletedSelecting && (photo.id in selectedPhotoIds),
                        showFilenameFooter = showFilenameFooter,
                        showFavoriteQualityTag = false,
                        onClick = {
                            when (selectionScope) {
                                SelectionScope.ALBUM_DELETED -> onTogglePhotoSelection(photo.id)
                                SelectionScope.ALBUM_NORMAL -> Unit
                                else -> onDeletedPhotoClick(photo)
                            }
                        },
                        onLongClick = {
                            when (selectionScope) {
                                null -> onEnterSelectionMode(SelectionScope.ALBUM_DELETED, photo.id)
                                SelectionScope.ALBUM_DELETED -> onTogglePhotoSelection(photo.id)
                                else -> Unit
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotoGrid(
    photos: List<PhotoItem>,
    columns: Int,
    isSelectionMode: Boolean,
    selectedPhotoIds: Set<String>,
    showFilenameFooter: Boolean,
    showFavoriteQualityTag: Boolean,
    onPhotoClick: (PhotoItem) -> Unit,
    onEnterSelectionMode: (String) -> Unit,
    onTogglePhotoSelection: (String) -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceIn(2, 4)),
        modifier = Modifier
            .fillMaxSize()
            .horizontalSafeCutoutPadding(),
        contentPadding = PaddingValues(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        items(items = photos, key = { it.id }) { photo ->
            val isSelected = isSelectionMode && (photo.id in selectedPhotoIds)
            PhotoGridTile(
                photo = photo,
                isSelectionMode = isSelectionMode,
                isSelected = isSelected,
                showFilenameFooter = showFilenameFooter,
                showFavoriteQualityTag = showFavoriteQualityTag,
                onClick = {
                    if (isSelectionMode) {
                        onTogglePhotoSelection(photo.id)
                    } else {
                        onPhotoClick(photo)
                    }
                },
                onLongClick = {
                    if (!isSelectionMode) {
                        onEnterSelectionMode(photo.id)
                    } else {
                        onTogglePhotoSelection(photo.id)
                    }
                }
            )
        }
    }
}

@Composable
private fun PhotoGridTile(
    photo: PhotoItem,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    showFilenameFooter: Boolean,
    showFavoriteQualityTag: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val displayFile = remember(photo.id, photo.thumbnailPath, photo.originalPath, photo.originalStatus) {
        listOfNotNull(photo.thumbnailPath, photo.originalPath)
            .map(::File)
            .firstOrNull { CacheQuotaManager.isValidJpegFile(it) }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(SlateColors.BgDeep)
            .border(
                width = if (isSelected) 2.dp else 0.5.dp,
                color = if (isSelected) SlateColors.Accent else SlateColors.BorderSubtle
            )
            .slateCombinedClickable(
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
                onClick = onClick
            )
    ) {
        if (displayFile != null) {
            val cacheKey = "${photo.id}_${displayFile.name}_${displayFile.length()}_${displayFile.lastModified()}"
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(displayFile)
                    .memoryCacheKey(cacheKey)
                    .diskCacheKey(cacheKey)
                    .crossfade(120)
                    .build(),
                contentDescription = photo.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(SlateColors.BgDeep.copy(alpha = 0.32f))
            )
        }

        if (isSelectionMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) SlateColors.Accent else SlateColors.BgDeep.copy(alpha = 0.58f)
                    )
                    .border(
                        width = 1.5.dp,
                        color = if (isSelected) SlateColors.Accent else SlateColors.TextStrong.copy(alpha = 0.72f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "已选中",
                        tint = SlateColors.BgDeep,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        if (photo.isFavorite) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(SlateColors.BgDeep.copy(alpha = 0.76f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Favorite,
                    contentDescription = "已收藏",
                    tint = SlateColors.Heart,
                    modifier = Modifier.size(12.dp)
                )
            }
        } else if (photo.originalStatus == OriginalStatus.READY) {
            Text(
                text = "HD",
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                color = SlateColors.TextCode,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(SlateColors.BgDeep.copy(alpha = 0.78f))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        }

        if (showFilenameFooter) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, SlateColors.BgDeep.copy(alpha = 0.88f))
                        )
                    )
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = photo.fileName,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = SlateColors.TextCode,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (showFavoriteQualityTag) {
                    Spacer(modifier = Modifier.width(4.dp))
                    val isOrig = photo.favoriteQuality == FavoriteQuality.ORIGINAL
                    Text(
                        text = if (isOrig) "ORIG" else "PREV",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        color = if (isOrig) SlateColors.Accent else SlateColors.TextMuted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(SlateColors.SurfaceChip.copy(alpha = 0.9f))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyAlbumGuideCard(
    connectionState: ConnectionState,
    onOpenSetupSheet: () -> Unit,
    onRetryConnection: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .horizontalSafeCutoutPadding()
            .padding(22.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(SlateColors.SurfaceCard)
                .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
                .padding(20.dp)
        ) {
            Text(
                text = when (connectionState) {
                    is ConnectionState.ConnectedUsb -> "已连接 USB 相机"
                    is ConnectionState.ConnectedWifi -> "无线已就绪"
                    else -> "等待连接 Sony A7C II"
                },
                style = MaterialTheme.typography.titleMedium,
                color = SlateColors.TextStrong
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = when (connectionState) {
                    is ConnectionState.ConnectedUsb -> "存储卡内暂未检测到 JPEG 照片"
                    is ConnectionState.ConnectedWifi -> "按下相机快门即可实时接收新拍照片"
                    else -> "支持 USB-C 有线秒读全卡，或固定热点无线 FTP 边拍边看"
                },
                style = MaterialTheme.typography.bodySmall,
                color = SlateColors.TextMuted
            )

            if (connectionState is ConnectionState.Waiting) {
                Spacer(modifier = Modifier.height(14.dp))
                SlateBoxedList {
                    BoxedMonoRow("无线热点", connectionState.hotspotSsid ?: "点击下方启用固定热点")
                    HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
                    BoxedMonoRow("热点密码", connectionState.hotspotPassphrase)
                    HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
                    BoxedMonoRow("固定主机", "${connectionState.ftpHostIp}:${connectionState.ftpPort}")
                    connectionState.lanIp?.let { lan ->
                        HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
                        BoxedMonoRow("局域网 IP", "$lan:${connectionState.ftpPort}")
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // True primary CTA on empty state -> Accent (#8DB9E8)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SlateColors.SurfaceSelected)
                        .border(1.dp, SlateColors.BorderAccentMuted, RoundedCornerShape(8.dp))
                        .slateClickable(onClick = onOpenSetupSheet),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "A7C2 配置指引",
                        fontSize = 13.sp,
                        color = SlateColors.Accent,
                        fontWeight = FontWeight.Medium
                    )
                }

                // Secondary flat action -> neutral SurfaceChip (DESIGN.md §4.4)
                Box(
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SlateColors.SurfaceChip)
                        .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
                        .slateClickable(onClick = onRetryConnection)
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "重新检测",
                        fontSize = 13.sp,
                        color = SlateColors.TextPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyFavoritesCard() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .horizontalSafeCutoutPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.FavoriteBorder,
                contentDescription = null,
                tint = SlateColors.TextMuted,
                modifier = Modifier.size(28.dp)
            )
            Text(
                text = "收藏夹为空",
                style = MaterialTheme.typography.titleMedium,
                color = SlateColors.TextPrimary
            )
            Text(
                text = "看图时点亮 ❤ 即可离线保存照片与原文件名，方便回家对照电脑筛出 RAW",
                style = MaterialTheme.typography.bodySmall,
                color = SlateColors.TextMuted,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
    }
}

@Composable
internal fun SlateBoxedList(
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(SlateColors.BgDeep)
            .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
    ) {
        content()
    }
}

@Composable
internal fun BoxedMonoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = SlateColors.TextMuted
        )
        Text(
            text = value,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            color = SlateColors.TextCode
        )
    }
}

@Composable
private fun SlateBottomNavBar(
    activeTab: MainTab,
    albumCount: Int,
    favoritesCount: Int,
    onSelectTab: (MainTab) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateColors.SurfaceBar)
            .navigationBarsPadding()
            .horizontalSafeCutoutPadding()
    ) {
        HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BottomNavTabItem(
                selected = activeTab == MainTab.ALBUM,
                title = "相机相册",
                count = albumCount,
                isHeart = false,
                onClick = { onSelectTab(MainTab.ALBUM) },
                modifier = Modifier.weight(1f)
            )
            BottomNavTabItem(
                selected = activeTab == MainTab.FAVORITES,
                title = "收藏夹",
                count = favoritesCount,
                isHeart = true,
                onClick = { onSelectTab(MainTab.FAVORITES) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun BottomNavTabItem(
    selected: Boolean,
    title: String,
    count: Int,
    isHeart: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) SlateColors.SurfaceSelected else Color.Transparent
    val borderColor = if (selected) SlateColors.BorderCard else Color.Transparent
    val textColor = if (selected) SlateColors.Accent else SlateColors.TextMuted

    Row(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .slateClickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = if (isHeart) {
                if (selected) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder
            } else {
                Icons.Outlined.PhotoLibrary
            },
            contentDescription = title,
            tint = if (isHeart && selected) SlateColors.Heart else textColor,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = title,
            fontSize = 13.sp,
            color = if (selected) SlateColors.TextStrong else SlateColors.TextMuted,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
        if (count > 0) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = count.toString(),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = textColor
            )
        }
    }
}
