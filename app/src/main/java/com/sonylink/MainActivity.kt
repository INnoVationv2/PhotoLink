package com.sonylink

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sonylink.ui.MainTab
import com.sonylink.ui.MainViewModel
import com.sonylink.ui.SheetSection
import com.sonylink.ui.album.AlbumAndFavoritesScreen
import com.sonylink.ui.album.SetupGuideSheet
import com.sonylink.ui.theme.SlateColors
import com.sonylink.ui.theme.SonyLinkTheme
import com.sonylink.ui.viewer.PhotoViewerScreen

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(0xFF0E1622.toInt()),
            navigationBarStyle = SystemBarStyle.dark(0xFF0E1622.toInt())
        )
        super.onCreate(savedInstanceState)

        val appContainer = (application as SonyLinkApp).container

        setContent {
            SonyLinkTheme {
                val vm: MainViewModel = viewModel(
                    factory = MainViewModel.factory(
                        coordinator = appContainer.coordinator,
                        repository = appContainer.repository
                    )
                )
                SonyLinkRoot(
                    viewModel = vm,
                    hasWifiPermissionProvider = { appContainer.hotspotManager.hasRequiredPermission() }
                )
            }
        }
    }
}

@Composable
private fun SonyLinkRoot(
    viewModel: MainViewModel,
    hasWifiPermissionProvider: () -> Boolean
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val wifiGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            results[Manifest.permission.NEARBY_WIFI_DEVICES] == true
        } else {
            results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        }
        if (wifiGranted) {
            viewModel.onWifiPermissionsGranted()
        }
    }

    val requestPermissionsAction = {
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
        }.toTypedArray()
        permissionLauncher.launch(perms)
    }

    // Request Wi-Fi Direct permission once cleanly on first launch so fixed 192.168.49.1 hotspot starts
    LaunchedEffect(Unit) {
        if (!hasWifiPermissionProvider()) {
            requestPermissionsAction()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AlbumAndFavoritesScreen(
            uiState = uiState,
            onSelectTab = viewModel::selectTab,
            onPhotoClick = viewModel::openViewer,
            onEnterSelectionMode = viewModel::enterSelectionMode,
            onTogglePhotoSelection = viewModel::togglePhotoSelection,
            onToggleSelectAll = viewModel::toggleSelectAllCurrentTab,
            onExitSelectionMode = viewModel::exitSelectionMode,
            onDeleteSelectedPhotos = viewModel::deleteSelectedPhotos,
            onOpenGuideSheet = { viewModel.openSheet(SheetSection.GUIDE) },
            onOpenSettingsSheet = { viewModel.openSheet(SheetSection.SETTINGS) },
            onRetryConnection = viewModel::retryConnection
        )

        val viewerCtx = uiState.viewerContext
        if (viewerCtx != null) {
            val viewerPhotos = when (viewerCtx.sourceTab) {
                MainTab.ALBUM -> uiState.albumPhotos
                MainTab.FAVORITES -> uiState.favoritePhotos
            }
            PhotoViewerScreen(
                sourceTab = viewerCtx.sourceTab,
                photos = viewerPhotos,
                initialPhotoId = viewerCtx.initialPhotoId,
                doubleTapZoomScale = uiState.settings.doubleTapZoomScale,
                onBack = viewModel::closeViewer,
                onLoadOriginal = viewModel::loadOriginal,
                onToggleFavorite = viewModel::toggleFavorite,
                onSaveToGallery = viewModel::saveToGallery,
                onDeletePhoto = { photo ->
                    viewModel.deleteSinglePhoto(viewerCtx.sourceTab, photo)
                }
            )
        }

        val activeSection = uiState.activeSheetSection
        if (activeSection != null) {
            SetupGuideSheet(
                activeSection = activeSection,
                onSelectSection = viewModel::openSheet,
                connectionState = uiState.connectionState,
                settings = uiState.settings,
                sessionCacheBytes = uiState.sessionCacheBytes,
                hasWifiPermission = hasWifiPermissionProvider(),
                onRequestWifiPermission = requestPermissionsAction,
                onUpdateSettings = viewModel::updateSettings,
                onResetSettings = viewModel::resetSettingsToDefault,
                onClearCache = viewModel::clearSessionCache,
                onDismiss = viewModel::dismissSheet
            )
        }

        // Non-blocking minimal Dark Slate toast (DESIGN.md §6: single SurfaceCard, fades opacity only)
        AnimatedVisibility(
            visible = !uiState.toastMessage.isNullOrBlank(),
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (uiState.viewerContext != null) 88.dp else 68.dp)
                .padding(horizontal = 20.dp)
        ) {
            Text(
                text = uiState.toastMessage.orEmpty(),
                fontSize = 12.sp,
                color = SlateColors.TextStrong,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(SlateColors.SurfaceCard.copy(alpha = 0.96f))
                    .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            )
        }
    }
}
