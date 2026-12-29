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
import com.sonylink.data.local.DeletedPhotoDao
import com.sonylink.data.local.DeletedPhotoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Wired USB-C MTP CameraSource backed by Android's native C++ [MtpDevice].
 *
 * - Strictly filters out RAW (.ARW) & videos, showing only JPEG (.JPG / .JPEG).
 * - Loads all camera JPEGs (including previously deleted ones so [PhotoRepository] routes
 *   them into the collapsible 「已删除」 section on reconnect, where tapping still loads full JPEG).
 * - Writes thumbnails atomically after JPEG SOI/EOI validation and self-heals any missing or
 *   corrupted thumbnails on subsequent syncs or original downloads.
 * - Serializes all USB MTP transactions with [usbMutex] so incremental 1.5s sync never collides
 *   with an active original download.
 */
class UsbMtpSource(
    private val usbManager: UsbManager,
    private val usbDevice: UsbDevice,
    private val cacheManager: CacheQuotaManager,
    private val cachedPhotoDao: CachedPhotoDao,
    private val deletedPhotoDao: DeletedPhotoDao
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

    /**
     * Opens the USB MTP session quickly without running the initial SD card scan, so
     * [com.sonylink.core.source.ConnectionCoordinator] can launch [syncIncremental] in a
     * cancellable job without blocking disconnect handling.
     */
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
     * Clears in-session permanently dismissed IDs/handles so removed blacklist entries
     * can be re-discovered on the next [syncIncremental] pass.
     */
    suspend fun clearDismissed(ids: Set<String>? = null) = withContext(Dispatchers.IO) {
        usbMutex.withLock {
            if (ids == null) {
                dismissedIds.clear()
                knownHandles.removeAll(dismissedHandles)
                dismissedHandles.clear()
            } else if (ids.isNotEmpty()) {
                dismissedIds.removeAll(ids)
                knownHandles.removeAll(dismissedHandles)
                dismissedHandles.clear()
            }
        }
    }

    /**
     * Fast incremental MTP object handle diff with self-healing for missing/corrupt thumbnails.
     * Blacklisted photos remain discoverable on reconnect so the repository routes them into the
     * collapsible 「已删除」 section instead of hiding them irreversibly.
     */
    override suspend fun syncIncremental(): Boolean = withContext(Dispatchers.IO) {
        val healedItems = mutableListOf<PhotoItem>()
        val newlyLoaded = mutableListOf<PhotoItem>()
        var removedHandles = emptySet<Int>()

        usbMutex.withLock {
            val dev = mtpDevice ?: return@withContext false
            val storageIds = runCatching { dev.storageIds }.getOrNull() ?: return@withContext false

            // 1. Self-healing pass: repair any existing items whose thumbnail is missing or truncated
            val itemsNeedingThumbRepair = _photosFlow.value.filter { item ->
                val handle = item.mtpObjectHandle
                if (handle == null || item.id in dismissedIds) return@filter false
                val thumbValid = item.thumbnailPath?.let(::File)?.let { CacheQuotaManager.isValidJpegFile(it) } == true
                !thumbValid
            }
            for (item in itemsNeedingThumbRepair) {
                if (!coroutineContext.isActive || mtpDevice == null) break
                val handle = item.mtpObjectHandle ?: continue
                val thumbFile = cacheManager.thumbFileFor(item.id)
                val existingOrig = item.originalPath?.let(::File)?.takeIf { CacheQuotaManager.isValidJpegFile(it) }

                val repairedPath = when {
                    CacheQuotaManager.isValidJpegFile(thumbFile) -> thumbFile.absolutePath
                    existingOrig != null -> {
                        if (cacheManager.generateThumbnail(existingOrig, thumbFile)) {
                            thumbFile.absolutePath
                        } else {
                            existingOrig.absolutePath
                        }
                    }
                    else -> {
                        val thumbBytes = runCatching { dev.getThumbnail(handle) }.getOrNull()
                        if (CacheQuotaManager.isValidJpegBytes(thumbBytes)) {
                            if (CacheQuotaManager.writeBytesAtomically(thumbFile, thumbBytes!!)) {
                                thumbFile.absolutePath
                            } else {
                                null
                            }
                        } else {
                            if (runCatching { dev.storageIds }.getOrNull() == null) break
                            null
                        }
                    }
                }

                if (repairedPath != null) {
                    healedItems.add(item.copy(thumbnailPath = repairedPath))
                }
            }

            // 2. Discover current JPEG object handles
            val currentHandles = LinkedHashSet<Int>()
            for (storageId in storageIds) {
                if (!coroutineContext.isActive || mtpDevice == null) break
                val exifJpegHandles = runCatching {
                    dev.getObjectHandles(storageId, MtpConstants.FORMAT_EXIF_JPEG, 0)
                }.getOrNull()
                if (exifJpegHandles != null && exifJpegHandles.isNotEmpty()) {
                    exifJpegHandles.forEach { currentHandles.add(it) }
                } else {
                    runCatching { dev.getObjectHandles(storageId, 0, 0) }
                        .getOrNull()
                        ?.forEach { currentHandles.add(it) }
                }
            }

            if (currentHandles.isEmpty() && runCatching { dev.storageIds }.getOrNull() == null) {
                return@withContext false
            }

            removedHandles = knownHandles - currentHandles
            if (removedHandles.isNotEmpty()) {
                knownHandles.removeAll(removedHandles)
            }

            // 3. Process newest handles first; never mark handles as known if USB drops mid-transfer
            val newHandles = currentHandles
                .filter { it !in knownHandles && it !in dismissedHandles }
                .sortedDescending()
            for (handle in newHandles) {
                if (!coroutineContext.isActive || mtpDevice == null) break

                val info = runCatching { dev.getObjectInfo(handle) }.getOrNull()
                if (info == null) {
                    if (runCatching { dev.storageIds }.getOrNull() == null) break
                    knownHandles.add(handle)
                    continue
                }

                val name = info.name?.trim().orEmpty()
                if (!PhotoFingerprint.isJpegFileName(name)) {
                    knownHandles.add(handle)
                    continue
                }

                val sizeBytes = info.compressedSizeLong
                val createdMs = info.dateCreated.takeIf { it > 0L } ?: System.currentTimeMillis()
                val rawThumbBytes = runCatching { dev.getThumbnail(handle) }.getOrNull()
                val validThumbBytes = rawThumbBytes?.takeIf { CacheQuotaManager.isValidJpegBytes(it) }
                val thumbExif = if (validThumbBytes != null) {
                    ExifParser.parseBytes(validThumbBytes, fallbackEpochMs = createdMs)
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

                if (photoId in dismissedIds) {
                    dismissedHandles.add(handle)
                    knownHandles.add(handle)
                    continue
                }

                val thumbFile = cacheManager.thumbFileFor(photoId)
                val thumbAlreadyValid = CacheQuotaManager.isValidJpegFile(thumbFile)
                if (!thumbAlreadyValid) {
                    if (thumbFile.exists()) {
                        thumbFile.delete()
                    }
                    if (validThumbBytes != null) {
                        CacheQuotaManager.writeBytesAtomically(thumbFile, validThumbBytes)
                    } else if (runCatching { dev.storageIds }.getOrNull() == null) {
                        // USB cable was unplugged while fetching this thumbnail; leave handle unknown so replug retries
                        break
                    }
                }

                knownHandles.add(handle)

                val existingOrig = cacheManager.originalCacheFileFor(photoId, name)
                val hasOrig = CacheQuotaManager.isValidJpegFile(existingOrig)
                val finalThumbPath = when {
                    CacheQuotaManager.isValidJpegFile(thumbFile) -> thumbFile.absolutePath
                    hasOrig -> existingOrig.absolutePath
                    else -> null
                }

                val fullWidth = if (info.imagePixWidth > 0) info.imagePixWidth else thumbExif.width
                val fullHeight = if (info.imagePixHeight > 0) info.imagePixHeight else thumbExif.height

                newlyLoaded.add(
                    PhotoItem(
                        id = photoId,
                        fileName = name,
                        sourceType = TransportType.USB_MTP,
                        capturedEpochMs = if (thumbExif.capturedEpochMs > 0L) thumbExif.capturedEpochMs else createdMs,
                        fileSizeBytes = sizeBytes,
                        thumbnailPath = finalThumbPath,
                        originalPath = existingOrig.takeIf { hasOrig }?.absolutePath,
                        originalStatus = if (hasOrig) OriginalStatus.READY else OriginalStatus.NOT_DOWNLOADED,
                        mtpObjectHandle = handle,
                        exif = thumbExif.copy(width = fullWidth, height = fullHeight)
                    )
                )
            }
        }

        if (healedItems.isEmpty() && newlyLoaded.isEmpty() && removedHandles.isEmpty()) {
            return@withContext false
        }

        val toPersist = (healedItems + newlyLoaded).filterNot { it.id in dismissedIds }
        if (toPersist.isNotEmpty()) {
            cachedPhotoDao.upsertAll(toPersist.map { CachedPhotoEntity.fromPhotoItem(it) })
        }

        val healedMap = healedItems.associateBy { it.id }
        _photosFlow.update { existing ->
            val filteredExisting = existing
                .filterNot { it.mtpObjectHandle in removedHandles || it.id in dismissedIds }
                .map { item -> healedMap[item.id] ?: item }
            val filteredNew = newlyLoaded.filterNot { it.id in dismissedIds }
            val newIds = filteredNew.map { it.id }.toHashSet()
            val merged = filteredNew + filteredExisting.filterNot { it.id in newIds }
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
            if (CacheQuotaManager.isValidJpegFile(f)) return@withContext Result.success(f)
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
            val thumbFile = cacheManager.thumbFileFor(photo.id)
            if (!CacheQuotaManager.isValidJpegFile(thumbFile)) {
                if (thumbFile.exists()) thumbFile.delete()
                cacheManager.generateThumbnail(savedFile, thumbFile)
            }
            val finalThumbPath = thumbFile.takeIf { CacheQuotaManager.isValidJpegFile(it) }?.absolutePath
                ?: savedFile.absolutePath

            var updatedItem: PhotoItem? = null
            _photosFlow.update { list ->
                list.map { item ->
                    if (item.id == photo.id) {
                        item.copy(
                            thumbnailPath = finalThumbPath,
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
        val now = System.currentTimeMillis()
        val ids = photos.map { it.id }.toSet()
        val favRoot = runCatching { cacheManager.favoritesDir.canonicalPath }.getOrDefault("")

        val deletedRecords = photos.map { photo ->
            DeletedPhotoEntity(
                id = photo.id,
                fileName = photo.fileName,
                fileSizeBytes = photo.fileSizeBytes,
                deletedAtEpochMs = now
            )
        }
        deletedRecords.chunked(500).forEach { chunk ->
            deletedPhotoDao.upsertAll(chunk)
        }

        usbMutex.withLock {
            val dev = mtpDevice
            for (photo in photos) {
                dismissedIds.add(photo.id)
                photo.mtpObjectHandle?.let { handle ->
                    dismissedHandles.add(handle)
                    knownHandles.remove(handle)
                    // Best-effort camera card deletion; deletedPhotoDao routes the photo into
                    // 「已删除」 on reconnect even if camera firmware or SD lock blocks deleteObject.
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
