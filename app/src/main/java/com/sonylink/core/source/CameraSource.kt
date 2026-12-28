package com.sonylink.core.source

import com.sonylink.core.model.PhotoItem
import com.sonylink.core.model.TransportType
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Unified camera media source abstraction.
 *
 * v1 implementations:
 * - UsbMtpSource: wired USB-C MTP full SD card JPEG reader with on-demand original download
 * - WifiFtpSource: wireless fixed-IP Wi-Fi Direct + embedded PASV FTP event-driven receiver
 *
 * v2 reserved extension:
 * - SshPtpIpSource: wireless SSH tunnel (port 22 -> 127.0.0.1:15740) + PTP/IP full SD card reader
 */
interface CameraSource {
    val transportType: TransportType
    val photosFlow: StateFlow<List<PhotoItem>>

    suspend fun start()
    suspend fun stop()

    /**
     * Incremental sync invoked every 1.5s ONLY while the app is visible in the foreground.
     * Event-driven sources (like FTP) may treat this as a lightweight no-op health check.
     */
    suspend fun syncIncremental(): Boolean

    /**
     * Downloads the full-resolution JPEG on demand (primarily for USB MTP or future PTP/IP).
     */
    suspend fun downloadOriginal(photo: PhotoItem): Result<File>

    /**
     * Deletes the given photos from this source and cleans up associated temporary cache files.
     */
    suspend fun deletePhotos(photos: List<PhotoItem>): Int
}
