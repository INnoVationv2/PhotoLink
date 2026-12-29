package com.sonylink.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sonylink.core.model.ConnectionState
import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.settings.AppSettings
import com.sonylink.core.source.ConnectionCoordinator
import com.sonylink.data.local.DeletedPhotoEntity
import com.sonylink.data.local.PhotoRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

enum class MainTab {
    ALBUM,
    FAVORITES
}

enum class ViewerSource {
    ALBUM,
    ALBUM_DELETED,
    FAVORITES
}

enum class SelectionScope {
    ALBUM_NORMAL,
    ALBUM_DELETED,
    FAVORITES
}

enum class SheetSection {
    SETTINGS,
    GUIDE,
    BLACKLIST
}

data class ViewerContext(
    val source: ViewerSource,
    val initialPhotoId: String
)

private data class SelectionState(
    val scope: SelectionScope? = null,
    val selectedIds: Set<String> = emptySet()
)

data class SonyLinkUiState(
    val connectionState: ConnectionState,
    val settings: AppSettings = AppSettings(),
    val albumPhotos: List<PhotoItem> = emptyList(),
    val deletedAlbumPhotos: List<PhotoItem> = emptyList(),
    val favoritePhotos: List<PhotoItem> = emptyList(),
    val blacklistEntries: List<DeletedPhotoEntity> = emptyList(),
    val isDeletedSectionExpanded: Boolean = false,
    val activeTab: MainTab = MainTab.ALBUM,
    val isSelectionMode: Boolean = false,
    val selectionScope: SelectionScope? = null,
    val selectedPhotoIds: Set<String> = emptySet(),
    val viewerContext: ViewerContext? = null,
    val activeSheetSection: SheetSection? = null,
    val sessionCacheBytes: Long = 0L,
    val toastMessage: String? = null
)

