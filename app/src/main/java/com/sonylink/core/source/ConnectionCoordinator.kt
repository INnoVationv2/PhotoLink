package com.sonylink.core.source

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import com.sonylink.core.model.ConnectionState
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.settings.SettingsRepository
import com.sonylink.data.cache.CacheQuotaManager
import com.sonylink.data.ftp.EmbeddedFtpServer
import com.sonylink.data.ftp.WifiDirectHotspotManager
import com.sonylink.data.ftp.WifiFtpSource
import com.sonylink.data.local.CachedPhotoDao
import com.sonylink.data.local.DeletedPhotoDao
import com.sonylink.data.usb.UsbMtpSource
import com.sonylink.service.ConnectionKeepAliveService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Single-camera dual-channel mutual-exclusion coordinator & configurable power lifecycle controller.
 */
class ConnectionCoordinator(
    private val appContext: Context,
    private val cacheManager: CacheQuotaManager,
    private val cachedPhotoDao: CachedPhotoDao,
    private val deletedPhotoDao: DeletedPhotoDao,
    val settingsRepository: SettingsRepository,
    val hotspotManager: WifiDirectHotspotManager,
    val wifiFtpSource: WifiFtpSource
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stateMutex = Mutex()
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager

    private val activeUsbSourceFlow = MutableStateFlow<UsbMtpSource?>(null)
    private val isForegroundFlow = MutableStateFlow(false)
    private val hibernateReasonFlow = MutableStateFlow<String?>(null)
    private val lanWifiSessionActiveFlow = MutableStateFlow(false)

    private var foregroundPollingJob: Job? = null
    private var usbSyncJob: Job? = null
    private var foregroundWaitTimeoutJob: Job? = null
    private var backgroundIdleHibernateJob: Job? = null
    private var usbReceiverRegistered = false

    private val _statusBannerMessage = MutableStateFlow<String?>(null)
    val statusBannerMessage: StateFlow<String?> = _statusBannerMessage.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val activePhotosFlow: StateFlow<List<PhotoItem>> = activeUsbSourceFlow
        .flatMapLatest { usbSource ->
            usbSource?.photosFlow ?: wifiFtpSource.photosFlow
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val connectionState: StateFlow<ConnectionState> = combine(
        activeUsbSourceFlow,
        hotspotManager.status,
        wifiFtpSource.ftpServer.lastAuthenticatedClientIp,
        wifiFtpSource.receivedCountThisSession,
        activePhotosFlow
    ) { usbSource, hotspot, lastFtpIp, ftpCount, photos ->
        val hibernateReason = hibernateReasonFlow.value
        val settings = settingsRepository.current
        when {
            usbSource != null -> ConnectionState.ConnectedUsb(
                deviceName = usbSource.deviceDisplayName,
                photoCount = photos.size
            )

            hibernateReason != null -> ConnectionState.Hibernated(reason = hibernateReason)

            hotspot.connectedClientCount > 0 || (lanWifiSessionActiveFlow.value && lastFtpIp != null) -> {
                ConnectionState.ConnectedWifi(
                    cameraIp = lastFtpIp ?: hotspot.connectedClientName,
                    hotspotSsid = hotspot.ssid.takeIf { hotspot.isGroupActive },
                    ftpHostIp = if (hotspot.isGroupActive) hotspot.fixedIp else (hotspot.lanIp ?: hotspot.fixedIp),
                    ftpPort = wifiFtpSource.ftpServer.actualBoundPort,
                    receivedCount = ftpCount
                )
            }

            else -> ConnectionState.Waiting(
                hotspotSsid = hotspot.ssid.takeIf { hotspot.isGroupActive },
                hotspotPassphrase = hotspot.passphrase,
                ftpHostIp = hotspot.fixedIp,
                lanIp = hotspot.lanIp,
                ftpPort = wifiFtpSource.ftpServer.actualBoundPort,
                ftpUser = wifiFtpSource.ftpServer.expectedUser,
                ftpPass = wifiFtpSource.ftpServer.expectedPass,
                statusHint = when {
                    !settings.autoStartWifiHotspot -> "无线通道已关闭，仅监听 USB 有线接入"
                    hotspot.permissionMissing -> "需授予附近 Wi-Fi 权限以启用固定 IP 热点"
                    else -> "等待相机通过 USB 或无线连接"
                }
            )
        }
    }.combine(hibernateReasonFlow) { state, reason ->
        if (reason != null && state !is ConnectionState.ConnectedUsb) {
            ConnectionState.Hibernated(reason = reason)
        } else {
            state
        }
    }.combine(settingsRepository.settingsFlow) { state, settings ->
        if (state is ConnectionState.Waiting) {
            state.copy(
                ftpPort = wifiFtpSource.ftpServer.actualBoundPort,
                statusHint = if (!settings.autoStartWifiHotspot) {
                    "无线通道已关闭，仅监听 USB 有线接入"
                } else {
                    state.statusHint
                }
            )
        } else {
            state
        }
    }.stateIn(
        scope,
        SharingStarted.Eagerly,
        ConnectionState.Waiting(
            hotspotSsid = WifiDirectHotspotManager.DEFAULT_DIRECT_SSID,
            hotspotPassphrase = WifiDirectHotspotManager.DEFAULT_DIRECT_PASSPHRASE,
            ftpHostIp = EmbeddedFtpServer.WIFI_DIRECT_FIXED_IP,
            lanIp = null,
            ftpPort = settingsRepository.current.ftpPort,
            ftpUser = EmbeddedFtpServer.DEFAULT_FTP_USER,
            ftpPass = EmbeddedFtpServer.DEFAULT_FTP_PASS
        )
    )

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (isWifiCameraActivelyConnected()) return
                    val device = extractUsbDevice(intent)
                    if (device != null && UsbMtpSource.isCameraMtpDevice(device)) {
                        requestOrConnectUsb(device)
                    }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = extractUsbDevice(intent)
                    if (device == null || UsbMtpSource.isCameraMtpDevice(device)) {
                        scope.launch { handleUsbDisconnected() }
                    }
                }

                ACTION_USB_PERMISSION -> {
                    val device = extractUsbDevice(intent) ?: return
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) {
                        scope.launch { activateUsbMtp(device) }
                    } else {
                        _statusBannerMessage.value = "未授予 USB 访问权限，无法读取相机存储卡"
                    }
                }
            }
        }
    }

    init {
        scope.launch {
            wifiFtpSource.loadCachedPhotos()
        }
        registerUsbReceiver()

        // Reactively apply live configuration changes without requiring app restart
        scope.launch {
            var prevAutoWifi = settingsRepository.current.autoStartWifiHotspot
            var prevPort = settingsRepository.current.ftpPort
            var prevFgWait = settingsRepository.current.foregroundWaitTimeoutMin

            settingsRepository.settingsFlow.collect { settings ->
                cacheManager.maxQuotaBytes = settings.cacheQuotaBytes
                launch(Dispatchers.IO) { cacheManager.enforceQuota() }

                wifiFtpSource.ftpServer.transferTimeoutMs = settings.transferTimeoutSec * 1_000

                if (settings.ftpPort != prevPort) {
                    prevPort = settings.ftpPort
                    runCatching { wifiFtpSource.ftpServer.updatePort(settings.ftpPort) }
                }

                if (settings.autoStartWifiHotspot != prevAutoWifi) {
                    prevAutoWifi = settings.autoStartWifiHotspot
                    if (!settings.autoStartWifiHotspot) {
                        lanWifiSessionActiveFlow.value = false
                        wifiFtpSource.stop()
                        hotspotManager.stopHotspot()
                        cancelForegroundWaitTimer()
                        syncKeepAliveService()
                    } else if (isForegroundFlow.value && activeUsbSourceFlow.value == null) {
                        hibernateReasonFlow.value = null
                        hotspotManager.startHotspot()
                        wifiFtpSource.start()
                        scheduleForegroundWaitTimerIfConfigured()
                    }
                }

                if (settings.foregroundWaitTimeoutMin != prevFgWait) {
                    prevFgWait = settings.foregroundWaitTimeoutMin
                    if (isForegroundFlow.value && activeUsbSourceFlow.value == null && !isWifiCameraActivelyConnected()) {
                        scheduleForegroundWaitTimerIfConfigured()
                    }
                }
            }
        }

        // Observe FTP login/transfers over home LAN router as active Wi-Fi session too
        scope.launch {
            wifiFtpSource.ftpServer.lastAuthenticatedClientIp.collect { ip ->
                if (ip != null && activeUsbSourceFlow.value == null) {
                    lanWifiSessionActiveFlow.value = true
                    hibernateReasonFlow.value = null
                    cancelIdleHibernateTimer()
                    cancelForegroundWaitTimer()
                    syncKeepAliveService()
                }
            }
        }

        // Observe Wi-Fi Direct client join/leave (camera power ON / OFF)
        scope.launch {
            var hadClientPreviously = false
            hotspotManager.status.collect { status ->
                val hasClientNow = status.connectedClientCount > 0
                if (hasClientNow && activeUsbSourceFlow.value == null) {
                    hadClientPreviously = true
                    hibernateReasonFlow.value = null
                    cancelIdleHibernateTimer()
                    cancelForegroundWaitTimer()
                    syncKeepAliveService()
                } else if (!hasClientNow && hadClientPreviously) {
                    hadClientPreviously = false
                    lanWifiSessionActiveFlow.value = false
                    onWirelessCameraLeft()
                }
            }
        }
    }

    fun onAppForeground() {
        isForegroundFlow.value = true
        hibernateReasonFlow.value = null
        cancelIdleHibernateTimer()

        scope.launch {
            stateMutex.withLock {
                if (activeUsbSourceFlow.value != null) {
                    startForegroundUsbPolling()
                } else {
                    val attachedCamera = if (!isWifiCameraActivelyConnected()) {
                        findAttachedCameraDevice()
                    } else {
                        null
                    }

                    if (attachedCamera != null) {
                        requestOrConnectUsb(attachedCamera)
                    } else if (settingsRepository.current.autoStartWifiHotspot) {
                        hotspotManager.startHotspot()
                        wifiFtpSource.start()
                        if (!isWifiCameraActivelyConnected()) {
                            scheduleForegroundWaitTimerIfConfigured()
                        }
                    }
                }
            }
            syncKeepAliveService()
        }
    }

    fun onAppBackground() {
        isForegroundFlow.value = false
        stopForegroundUsbPolling()
        cancelForegroundWaitTimer()

        scope.launch {
            val state = connectionState.value
            val settings = settingsRepository.current
            when (state) {
                is ConnectionState.ConnectedUsb -> {
                    ConnectionKeepAliveService.startOrUpdate(
                        appContext,
                        "USB 有线连接已维持（后台暂停刷新）"
                    )
                }

                is ConnectionState.ConnectedWifi -> {
                    ConnectionKeepAliveService.startOrUpdate(
                        appContext,
                        "无线连接已维持（随时接收新拍照片）"
                    )
                }

                is ConnectionState.Waiting -> {
                    if (!settings.autoStartWifiHotspot || settings.backgroundHibernateDelayMin == 0) {
                        hibernateWireless("后台空闲省电待机")
                    } else {
                        // Allow configured street-shooting grace window even if camera turned off 2s before locking screen
                        scheduleIdleHibernateTimer()
                    }
                }

                is ConnectionState.Hibernated -> {
                    ConnectionKeepAliveService.stop(appContext)
                }
            }
        }
    }

    fun onWifiPermissionsGranted() {
        if (activeUsbSourceFlow.value == null && isForegroundFlow.value && settingsRepository.current.autoStartWifiHotspot) {
            scope.launch {
                hibernateReasonFlow.value = null
                hotspotManager.startHotspot()
                wifiFtpSource.start()
                scheduleForegroundWaitTimerIfConfigured()
            }
        }
    }

    fun manualRetryScan() {
        scope.launch {
            _statusBannerMessage.value = null
            hibernateReasonFlow.value = null
            if (activeUsbSourceFlow.value != null) {
                activeUsbSourceFlow.value?.syncIncremental()
                return@launch
            }
            val usbCam = if (!isWifiCameraActivelyConnected()) findAttachedCameraDevice() else null
            if (usbCam != null) {
                requestOrConnectUsb(usbCam)
            } else if (settingsRepository.current.autoStartWifiHotspot) {
                hotspotManager.startHotspot()
                wifiFtpSource.start()
                hotspotManager.refreshGroupInfo()
                scheduleForegroundWaitTimerIfConfigured()
            }
        }
    }

    suspend fun downloadOriginal(photo: PhotoItem): Result<File> {
        val usbSource = activeUsbSourceFlow.value
        return if (usbSource != null && photo.mtpObjectHandle != null) {
            usbSource.downloadOriginal(photo)
        } else {
            wifiFtpSource.downloadOriginal(photo)
        }
    }

    suspend fun permanentlyDeleteAlbumPhotos(photos: List<PhotoItem>): Int {
        if (photos.isEmpty()) return 0
        val usbSource = activeUsbSourceFlow.value
        return if (usbSource != null) {
            usbSource.deletePhotos(photos)
        } else {
            wifiFtpSource.deletePhotos(photos)
        }
    }

    /**
     * Notifies the active camera source when entries are removed from or cleared in the blacklist
     * so previously dismissed USB handles can be re-discovered on the next incremental sync.
     */
    fun onBlacklistChanged(removedIds: Set<String>? = null) {
        val usbSource = activeUsbSourceFlow.value ?: return
        scope.launch {
            usbSource.clearDismissed(removedIds)
            runCatching { usbSource.syncIncremental() }
        }
    }

    fun clearBannerMessage() {
        _statusBannerMessage.value = null
    }

    private fun isWifiCameraActivelyConnected(): Boolean {
        val hotspot = hotspotManager.status.value
        return hotspot.connectedClientCount > 0 ||
            (lanWifiSessionActiveFlow.value && wifiFtpSource.ftpServer.lastAuthenticatedClientIp.value != null)
    }

    private fun findAttachedCameraDevice(): UsbDevice? {
        return usbManager.deviceList.values.firstOrNull { UsbMtpSource.isCameraMtpDevice(it) }
    }

    private fun requestOrConnectUsb(device: UsbDevice) {
        if (usbManager.hasPermission(device)) {
            scope.launch { activateUsbMtp(device) }
        } else {
            val permissionIntent = PendingIntent.getBroadcast(
                appContext,
                0,
                Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            usbManager.requestPermission(device, permissionIntent)
        }
    }

    private suspend fun activateUsbMtp(device: UsbDevice) {
        stateMutex.withLock {
            if (activeUsbSourceFlow.value != null) return@withLock

            val usbSource = UsbMtpSource(
                usbManager = usbManager,
                usbDevice = device,
                cacheManager = cacheManager,
                cachedPhotoDao = cachedPhotoDao,
                deletedPhotoDao = deletedPhotoDao
            )

            runCatching {
                usbSource.start()
            }.onSuccess {
                // Mutual Exclusion: once USB connects, immediately tear down Wi-Fi FTP & hotspot!
                hibernateReasonFlow.value = null
                cancelForegroundWaitTimer()
                cancelIdleHibernateTimer()
                lanWifiSessionActiveFlow.value = false
                wifiFtpSource.stop()
                hotspotManager.stopHotspot()

                activeUsbSourceFlow.value = usbSource
                usbSyncJob?.cancel()
                usbSyncJob = scope.launch {
                    runCatching { usbSource.syncIncremental() }
                }
                if (isForegroundFlow.value) {
                    startForegroundUsbPolling()
                }
                syncKeepAliveService()
            }.onFailure { err ->
                usbSource.stop()
                _statusBannerMessage.value = err.message ?: "USB 相机连接失败"
            }
        }
    }

    private suspend fun handleUsbDisconnected() {
        usbSyncJob?.cancel()
        usbSyncJob = null
        stopForegroundUsbPolling()
        stateMutex.withLock {
            val prev = activeUsbSourceFlow.value
            activeUsbSourceFlow.value = null
            prev?.stop()

            if (isForegroundFlow.value) {
                if (settingsRepository.current.autoStartWifiHotspot) {
                    hotspotManager.startHotspot()
                    wifiFtpSource.start()
                    scheduleForegroundWaitTimerIfConfigured()
                }
                ConnectionKeepAliveService.stop(appContext)
            } else {
                hibernateWireless("后台空闲省电待机")
            }
        }
    }

    private fun onWirelessCameraLeft() {
        if (isForegroundFlow.value) {
            ConnectionKeepAliveService.stop(appContext)
            findAttachedCameraDevice()?.let { requestOrConnectUsb(it) }
            scheduleForegroundWaitTimerIfConfigured()
        } else {
            scheduleIdleHibernateTimer()
        }
    }

    private fun scheduleForegroundWaitTimerIfConfigured() {
        cancelForegroundWaitTimer()
        val waitMs = settingsRepository.current.foregroundWaitTimeoutMs ?: return
        if (!settingsRepository.current.autoStartWifiHotspot) return
        foregroundWaitTimeoutJob = scope.launch {
            delay(waitMs)
            if (isForegroundFlow.value && !isWifiCameraActivelyConnected() && activeUsbSourceFlow.value == null) {
                hibernateWireless("等待连接超时，已自动省电待机")
            }
        }
    }

    private fun cancelForegroundWaitTimer() {
        foregroundWaitTimeoutJob?.cancel()
        foregroundWaitTimeoutJob = null
    }

    private fun scheduleIdleHibernateTimer() {
        cancelIdleHibernateTimer()
        val delayMs = settingsRepository.current.backgroundHibernateDelayMs
        if (delayMs == null) {
            // User chose "Never auto-hibernate in background"
            return
        }
        backgroundIdleHibernateJob = scope.launch {
            if (delayMs > 0L) {
                delay(delayMs)
            }
            if (!isForegroundFlow.value && !isWifiCameraActivelyConnected() && activeUsbSourceFlow.value == null) {
                hibernateWireless("后台空闲省电待机")
            }
        }
    }

    private fun cancelIdleHibernateTimer() {
        backgroundIdleHibernateJob?.cancel()
        backgroundIdleHibernateJob = null
    }

    private suspend fun hibernateWireless(reason: String) {
        hibernateReasonFlow.value = reason
        lanWifiSessionActiveFlow.value = false
        wifiFtpSource.stop()
        hotspotManager.stopHotspot()
        ConnectionKeepAliveService.stop(appContext)
        if (settingsRepository.current.autoClearCacheOnHibernate) {
            cacheManager.clearSessionCache()
            cachedPhotoDao.clearAll()
            wifiFtpSource.clearInMemoryList()
        }
    }

    private fun startForegroundUsbPolling() {
        if (foregroundPollingJob?.isActive == true) return
        foregroundPollingJob = scope.launch {
            while (isActive && isForegroundFlow.value) {
                val intervalMs = settingsRepository.current.usbPollIntervalMs
                delay(intervalMs)
                val usb = activeUsbSourceFlow.value ?: break
                runCatching { usb.syncIncremental() }
            }
        }
    }

    private fun stopForegroundUsbPolling() {
        foregroundPollingJob?.cancel()
        foregroundPollingJob = null
    }

    private fun syncKeepAliveService() {
        when (connectionState.value) {
            is ConnectionState.ConnectedUsb -> {
                ConnectionKeepAliveService.startOrUpdate(appContext, "USB 有线已连接 A7C2")
            }

            is ConnectionState.ConnectedWifi -> {
                ConnectionKeepAliveService.startOrUpdate(appContext, "无线 Wi-Fi 已连接 A7C2")
            }

            else -> {
                ConnectionKeepAliveService.stop(appContext)
            }
        }
    }

    private fun registerUsbReceiver() {
        if (usbReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        ContextCompat.registerReceiver(
            appContext,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        usbReceiverRegistered = true
    }

    @Suppress("DEPRECATION")
    private fun extractUsbDevice(intent: Intent): UsbDevice? {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.sonylink.USB_PERMISSION"
    }
}
