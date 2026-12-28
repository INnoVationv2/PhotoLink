package com.sonylink.data.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import com.sonylink.core.model.ExifInfo
import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoFingerprint
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.model.TransportType
import com.sonylink.core.source.CameraSource
import com.sonylink.data.cache.CacheQuotaManager
import com.sonylink.data.exif.ExifParser
import com.sonylink.data.local.CachedPhotoDao
import com.sonylink.data.local.CachedPhotoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Wired USB-C MTP CameraSource backed by Android's native C++ [MtpDevice].
 *
 * - Strictly filters out RAW (.ARW) & videos, showing only JPEG (.JPG / .JPEG).
 * - Loads lightweight thumbnails + embedded EXIF immediately; downloads full 33MP JPEG only when
 *   user taps "显示原图" or "保存到相册".
 * - Serializes all USB MTP transactions with [usbMutex] so incremental 1.5s sync never collides
 *   with an active original download.
 */
class UsbMtpSource(
    private val usbManager: UsbManager,
    private val usbDevice: UsbDevice,
    private val cacheManager: CacheQuotaManager,
    private val cachedPhotoDao: CachedPhotoDao
) : CameraSource {

    override val transportType: TransportType = TransportType.USB_MTP

    private val usbMutex = Mutex()
    private var mtpDevice: MtpDevice? = null
    private val knownHandles = HashSet<Int>()
    private val dismissedHandles = HashSet<Int>()
    private val dismissedIds = HashSet<String>()

    private val _photosFlow = MutableStateFlow<List<PhotoItem>>(emptyList())
    override val photosFlow: StateFlow<List<PhotoItem>> = _photosFlow.asStateFlow()

    val deviceDisplayName: String
        get() = usbDevice.productName?.takeIf { it.isNotBlank() } ?: "Sony A7C II (USB)"

    override suspend fun start(): Unit = withContext(Dispatchers.IO) {
        usbMutex.withLock {
            if (mtpDevice != null) return@withLock
            val connection = usbManager.openDevice(usbDevice)
                ?: error("无法打开 USB 设备连接（请确认已授予 USB 权限且相机处于 MTP 模式）")
            val dev = MtpDevice(usbDevice)
            if (!dev.open(connection)) {
                connection.close()
                error("MTP 会话初始化失败（请检查相机 USB 连接模式是否为 MTP）")
            }
            mtpDevice = dev
        }
        syncIncremental()
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        usbMutex.withLock {
            runCatching { mtpDevice?.close() }
            mtpDevice = null
            knownHandles.clear()
            dismissedHandles.clear()
            dismissedIds.clear()
        }
    }

    /**
     * Fast incremental MTP object handle diff.
     * Only fetches metadata & thumbnails for newly discovered JPEG handles.
     */
    override suspend fun syncIncremental(): Boolean = withContext(Dispatchers.IO) {
        val newlyLoaded = mutableListOf<PhotoItem>()
        var removedHandles = emptySet<Int>()

        usbMutex.withLock {
            val dev = mtpDevice ?: return@withContext false
            val storageIds = dev.storageIds ?: return@withContext false

            val currentHandles = LinkedHashSet<Int>()
            for (storageId in storageIds) {
                val exifJpegHandles = dev.getObjectHandles(storageId, MtpConstants.FORMAT_EXIF_JPEG, 0)
                if (exifJpegHandles != null && exifJpegHandles.isNotEmpty()) {
                    exifJpegHandles.forEach { currentHandles.add(it) }
                } else {
                    // Fallback scan in case camera exposes generic format codes
                    dev.getObjectHandles(storageId, 0, 0)?.forEach { currentHandles.add(it) }
                }
            }

            removedHandles = knownHandles - currentHandles
            if (removedHandles.isNotEmpty()) {
                knownHandles.removeAll(removedHandles)
            }

            // Process newest handles first (higher handle numbers / reverse camera write order)
            val newHandles = currentHandles
                .filter { it !in knownHandles && it !in dismissedHandles }
                .sortedDescending()
            for (handle in newHandles) {
                knownHandles.add(handle)
                val info = dev.getObjectInfo(handle) ?: continue
                val name = info.name?.trim().orEmpty()
                if (!PhotoFingerprint.isJpegFileName(name)) continue

                val sizeBytes = info.compressedSizeLong
                val createdMs = info.dateCreated.takeIf { it > 0L } ?: System.currentTimeMillis()
                val thumbBytes = runCatching { dev.getThumbnail(handle) }.getOrNull()
                val thumbExif = if (thumbBytes != null && thumbBytes.isNotEmpty()) {
                    ExifParser.parseBytes(thumbBytes, fallbackEpochMs = createdMs)
                } else {
                    ExifInfo(
                        capturedEpochMs = createdMs,
                        width = info.imagePixWidth,
                        height = info.imagePixHeight
                    )
                }

                val timeKey = thumbExif.capturedAtText ?: createdMs.toString()
                val photoId = PhotoFingerprint.compute(
                    fileName = name,
                    capturedTimeKey = timeKey,
                    fileSizeBytes = sizeBytes
                )
                if (photoId in dismissedIds) continue

                val thumbFile = cacheManager.thumbFileFor(photoId)
                if (!thumbFile.exists() && thumbBytes != null && thumbBytes.isNotEmpty()) {
                    runCatching {
                        thumbFile.parentFile?.mkdirs()
                        thumbFile.writeBytes(thumbBytes)
                    }
                }

                val existingOrig = cacheManager.originalCacheFileFor(photoId, name)
                val hasOrig = existingOrig.exists() && existingOrig.length() > 0L

                val fullWidth = if (info.imagePixWidth > 0) info.imagePixWidth else thumbExif.width
                val fullHeight = if (info.imagePixHeight > 0) info.imagePixHeight else thumbExif.height

                newlyLoaded.add(
                    PhotoItem(
                        id = photoId,
                        fileName = name,
                        sourceType = TransportType.USB_MTP,
                        capturedEpochMs = if (thumbExif.capturedEpochMs > 0L) thumbExif.capturedEpochMs else createdMs,
                        fileSizeBytes = sizeBytes,
                        thumbnailPath = thumbFile.takeIf { it.exists() }?.absolutePath,
                        originalPath = existingOrig.takeIf { hasOrig }?.absolutePath,
                        originalStatus = if (hasOrig) OriginalStatus.READY else OriginalStatus.NOT_DOWNLOADED,
                        mtpObjectHandle = handle,
                        exif = thumbExif.copy(width = fullWidth, height = fullHeight)
                    )
                )
            }
        }

        if (newlyLoaded.isEmpty() && removedHandles.isEmpty()) {
            return@withContext false
        }

        if (newlyLoaded.isNotEmpty()) {
            cachedPhotoDao.upsertAll(newlyLoaded.map { CachedPhotoEntity.fromPhotoItem(it) })
        }

        _photosFlow.update { existing ->
            val filteredExisting = if (removedHandles.isEmpty()) {
                existing
            } else {
                existing.filterNot { it.mtpObjectHandle in removedHandles }
            }
            val existingIds = newlyLoaded.map { it.id }.toHashSet()
            val merged = newlyLoaded + filteredExisting.filterNot { it.id in existingIds }
            merged.sortedWith(
                compareByDescending<PhotoItem> { it.capturedEpochMs }
                    .thenByDescending { it.mtpObjectHandle ?: 0 }
            )
        }
        true
    }

    override suspend fun downloadOriginal(photo: PhotoItem): Result<File> = withContext(Dispatchers.IO) {
        val existingPath = photo.originalPath
        if (existingPath != null) {
            val f = File(existingPath)
            if (f.exists() && f.length() > 0L) return@withContext Result.success(f)
        }

        val handle = photo.mtpObjectHandle
            ?: return@withContext Result.failure(IllegalStateException("该照片无有效 USB MTP 句柄"))

        val destFile = cacheManager.originalCacheFileFor(photo.id, photo.fileName)
        val tempFile = File(destFile.parentFile, ".${destFile.name}.part")

        updatePhotoStatus(photo.id, OriginalStatus.DOWNLOADING)

        val importedResult = runCatching {
            usbMutex.withLock {
                val dev = mtpDevice ?: error("USB 相机连接已断开")
                destFile.parentFile?.mkdirs()
                tempFile.delete()
                val ok = dev.importFile(handle, tempFile.absolutePath)
                if (!ok || !tempFile.exists() || tempFile.length() <= 0L) {
                    tempFile.delete()
                    error("从相机读取原图失败")
                }
                destFile.delete()
                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = true)
                    tempFile.delete()
                }
                destFile
            }
        }

        importedResult.onSuccess { savedFile ->
            val fullExif = ExifParser.parseFile(savedFile)
            // If thumbnail was missing earlier, generate one from the full JPEG now
            val thumbFile = cacheManager.thumbFileFor(photo.id)
            if (!thumbFile.exists()) {
                cacheManager.generateThumbnail(savedFile, thumbFile)
            }

            var updatedItem: PhotoItem? = null
            _photosFlow.update { list ->
                list.map { item ->
                    if (item.id == photo.id) {
                        item.copy(
                            thumbnailPath = item.thumbnailPath ?: thumbFile.takeIf { it.exists() }?.absolutePath,
                            originalPath = savedFile.absolutePath,
                            originalStatus = OriginalStatus.READY,
                            exif = fullExif
                        ).also { updatedItem = it }
                    } else {
                        item
                    }
                }
            }
            updatedItem?.let { cachedPhotoDao.upsert(CachedPhotoEntity.fromPhotoItem(it)) }
            cacheManager.enforceQuota()
        }.onFailure {
            tempFile.delete()
            updatePhotoStatus(photo.id, OriginalStatus.NOT_DOWNLOADED)
        }

        importedResult
    }

    override suspend fun deletePhotos(photos: List<PhotoItem>): Int = withContext(Dispatchers.IO) {
        if (photos.isEmpty()) return@withContext 0
        val ids = photos.map { it.id }.toSet()
        val favRoot = runCatching { cacheManager.favoritesDir.canonicalPath }.getOrDefault("")

        usbMutex.withLock {
            val dev = mtpDevice
            for (photo in photos) {
                dismissedIds.add(photo.id)
                photo.mtpObjectHandle?.let { handle ->
                    dismissedHandles.add(handle)
                    knownHandles.remove(handle)
                    // Best-effort camera card deletion; if camera firmware or SD lock blocks it,
                    // dismissedHandles prevents the photo from respawning during 1.5s sync.
                    runCatching { dev?.deleteObject(handle) }
                }
            }
        }

        for (photo in photos) {
            listOfNotNull(
                photo.originalPath,
                photo.thumbnailPath,
                cacheManager.originalCacheFileFor(photo.id, photo.fileName).absolutePath,
                cacheManager.thumbFileFor(photo.id).absolutePath
            ).distinct().forEach { path ->
                runCatching {
                    val f = File(path)
                    if (f.exists() && (favRoot.isEmpty() || !f.canonicalPath.startsWith(favRoot))) {
                        f.delete()
                    }
                }
            }
        }

        ids.chunked(500).forEach { chunk ->
            cachedPhotoDao.deleteByIds(chunk)
        }

        _photosFlow.update { current ->
            current.filterNot { it.id in ids }
        }
        photos.size
    }

    private fun updatePhotoStatus(photoId: String, status: OriginalStatus) {
        _photosFlow.update { list ->
            list.map { if (it.id == photoId) it.copy(originalStatus = status) else it }
        }
    }

    companion object {
        const val SONY_VENDOR_ID = 0x054C // 1356

        fun isCameraMtpDevice(device: UsbDevice): Boolean {
            if (device.vendorId == SONY_VENDOR_ID) return true
            if (device.deviceClass == android.hardware.usb.UsbConstants.USB_CLASS_STILL_IMAGE) return true
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == android.hardware.usb.UsbConstants.USB_CLASS_STILL_IMAGE) {
                    return true
                }
            }
            return false
        }
    }
}