class MainViewModel(
    private val coordinator: ConnectionCoordinator,
    private val repository: PhotoRepository
) : ViewModel() {

    private val activeTabFlow = MutableStateFlow(MainTab.ALBUM)
    private val isDeletedSectionExpandedFlow = MutableStateFlow(false)
    private val selectionStateFlow = MutableStateFlow(SelectionState())
    private val viewerContextFlow = MutableStateFlow<ViewerContext?>(null)
    private val activeSheetSectionFlow = MutableStateFlow<SheetSection?>(null)
    private val sessionCacheBytesFlow = MutableStateFlow(0L)
    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var toastClearJob: Job? = null
    private var pendingAutoLoadJob: Job? = null

    val uiState: StateFlow<SonyLinkUiState> = combine(
        coordinator.connectionState,
        coordinator.settingsRepository.settingsFlow,
        repository.albumPhotosFlow,
        repository.deletedAlbumPhotosFlow,
        repository.favoritesFlow
    ) { conn, settings, album, deletedAlbum, favs ->
        SonyLinkUiState(
            connectionState = conn,
            settings = settings,
            albumPhotos = album,
            deletedAlbumPhotos = deletedAlbum,
            favoritePhotos = favs
        )
    }.combine(repository.blacklistEntriesFlow) { state, blacklist ->
        state.copy(blacklistEntries = blacklist)
    }.combine(isDeletedSectionExpandedFlow) { state, expanded ->
        state.copy(isDeletedSectionExpanded = expanded && state.deletedAlbumPhotos.isNotEmpty())
    }.combine(activeTabFlow) { state, tab ->
        state.copy(activeTab = tab)
    }.combine(selectionStateFlow) { state, sel ->
        val validIds = when (sel.scope) {
            SelectionScope.ALBUM_NORMAL -> state.albumPhotos.map { it.id }.toHashSet()
            SelectionScope.ALBUM_DELETED -> state.deletedAlbumPhotos.map { it.id }.toHashSet()
            SelectionScope.FAVORITES -> state.favoritePhotos.map { it.id }.toHashSet()
            null -> emptySet()
        }
        val active = sel.scope != null && validIds.isNotEmpty()
        state.copy(
            isSelectionMode = active,
            selectionScope = if (active) sel.scope else null,
            selectedPhotoIds = if (active) sel.selectedIds.intersect(validIds) else emptySet()
        )
    }.combine(viewerContextFlow) { state, viewer ->
        state.copy(viewerContext = viewer)
    }.combine(activeSheetSectionFlow) { state, sheetSection ->
        state.copy(activeSheetSection = sheetSection)
    }.combine(sessionCacheBytesFlow) { state, cacheBytes ->
        state.copy(sessionCacheBytes = cacheBytes)
    }.combine(_toastMessage) { state, toast ->
        state.copy(toastMessage = toast)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        SonyLinkUiState(
            connectionState = coordinator.connectionState.value,
            settings = coordinator.settingsRepository.current
        )
    )

    init {
        refreshCacheSize()
        viewModelScope.launch {
            coordinator.statusBannerMessage.collect { msg ->
                if (!msg.isNullOrBlank()) {
                    showToast(msg)
                    coordinator.clearBannerMessage()
                }
            }
        }
    }

    fun selectTab(tab: MainTab) {
        if (activeTabFlow.value != tab) {
            exitSelectionMode()
            activeTabFlow.value = tab
        }
    }

    fun toggleDeletedSectionExpanded() {
        val next = !isDeletedSectionExpandedFlow.value
        isDeletedSectionExpandedFlow.value = next
        if (!next && selectionStateFlow.value.scope == SelectionScope.ALBUM_DELETED) {
            exitSelectionMode()
        }
    }

    fun enterSelectionMode(scope: SelectionScope, initialPhotoId: String) {
        selectionStateFlow.value = SelectionState(
            scope = scope,
            selectedIds = setOf(initialPhotoId)
        )
    }

    fun togglePhotoSelection(photoId: String) {
        selectionStateFlow.update { current ->
            if (current.scope == null) return@update current
            val next = if (photoId in current.selectedIds) {
                current.selectedIds - photoId
            } else {
                current.selectedIds + photoId
            }
            current.copy(selectedIds = next)
        }
    }

    fun toggleSelectAllInSelectionScope() {
        val scope = selectionStateFlow.value.scope ?: return
        val currentList = photosForScope(scope)
        if (currentList.isEmpty()) return
        val allIds = currentList.map { it.id }.toSet()
        selectionStateFlow.update { current ->
            val next = if (current.selectedIds.containsAll(allIds)) emptySet() else allIds
            current.copy(selectedIds = next)
        }
    }

    fun exitSelectionMode() {
        selectionStateFlow.value = SelectionState()
    }

    fun softDeleteSelectedAlbumPhotos() {
        val selectedIds = uiState.value.selectedPhotoIds
        if (selectedIds.isEmpty()) return
        val targets = uiState.value.albumPhotos.filter { it.id in selectedIds }
        if (targets.isEmpty()) {
            exitSelectionMode()
            return
        }

        viewModelScope.launch {
            val res = repository.softDeleteAlbumPhotos(targets)
            exitSelectionMode()
            res.onSuccess { count ->
                showToast("已移至「已删除」 $count 张照片")
            }.onFailure { err ->
                showToast(err.message ?: "移至已删除失败")
            }
        }
    }

    fun restoreSelectedDeletedPhotos() {
        val selectedIds = uiState.value.selectedPhotoIds
        if (selectedIds.isEmpty()) return
        val targets = uiState.value.deletedAlbumPhotos.filter { it.id in selectedIds }
        if (targets.isEmpty()) {
            exitSelectionMode()
            return
        }

        viewModelScope.launch {
            val res = repository.restoreDeletedPhotos(targets)
            exitSelectionMode()
            res.onSuccess { count ->
                showToast("已恢复 $count 张照片")
            }.onFailure { err ->
                showToast(err.message ?: "恢复失败")
            }
        }
    }

    fun permanentlyDeleteSelectedDeletedPhotos() {
        val selectedIds = uiState.value.selectedPhotoIds
        if (selectedIds.isEmpty()) return
        val targets = uiState.value.deletedAlbumPhotos.filter { it.id in selectedIds }
        if (targets.isEmpty()) {
            exitSelectionMode()
            return
        }

        viewModelScope.launch {
            val res = repository.permanentlyDeleteAlbumPhotos(targets)
            exitSelectionMode()
            res.onSuccess { count ->
                refreshCacheSize()
                showToast("已彻底删除 $count 张照片")
            }.onFailure { err ->
                showToast(err.message ?: "彻底删除失败")
            }
        }
    }

    fun deleteSelectedFavoritePhotos() {
        val selectedIds = uiState.value.selectedPhotoIds
        if (selectedIds.isEmpty()) return
        val targets = uiState.value.favoritePhotos.filter { it.id in selectedIds }
        if (targets.isEmpty()) {
            exitSelectionMode()
            return
        }

        viewModelScope.launch {
            val res = repository.deleteFavoritePhotos(targets)
            exitSelectionMode()
            res.onSuccess { count ->
                refreshCacheSize()
                showToast("已从收藏夹删除 $count 张照片")
            }.onFailure { err ->
                showToast(err.message ?: "批量删除失败")
            }
        }
    }

    fun softDeleteSinglePhoto(photo: PhotoItem) {
        viewModelScope.launch {
            repository.softDeleteAlbumPhotos(listOf(photo)).onSuccess {
                showToast("已移至「已删除」 · ${photo.fileName}")
            }.onFailure { err ->
                showToast(err.message ?: "删除失败")
            }
        }
    }

    fun restoreSinglePhoto(photo: PhotoItem) {
        viewModelScope.launch {
            repository.restoreDeletedPhotos(listOf(photo)).onSuccess {
                showToast("已恢复 · ${photo.fileName}")
            }.onFailure { err ->
                showToast(err.message ?: "恢复失败")
            }
        }
    }

    fun permanentlyDeleteSinglePhoto(photo: PhotoItem) {
        viewModelScope.launch {
            repository.permanentlyDeleteAlbumPhotos(listOf(photo)).onSuccess {
                refreshCacheSize()
                showToast("已彻底删除 · ${photo.fileName}")
            }.onFailure { err ->
                showToast(err.message ?: "彻底删除失败")
            }
        }
    }

    fun deleteSingleFavoritePhoto(photo: PhotoItem) {
        viewModelScope.launch {
            repository.deleteFavoritePhotos(listOf(photo)).onSuccess {
                refreshCacheSize()
                showToast("已从收藏夹删除 · ${photo.fileName}")
            }.onFailure { err ->
                showToast(err.message ?: "删除失败")
            }
        }
    }

    fun removeBlacklistEntries(ids: List<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.removeBlacklistEntries(ids).onSuccess { count ->
                showToast("已从黑名单移除 $count 项")
            }.onFailure { err ->
                showToast(err.message ?: "移除黑名单失败")
            }
        }
    }

    fun clearBlacklist() {
        viewModelScope.launch {
            repository.clearBlacklist().onSuccess {
                showToast("已清空黑名单")
            }.onFailure { err ->
                showToast(err.message ?: "清空黑名单失败")
            }
        }
    }

    fun openViewer(source: ViewerSource, photoId: String) {
        viewerContextFlow.value = ViewerContext(source = source, initialPhotoId = photoId)
    }

    fun closeViewer() {
        viewerContextFlow.value = null
    }

    fun openSheet(section: SheetSection) {
        refreshCacheSize()
        activeSheetSectionFlow.value = section
    }

    fun dismissSheet() {
        activeSheetSectionFlow.value = null
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        coordinator.settingsRepository.update(transform)
        viewModelScope.launch {
            delay(150L)
            sessionCacheBytesFlow.value = repository.getSessionCacheBytes()
        }
    }

    fun resetSettingsToDefault() {
        coordinator.settingsRepository.resetToDefaults()
        refreshCacheSize()
        showToast("已恢复默认配置")
    }

    fun onWifiPermissionsGranted() {
        coordinator.onWifiPermissionsGranted()
    }

    fun retryConnection() {
        coordinator.manualRetryScan()
        showToast("已刷新相机连接检测")
    }

    fun autoLoadOriginal(photo: PhotoItem) {
        if (photo.originalStatus != OriginalStatus.NOT_DOWNLOADED || photo.mtpObjectHandle == null) {
            return
        }
        pendingAutoLoadJob?.cancel()
        pendingAutoLoadJob = viewModelScope.launch {
            repository.loadOriginal(photo).onSuccess {
                refreshCacheSize()
            }
        }
    }

    fun loadOriginal(photo: PhotoItem) {
        if (photo.originalStatus == OriginalStatus.DOWNLOADING ||
            photo.originalStatus == OriginalStatus.READY
        ) {
            return
        }
        viewModelScope.launch {
            val res = repository.loadOriginal(photo)
            res.onSuccess {
                refreshCacheSize()
                if (photo.isFavorite) {
                    showToast("原图已加载，收藏夹已自动升级为完整原图")
                }
            }.onFailure { err ->
                showToast(err.message ?: "原图下载失败")
            }
        }
    }

    fun toggleFavorite(photo: PhotoItem) {
        viewModelScope.launch {
            val wasOriginalReady = photo.originalStatus == OriginalStatus.READY && photo.originalPath != null
            repository.toggleFavorite(photo).onSuccess { nowFavorited ->
                if (nowFavorited) {
                    val label = if (wasOriginalReady) "已收藏完整原图" else "已收藏缩略图"
                    showToast("$label · ${photo.fileName}")
                } else {
                    showToast("已取消收藏 · ${photo.fileName}")
                }
            }.onFailure { err ->
                showToast(err.message ?: "收藏操作失败")
            }
        }
    }

    fun saveToGallery(photo: PhotoItem) {
        viewModelScope.launch {
            if (photo.originalStatus == OriginalStatus.NOT_DOWNLOADED && photo.mtpObjectHandle != null) {
                showToast("正在拉取完整原图并保存至手机相册…")
            }
            repository.saveToSystemGallery(photo).onSuccess {
                refreshCacheSize()
                showToast("已保存至系统相册 Pictures/SonyLink/${photo.fileName}")
            }.onFailure { err ->
                showToast(err.message ?: "保存到相册失败")
            }
        }
    }

    fun clearSessionCache() {
        viewModelScope.launch {
            val freed = repository.clearNonFavoriteCache()
            refreshCacheSize()
            showToast("已清理未收藏临时缓存（释放 ${formatBytes(freed)}）")
        }
    }

    private fun photosForScope(scope: SelectionScope): List<PhotoItem> {
        return when (scope) {
            SelectionScope.ALBUM_NORMAL -> uiState.value.albumPhotos
            SelectionScope.ALBUM_DELETED -> uiState.value.deletedAlbumPhotos
            SelectionScope.FAVORITES -> uiState.value.favoritePhotos
        }
    }

    private fun refreshCacheSize() {
        viewModelScope.launch {
            sessionCacheBytesFlow.value = repository.getSessionCacheBytes()
        }
    }

    private fun showToast(message: String) {
        toastClearJob?.cancel()
        _toastMessage.value = message
        toastClearJob = viewModelScope.launch {
            delay(2_600L)
            _toastMessage.value = null
        }
    }

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return if (mb >= 1024.0) {
                String.format(Locale.US, "%.2f GB", mb / 1024.0)
            } else {
                String.format(Locale.US, "%.1f MB", mb)
            }
        }

        fun factory(
            coordinator: ConnectionCoordinator,
            repository: PhotoRepository
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MainViewModel(coordinator, repository) as T
            }
        }
    }
}
