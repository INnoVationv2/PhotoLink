package com.sonylink

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.sonylink.core.settings.SettingsRepository
import com.sonylink.core.source.ConnectionCoordinator
import com.sonylink.data.cache.CacheQuotaManager
import com.sonylink.data.ftp.EmbeddedFtpServer
import com.sonylink.data.ftp.WifiDirectHotspotManager
import com.sonylink.data.ftp.WifiFtpSource
import com.sonylink.data.local.PhotoRepository
import com.sonylink.data.local.SonyLinkDatabase

class SonyLinkApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                container.coordinator.onAppForeground()
            }

            override fun onStop(owner: LifecycleOwner) {
                container.coordinator.onAppBackground()
            }
        })
    }
}

class AppContainer(app: Application) {
    val settingsRepository: SettingsRepository = SettingsRepository.create(app)
    val database: SonyLinkDatabase = SonyLinkDatabase.getInstance(app)
    val cacheManager: CacheQuotaManager = CacheQuotaManager(
        rootDir = app.filesDir,
        maxQuotaBytes = settingsRepository.current.cacheQuotaBytes
    )
    val ftpServer: EmbeddedFtpServer = EmbeddedFtpServer(
        incomingDir = cacheManager.ftpIncomingDir,
        port = settingsRepository.current.ftpPort,
        transferTimeoutMs = settingsRepository.current.transferTimeoutSec * 1_000
    )
    val hotspotManager: WifiDirectHotspotManager = WifiDirectHotspotManager(app)
    val wifiFtpSource: WifiFtpSource = WifiFtpSource(
        ftpServer = ftpServer,
        cacheManager = cacheManager,
        cachedPhotoDao = database.cachedPhotoDao(),
        deletedPhotoDao = database.deletedPhotoDao()
    )
    val coordinator: ConnectionCoordinator = ConnectionCoordinator(
        appContext = app,
        cacheManager = cacheManager,
        cachedPhotoDao = database.cachedPhotoDao(),
        deletedPhotoDao = database.deletedPhotoDao(),
        settingsRepository = settingsRepository,
        hotspotManager = hotspotManager,
        wifiFtpSource = wifiFtpSource
    )
    val repository: PhotoRepository = PhotoRepository(
        appContext = app,
        coordinator = coordinator,
        cacheManager = cacheManager,
        favoriteDao = database.favoriteDao(),
        cachedPhotoDao = database.cachedPhotoDao(),
        deletedPhotoDao = database.deletedPhotoDao()
    )
}
