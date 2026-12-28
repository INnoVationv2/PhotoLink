package com.sonylink.core.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-configurable runtime options for SonyLink, with sensible photography-first defaults.
 */
data class AppSettings(
    /** Temporary session_cache/ quota in MB (512 MB .. 8192 MB; default 2048 MB = 2 GB). */
    val cacheQuotaMb: Int = DEFAULT_CACHE_QUOTA_MB,
    /** Auto-clear non-favorite temporary cache when disconnecting / exiting background hibernate. */
    val autoClearCacheOnHibernate: Boolean = false,
    /** Foreground incremental USB MTP polling interval in milliseconds (500 .. 10000; default 1500ms). */
    val usbPollIntervalMs: Long = DEFAULT_USB_POLL_INTERVAL_MS,
    /**
     * Foreground idle wait timeout in minutes when NO camera is connected (0 = unlimited/always wait;
     * >0 = auto-pause wireless hotspot after N minutes of waiting in foreground to save power).
     */
    val foregroundWaitTimeoutMin: Int = DEFAULT_FOREGROUND_WAIT_TIMEOUT_MIN,
    /**
     * Background power-save hibernate delay in minutes after camera powers off / disconnects
     * (0 = hibernate immediately; -1 = never auto-hibernate; default 3 minutes).
     */
    val backgroundHibernateDelayMin: Int = DEFAULT_BG_HIBERNATE_DELAY_MIN,
    /** Socket data/idle timeout in seconds for FTP transfers (15 .. 300; default 30s). */
    val transferTimeoutSec: Int = DEFAULT_TRANSFER_TIMEOUT_SEC,
    /** Automatically start fixed-IP Wi-Fi Direct hotspot & FTP server when USB is not plugged in. */
    val autoStartWifiHotspot: Boolean = true,
    /** Embedded FTP server listening port (1025 .. 65535; default 2121). */
    val ftpPort: Int = DEFAULT_FTP_PORT,
    /** Album & Favorites thumbnail grid column count (2, 3, or 4; default 3). */
    val gridColumns: Int = DEFAULT_GRID_COLUMNS,
    /** Show monospace filename (DSCxxxx.JPG) overlay in Album grid (always shown in Favorites). */
    val showFileNameInAlbumGrid: Boolean = false,
    /** Double-tap focus inspection zoom multiplier in photo viewer (default 2.6x). */
    val doubleTapZoomScale: Float = DEFAULT_DOUBLE_TAP_ZOOM
) {
    val cacheQuotaBytes: Long
        get() = cacheQuotaMb.toLong() * 1024L * 1024L

    val backgroundHibernateDelayMs: Long?
        get() = when {
            backgroundHibernateDelayMin < 0 -> null // Never auto-hibernate
            else -> backgroundHibernateDelayMin.toLong() * 60_000L
        }

    val foregroundWaitTimeoutMs: Long?
        get() = if (foregroundWaitTimeoutMin <= 0) null else foregroundWaitTimeoutMin.toLong() * 60_000L

    fun sanitized(): AppSettings = copy(
        cacheQuotaMb = cacheQuotaMb.coerceIn(256, 16_384),
        usbPollIntervalMs = usbPollIntervalMs.coerceIn(500L, 15_000L),
        foregroundWaitTimeoutMin = foregroundWaitTimeoutMin.coerceIn(0, 120),
        backgroundHibernateDelayMin = if (backgroundHibernateDelayMin < 0) -1 else backgroundHibernateDelayMin.coerceIn(0, 60),
        transferTimeoutSec = transferTimeoutSec.coerceIn(10, 300),
        ftpPort = ftpPort.coerceIn(1025, 65535),
        gridColumns = gridColumns.coerceIn(2, 4),
        doubleTapZoomScale = doubleTapZoomScale.coerceIn(1.5f, 4.5f)
    )

    companion object {
        const val DEFAULT_CACHE_QUOTA_MB = 2048
        const val DEFAULT_USB_POLL_INTERVAL_MS = 1_500L
        const val DEFAULT_FOREGROUND_WAIT_TIMEOUT_MIN = 0 // Unlimited while app open
        const val DEFAULT_BG_HIBERNATE_DELAY_MIN = 3
        const val DEFAULT_TRANSFER_TIMEOUT_SEC = 30
        const val DEFAULT_FTP_PORT = 2121
        const val DEFAULT_GRID_COLUMNS = 3
        const val DEFAULT_DOUBLE_TAP_ZOOM = 2.6f

        val CACHE_QUOTA_OPTIONS_MB = listOf(512, 1024, 2048, 4096, 8192)
        val POLL_INTERVAL_OPTIONS_MS = listOf(800L, 1_000L, 1_500L, 2_000L, 3_000L, 5_000L)
        val FOREGROUND_WAIT_OPTIONS_MIN = listOf(0, 3, 5, 10, 15, 30)
        val BG_HIBERNATE_OPTIONS_MIN = listOf(0, 1, 3, 5, 10, -1)
        val TRANSFER_TIMEOUT_OPTIONS_SEC = listOf(15, 30, 60, 120)
        val FTP_PORT_OPTIONS = listOf(2121, 2122, 8021, 21210)
        val GRID_COLUMN_OPTIONS = listOf(2, 3, 4)
        val DOUBLE_TAP_ZOOM_OPTIONS = listOf(2.0f, 2.6f, 3.5f)
    }
}

