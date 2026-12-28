package com.sonylink.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.sonylink.core.model.ConnectionState
import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.settings.AppSettings
import com.sonylink.core.source.ConnectionCoordinator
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

enum class SheetSection {
    SETTINGS,
    GUIDE
}

data class ViewerContext(
    val sourceTab: MainTab,
    val initialPhotoId: String
)

private data class SelectionState(
    val isActive: Boolean = false,
    val selectedIds: Set<String> = emptySet()
)

data class SonyLinkUiState(
    val connectionState: ConnectionState,
    val settings: AppSettings = AppSettings(),
    val albumPhotos: List<PhotoItem> = emptyList(),
    val favoritePhotos: List<PhotoItem> = emptyList(),
    val activeTab: MainTab = MainTab.ALBUM,
    val isSelectionMode: Boolean = false,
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
    private val selectionStateFlow = MutableStateFlow(SelectionState())
    private val viewerContextFlow = MutableStateFlow<ViewerContext?>(null)
    private val activeSheetSectionFlow = MutableStateFlow<SheetSection?>(null)
    private val sessionCacheBytesFlow = MutableStateFlow(0L)
    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var toastClearJob: Job? = null

    val uiState: StateFlow<SonyLinkUiState> = combine(
        coordinator.connectionState,
        coordinator.settingsRepository.settingsFlow,
        repository.albumPhotosFlow,
        repository.favoritesFlow,
        activeTabFlow
    ) { conn, settings, album, favs, tab ->
        SonyLinkUiState(
            connectionState = conn,
            settings = settings,
            albumPhotos = album,
            favoritePhotos = favs,
            activeTab = tab
        )
    }.combine(selectionStateFlow) { state, sel ->
        val validIds = when (state.activeTab) {
            MainTab.ALBUM -> state.albumPhotos.map { it.id }.toHashSet()
            MainTab.FAVORITES -> state.favoritePhotos.map { it.id }.toHashSet()
        }
        state.copy(
            isSelectionMode = sel.isActive && validIds.isNotEmpty(),
            selectedPhotoIds = sel.selectedIds.intersect(validIds)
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

    fun enterSelectionMode(initialPhotoId: String) {
        selectionStateFlow.value = SelectionState(
            isActive = true,
            selectedIds = setOf(initialPhotoId)
        )
    }

    fun togglePhotoSelection(photoId: String) {
        selectionStateFlow.update { current ->
            val next = if (photoId in current.selectedIds) {
                current.selectedIds - photoId
            } else {
                current.selectedIds + photoId
            }
            current.copy(isActive = true, selectedIds = next)
        }
    }

    fun toggleSelectAllCurrentTab() {
        val currentList = currentTabPhotos()
        if (currentList.isEmpty()) return
        val allIds = currentList.map { it.id }.toSet()
        selectionStateFlow.update { current ->
            val next = if (current.selectedIds.containsAll(allIds)) emptySet() else allIds
            current.copy(isActive = true, selectedIds = next)
        }
    }

    fun exitSelectionMode() {
        selectionStateFlow.value = SelectionState()
    }

    fun deleteSelectedPhotos() {
        val tab = activeTabFlow.value
        val selectedIds = uiState.value.selectedPhotoIds
        if (selectedIds.isEmpty()) return
        val targets = currentTabPhotos().filter { it.id in selectedIds }
        if (targets.isEmpty()) {
            exitSelectionMode()
            return
        }

        viewModelScope.launch {
            val res = when (tab) {
                MainTab.ALBUM -> repository.deleteAlbumPhotos(targets)
                MainTab.FAVORITES -> repository.deleteFavoritePhotos(targets)
            }
            exitSelectionMode()
            res.onSuccess { count ->
                refreshCacheSize()
                val msg = if (tab == MainTab.FAVORITES) {
                    "已从收藏夹删除 $count 张照片"
                } else {
                    "已删除 $count 张照片"
                }
                showToast(msg)
            }.onFailure { err ->
                showToast(err.message ?: "批量删除失败")
            }
        }
    }

    fun deleteSinglePhoto(sourceTab: MainTab, photo: PhotoItem) {
        viewModelScope.launch {
            val res = when (sourceTab) {
                MainTab.ALBUM -> repository.deleteAlbumPhotos(listOf(photo))
                MainTab.FAVORITES -> repository.deleteFavoritePhotos(listOf(photo))
            }
            res.onSuccess {
                refreshCacheSize()
                val msg = if (sourceTab == MainTab.FAVORITES) {
                    "已从收藏夹删除 · ${photo.fileName}"
                } else {
                    "已删除 · ${photo.fileName}"
                }
                showToast(msg)
            }.onFailure { err ->
                showToast(err.message ?: "删除失败")
            }
        }
    }

    fun openViewer(tab: MainTab, photoId: String) {
        viewerContextFlow.value = ViewerContext(sourceTab = tab, initialPhotoId = photoId)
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

    private fun currentTabPhotos(): List<PhotoItem> {
        return when (activeTabFlow.value) {
            MainTab.ALBUM -> uiState.value.albumPhotos
            MainTab.FAVORITES -> uiState.value.favoritePhotos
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
