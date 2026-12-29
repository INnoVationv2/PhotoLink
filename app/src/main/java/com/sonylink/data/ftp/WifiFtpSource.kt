package com.sonylink.data.ftp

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max

/**
 * Wireless FTP CameraSource backed by [EmbeddedFtpServer].
 *
 * Uses event-driven `STOR` completion (0ms arrival, zero risk of half-written corrupted JPEGs)
 * rather than directory polling. Soft-deleted and re-uploaded blacklisted photos remain stored so
 * [com.sonylink.data.local.PhotoRepository] routes them into the collapsible 「已删除」 section.
 */
class WifiFtpSource(
    val ftpServer: EmbeddedFtpServer,
    private val cacheManager: CacheQuotaManager,
    private val cachedPhotoDao: CachedPhotoDao,
    private val deletedPhotoDao: DeletedPhotoDao
) : CameraSource {

    override val transportType: TransportType = TransportType.WIFI_FTP

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var collectJob: Job? = null

    private val _photosFlow = MutableStateFlow<List<PhotoItem>>(emptyList())
    override val photosFlow: StateFlow<List<PhotoItem>> = _photosFlow.asStateFlow()

    private val _receivedCountThisSession = MutableStateFlow(0)
    val receivedCountThisSession: StateFlow<Int> = _receivedCountThisSession.asStateFlow()

    suspend fun loadCachedPhotos() = withContext(Dispatchers.IO) {
        val cached = cachedPhotoDao.getAll()
            .mapNotNull { entity ->
                val item = entity.toPhotoItem()
                val validOrig = item.originalPath?.let(::File)?.takeIf { CacheQuotaManager.isValidJpegFile(it) }
                val validThumb = item.thumbnailPath?.let(::File)?.takeIf { CacheQuotaManager.isValidJpegFile(it) }

                val healedThumbPath = when {
                    validThumb != null -> validThumb.absolutePath
                    validOrig != null -> {
                        val thumbFile = cacheManager.thumbFileFor(item.id)
                        if (cacheManager.generateThumbnail(validOrig, thumbFile)) {
                            thumbFile.absolutePath
                        } else {
                            validOrig.absolutePath
                        }
                    }
                    else -> null
                }

                if (healedThumbPath == null && validOrig == null) {
                    null
                } else {
                    item.copy(
                        thumbnailPath = healedThumbPath,
                        originalPath = validOrig?.absolutePath
                    )
                }
            }
        if (cached.isNotEmpty() && _photosFlow.value.isEmpty()) {
            _photosFlow.value = cached
        }
    }

    override suspend fun start() {
        loadCachedPhotos()
        if (collectJob?.isActive != true) {
            collectJob = scope.launch {
                ftpServer.receivedPhotos.collect { incoming ->
                    processIncomingPhoto(incoming)
                }
            }
        }
        ftpServer.start()
    }

    override suspend fun stop() {
        collectJob?.cancel()
        collectJob = null
        ftpServer.stop()
    }

    override suspend fun syncIncremental(): Boolean {
        // FTP is 100% event-driven on file upload completion; no folder polling needed.
        return false
    }

    override suspend fun downloadOriginal(photo: PhotoItem): Result<File> {
        // In FTP mode, the file pushed by the camera is already stored locally.
        val path = photo.originalPath ?: photo.thumbnailPath
        val file = path?.let { File(it) }
        return if (file != null && CacheQuotaManager.isValidJpegFile(file)) {
            Result.success(file)
        } else {
            Result.failure(IllegalStateException("本地无线缓存文件不存在"))
        }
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

        for (photo in photos) {
            listOfNotNull(photo.originalPath, photo.thumbnailPath).distinct().forEach { path ->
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

    fun clearInMemoryList() {
        _photosFlow.value = emptyList()
        _receivedCountThisSession.value = 0
    }

    private suspend fun processIncomingPhoto(incoming: ReceivedFtpPhoto) = withContext(Dispatchers.IO) {
        val file = incoming.savedFile
        if (!file.exists()) return@withContext

        val exif = ExifParser.parseFile(file)
        val timeKey = exif.capturedAtText ?: exif.capturedEpochMs.toString()
        val id = PhotoFingerprint.compute(
            fileName = incoming.originalFileName,
            capturedTimeKey = timeKey,
            fileSizeBytes = file.length()
        )

        val thumbFile = cacheManager.thumbFileFor(id)
        val thumbOk = cacheManager.generateThumbnail(file, thumbFile)
        val longestSide = max(exif.width, exif.height)
        val origStatus = if (longestSide in 1..2400) {
            OriginalStatus.PREVIEW_2M
        } else {
            OriginalStatus.READY
        }

        val item = PhotoItem(
            id = id,
            fileName = incoming.originalFileName,
            sourceType = TransportType.WIFI_FTP,
            capturedEpochMs = if (exif.capturedEpochMs > 0L) exif.capturedEpochMs else incoming.receivedAtEpochMs,
            fileSizeBytes = file.length(),
            thumbnailPath = if (thumbOk) thumbFile.absolutePath else file.absolutePath,
            originalPath = file.absolutePath,
            originalStatus = origStatus,
            exif = exif
        )

        cachedPhotoDao.upsert(CachedPhotoEntity.fromPhotoItem(item))
        _receivedCountThisSession.update { it + 1 }
        _photosFlow.update { current ->
            val nameKey = item.fileName.trim().uppercase(Locale.US)
            listOf(item) + current.filterNot { existing ->
                existing.id == item.id ||
                    (item.fileSizeBytes > 0L &&
                        existing.fileSizeBytes == item.fileSizeBytes &&
                        existing.fileName.trim().uppercase(Locale.US) == nameKey)
            }
        }

        cacheManager.enforceQuota()
    }
}