interface KeyValueBacking {
    fun getInt(key: String, default: Int): Int
    fun putInt(key: String, value: Int)
    fun getLong(key: String, default: Long): Long
    fun putLong(key: String, value: Long)
    fun getFloat(key: String, default: Float): Float
    fun putFloat(key: String, value: Float)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun clear()
}

class InMemoryKeyValueBacking : KeyValueBacking {
    private val map = HashMap<String, Any>()
    override fun getInt(key: String, default: Int): Int = (map[key] as? Int) ?: default
    override fun putInt(key: String, value: Int) { map[key] = value }
    override fun getLong(key: String, default: Long): Long = (map[key] as? Long) ?: default
    override fun putLong(key: String, value: Long) { map[key] = value }
    override fun getFloat(key: String, default: Float): Float = (map[key] as? Float) ?: default
    override fun putFloat(key: String, value: Float) { map[key] = value }
    override fun getBoolean(key: String, default: Boolean): Boolean = (map[key] as? Boolean) ?: default
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun clear() { map.clear() }
}

class SharedPrefsKeyValueBacking(private val prefs: SharedPreferences) : KeyValueBacking {
    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)
    override fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()
    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)
    override fun putLong(key: String, value: Long) = prefs.edit().putLong(key, value).apply()
    override fun getFloat(key: String, default: Float): Float = prefs.getFloat(key, default)
    override fun putFloat(key: String, value: Float) = prefs.edit().putFloat(key, value).apply()
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
    override fun clear() = prefs.edit().clear().apply()
}

class SettingsRepository(private val backing: KeyValueBacking) {

    private val _settingsFlow = MutableStateFlow(readFromBacking())
    val settingsFlow: StateFlow<AppSettings> = _settingsFlow.asStateFlow()

    val current: AppSettings
        get() = _settingsFlow.value

    fun update(transform: (AppSettings) -> AppSettings): AppSettings {
        val next = transform(_settingsFlow.value).sanitized()
        writeToBacking(next)
        _settingsFlow.value = next
        return next
    }

    fun resetToDefaults(): AppSettings {
        backing.clear()
        val defaults = AppSettings()
        _settingsFlow.value = defaults
        return defaults
    }

