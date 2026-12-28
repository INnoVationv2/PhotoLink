package com.sonylink.core.model

import java.security.MessageDigest
import java.util.Locale

/**
 * Transport channel type.
 * v1 implements [USB_MTP] and [WIFI_FTP]; [WIFI_PTPIP] is reserved for v2 SSH+PTP/IP full-card browsing.
 */
enum class TransportType {
    USB_MTP,
    WIFI_FTP,
    WIFI_PTPIP
}

enum class OriginalStatus {
    /** Only thumbnail is cached locally; user can tap "显示原图" to pull full JPEG (USB MTP). */
    NOT_DOWNLOADED,
    /** Currently downloading full-resolution JPEG from camera. */
    DOWNLOADING,
    /** Full-resolution original JPEG is available locally on phone. */
    READY,
    /** Camera pushed a 2M (approx 1616x1080) preview via FTP instead of full 33MP original. */
    PREVIEW_2M
}

enum class FavoriteQuality {
    THUMBNAIL,
    ORIGINAL
}

data class ExifInfo(
    val focalLength: String? = null,
    val aperture: String? = null,
    val shutterSpeed: String? = null,
    val iso: String? = null,
    val capturedAtText: String? = null,
    val capturedEpochMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val colorSpaceLabel: String? = null
) {
    fun summaryLine(): String {
        val parts = listOfNotNull(
            focalLength?.takeIf { it.isNotBlank() },
            aperture?.takeIf { it.isNotBlank() },
            shutterSpeed?.takeIf { it.isNotBlank() },
            iso?.takeIf { it.isNotBlank() }
        )
        return if (parts.isEmpty()) "EXIF 暂无参数" else parts.joinToString("  ·  ")
    }
}

data class PhotoItem(
    val id: String,
    val fileName: String,
    val sourceType: TransportType,
    val capturedEpochMs: Long,
    val fileSizeBytes: Long,
    val thumbnailPath: String?,
    val originalPath: String?,
    val originalStatus: OriginalStatus,
    val mtpObjectHandle: Int? = null,
    val exif: ExifInfo = ExifInfo(),
    val isFavorite: Boolean = false,
    val favoriteQuality: FavoriteQuality? = null
) {
    /** Best local file path currently available for display. */
    val bestDisplayPath: String?
        get() = originalPath ?: thumbnailPath
}

sealed interface ConnectionState {
    data class Waiting(
        val hotspotSsid: String?,
        val hotspotPassphrase: String,
        val ftpHostIp: String,
        val lanIp: String?,
        val ftpPort: Int,
        val ftpUser: String,
        val ftpPass: String,
        val statusHint: String = "等待相机连接"
    ) : ConnectionState

    data class ConnectedUsb(
        val deviceName: String,
        val photoCount: Int
    ) : ConnectionState

    data class ConnectedWifi(
        val cameraIp: String?,
        val hotspotSsid: String?,
        val ftpHostIp: String,
        val ftpPort: Int,
        val receivedCount: Int
    ) : ConnectionState

    data class Hibernated(
        val reason: String = "后台空闲省电休眠"
    ) : ConnectionState
}

object PhotoFingerprint {
    /**
     * Generates a collision-resistant photo ID from filename + capture timestamp + byte size,
     * preventing SD card swaps or filename counter resets (DSC00001.JPG) from overwriting old favorites.
     */
    fun compute(fileName: String, capturedTimeKey: String, fileSizeBytes: Long): String {
        val raw = "${fileName.trim().uppercase(Locale.US)}|${capturedTimeKey.trim()}|$fileSizeBytes"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(24)
        for (i in 0 until 12) {
            sb.append(String.format(Locale.US, "%02x", digest[i]))
        }
        return sb.toString()
    }

    /**
     * Strictly accepts only JPEG files (.jpg / .jpeg) and filters out Sony RAW (.ARW), HEIF,
     * video files, and macOS AppleDouble hidden metadata files (._DSCxxxx.JPG).
     */
    fun isJpegFileName(fileName: String): Boolean {
        val clean = fileName.trim().substringAfterLast('/')
        if (clean.isEmpty() || clean.startsWith(".")) return false
        val lower = clean.lowercase(Locale.US)
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg")
    }
}