    private fun readFromBacking(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            cacheQuotaMb = backing.getInt(KEY_CACHE_QUOTA_MB, d.cacheQuotaMb),
            autoClearCacheOnHibernate = backing.getBoolean(KEY_AUTO_CLEAR_ON_HIBERNATE, d.autoClearCacheOnHibernate),
            usbPollIntervalMs = backing.getLong(KEY_USB_POLL_INTERVAL_MS, d.usbPollIntervalMs),
            foregroundWaitTimeoutMin = backing.getInt(KEY_FG_WAIT_TIMEOUT_MIN, d.foregroundWaitTimeoutMin),
            backgroundHibernateDelayMin = backing.getInt(KEY_BG_HIBERNATE_DELAY_MIN, d.backgroundHibernateDelayMin),
            transferTimeoutSec = backing.getInt(KEY_TRANSFER_TIMEOUT_SEC, d.transferTimeoutSec),
            autoStartWifiHotspot = backing.getBoolean(KEY_AUTO_START_HOTSPOT, d.autoStartWifiHotspot),
            ftpPort = backing.getInt(KEY_FTP_PORT, d.ftpPort),
            gridColumns = backing.getInt(KEY_GRID_COLUMNS, d.gridColumns),
            showFileNameInAlbumGrid = backing.getBoolean(KEY_SHOW_FILENAME_ALBUM, d.showFileNameInAlbumGrid),
            doubleTapZoomScale = backing.getFloat(KEY_DOUBLE_TAP_ZOOM, d.doubleTapZoomScale)
        ).sanitized()
    }

    private fun writeToBacking(s: AppSettings) {
        backing.putInt(KEY_CACHE_QUOTA_MB, s.cacheQuotaMb)
        backing.putBoolean(KEY_AUTO_CLEAR_ON_HIBERNATE, s.autoClearCacheOnHibernate)
        backing.putLong(KEY_USB_POLL_INTERVAL_MS, s.usbPollIntervalMs)
        backing.putInt(KEY_FG_WAIT_TIMEOUT_MIN, s.foregroundWaitTimeoutMin)
        backing.putInt(KEY_BG_HIBERNATE_DELAY_MIN, s.backgroundHibernateDelayMin)
        backing.putInt(KEY_TRANSFER_TIMEOUT_SEC, s.transferTimeoutSec)
        backing.putBoolean(KEY_AUTO_START_HOTSPOT, s.autoStartWifiHotspot)
        backing.putInt(KEY_FTP_PORT, s.ftpPort)
        backing.putInt(KEY_GRID_COLUMNS, s.gridColumns)
        backing.putBoolean(KEY_SHOW_FILENAME_ALBUM, s.showFileNameInAlbumGrid)
        backing.putFloat(KEY_DOUBLE_TAP_ZOOM, s.doubleTapZoomScale)
    }

    companion object {
        private const val PREFS_NAME = "sonylink_settings"
        private const val KEY_CACHE_QUOTA_MB = "cache_quota_mb"
        private const val KEY_AUTO_CLEAR_ON_HIBERNATE = "auto_clear_on_hibernate"
        private const val KEY_USB_POLL_INTERVAL_MS = "usb_poll_interval_ms"
        private const val KEY_FG_WAIT_TIMEOUT_MIN = "fg_wait_timeout_min"
        private const val KEY_BG_HIBERNATE_DELAY_MIN = "bg_hibernate_delay_min"
        private const val KEY_TRANSFER_TIMEOUT_SEC = "transfer_timeout_sec"
        private const val KEY_AUTO_START_HOTSPOT = "auto_start_hotspot"
        private const val KEY_FTP_PORT = "ftp_port"
        private const val KEY_GRID_COLUMNS = "grid_columns"
        private const val KEY_SHOW_FILENAME_ALBUM = "show_filename_album"
        private const val KEY_DOUBLE_TAP_ZOOM = "double_tap_zoom"

        fun create(context: Context): SettingsRepository {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return SettingsRepository(SharedPrefsKeyValueBacking(prefs))
        }
    }
}
