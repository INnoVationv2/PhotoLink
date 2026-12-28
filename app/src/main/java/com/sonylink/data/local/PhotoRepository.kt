package com.sonylink.data.local

import android.content.Context
import android.net.Uri
import com.sonylink.core.model.FavoriteQuality
import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.source.ConnectionCoordinator
import com.sonylink.data.cache.CacheQuotaManager
import com.sonylink.data.exif.ExifParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Coordinates album state, offline favorites persistence, and minimal-operation Heart (❤) rules:
 *
 * 1. Tap ❤ BEFORE original is downloaded -> saves thumbnail + filename + EXIF to `favorites/`.
 * 2. Tap ❤ AFTER original is downloaded -> saves full JPEG + filename + EXIF to `favorites/`.
 * 3. Seamless Auto-Upgrade: If a photo was already hearted as THUMBNAIL and the user subsequently
 *    taps "显示原图", once the original finishes downloading, its favorite copy is silently
 *    upgraded to ORIGINAL without any extra tap.
 */
class PhotoRepository(
    private val appContext: Context,
    private val coordinator: ConnectionCoordinator,
    private val cacheManager: CacheQuotaManager,
    private val favoriteDao: FavoriteDao,
    private val cachedPhotoDao: CachedPhotoDao
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val favoriteEntitiesFlow = favoriteDao.observeAll()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val favoritesFlow: StateFlow<List<PhotoItem>> = favoriteEntitiesFlow
        .map { list -> list.map { it.toPhotoItem() } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val albumPhotosFlow: StateFlow<List<PhotoItem>> = combine(
        coordinator.activePhotosFlow,
        favoriteEntitiesFlow
    ) { albumList, favList ->
        val favMap = favList.associateBy { it.id }
        albumList.map { photo ->
            val fav = favMap[photo.id]
            if (fav != null) {
                val quality = runCatching { FavoriteQuality.valueOf(fav.quality) }
                    .getOrDefault(FavoriteQuality.THUMBNAIL)
                photo.copy(isFavorite = true, favoriteQuality = quality)
            } else {
                photo.copy(isFavorite = false, favoriteQuality = null)
            }
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    suspend fun toggleFavorite(photo: PhotoItem): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val existing = favoriteDao.getById(photo.id)
            if (existing != null) {
                runCatching { File(existing.savedFilePath).delete() }
                favoriteDao.deleteById(photo.id)
                false
            } else {
                val hasFullOriginal = photo.originalStatus == OriginalStatus.READY &&
                    photo.originalPath != null &&
                    File(photo.originalPath).exists()

                val sourcePath = if (hasFullOriginal) {
                    photo.originalPath!!
                } else {
                    photo.bestDisplayPath ?: error("当前照片尚无可用图像缓存")
                }
                val sourceFile = File(sourcePath)
                require(sourceFile.exists() && sourceFile.length() > 0L) { "照片源文件不存在" }

                val quality = if (hasFullOriginal) {
                    FavoriteQuality.ORIGINAL
                } else {
                    FavoriteQuality.THUMBNAIL
                }
                val destFile = cacheManager.favoriteFileFor(
                    photoId = photo.id,
                    fileName = photo.fileName,
                    isOriginal = hasFullOriginal
                )
                destFile.parentFile?.mkdirs()
                sourceFile.copyTo(destFile, overwrite = true)

                val exif = if (photo.exif.width > 0) photo.exif else ExifParser.parseFile(destFile)
                favoriteDao.upsert(
                    FavoriteEntity(
                        id = photo.id,
                        fileName = photo.fileName,
                        quality = quality.name,
                        savedFilePath = destFile.absolutePath,
                        focalLength = exif.focalLength,
                        aperture = exif.aperture,
                        shutterSpeed = exif.shutterSpeed,
                        iso = exif.iso,
                        capturedAtText = exif.capturedAtText,
                        capturedEpochMs = photo.capturedEpochMs,
                        fileSizeBytes = destFile.length(),
                        width = exif.width,
                        height = exif.height,
                        colorSpaceLabel = exif.colorSpaceLabel,
                        favoritedAtEpochMs = System.currentTimeMillis()
                    )
                )
                true
            }
        }
    }

    /**
     * Downloads full-resolution JPEG from camera and automatically upgrades an existing
     * THUMBNAIL favorite to ORIGINAL quality if previously hearted.
     */
    suspend fun loadOriginal(photo: PhotoItem): Result<File> = withContext(Dispatchers.IO) {
        val result = coordinator.downloadOriginal(photo)
        result.onSuccess { origFile ->
            val existingFav = favoriteDao.getById(photo.id)
            if (existingFav != null && existingFav.quality != FavoriteQuality.ORIGINAL.name) {
                runCatching {
                    val upgradedDest = cacheManager.favoriteFileFor(
                        photoId = photo.id,
                        fileName = photo.fileName,
                        isOriginal = true
                    )
                    origFile.copyTo(upgradedDest, overwrite = true)
                    if (existingFav.savedFilePath != upgradedDest.absolutePath) {
                        File(existingFav.savedFilePath).delete()
                    }
                    val fullExif = ExifParser.parseFile(upgradedDest)
                    favoriteDao.upsert(
                        existingFav.copy(
                            quality = FavoriteQuality.ORIGINAL.name,
                            savedFilePath = upgradedDest.absolutePath,
                            fileSizeBytes = upgradedDest.length(),
                            focalLength = fullExif.focalLength ?: existingFav.focalLength,
                            aperture = fullExif.aperture ?: existingFav.aperture,
                            shutterSpeed = fullExif.shutterSpeed ?: existingFav.shutterSpeed,
                            iso = fullExif.iso ?: existingFav.iso,
                            width = if (fullExif.width > 0) fullExif.width else existingFav.width,
                            height = if (fullExif.height > 0) fullExif.height else existingFav.height,
                            colorSpaceLabel = fullExif.colorSpaceLabel ?: existingFav.colorSpaceLabel
                        )
                    )
                }
            }
        }
        result
    }

    /**
     * Saves photo to Android MediaStore (Pictures/SonyLink/).
     * In USB MTP mode, automatically pulls the full JPEG first if not yet downloaded.
     */
    suspend fun saveToSystemGallery(photo: PhotoItem): Result<Uri> = withContext(Dispatchers.IO) {
        val existingOrig = photo.originalPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
        val fileToSave = when {
            existingOrig != null -> existingOrig
            photo.mtpObjectHandle != null -> {
                loadOriginal(photo).getOrElse { err ->
                    return@withContext Result.failure(err)
                }
            }
            else -> {
                photo.bestDisplayPath?.let { File(it) }?.takeIf { it.exists() }
                    ?: return@withContext Result.failure(IllegalStateException("找不到可保存的照片文件"))
            }
        }
        GallerySaver.saveJpegToGallery(appContext, fileToSave, photo.fileName)
    }

    suspend fun getSessionCacheBytes(): Long = cacheManager.getSessionCacheBytes()

    suspend fun deleteAlbumPhotos(photos: List<PhotoItem>): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            coordinator.deleteAlbumPhotos(photos)
        }
    }

    suspend fun deleteFavoritePhotos(photos: List<PhotoItem>): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            if (photos.isEmpty()) return@runCatching 0
            val ids = photos.map { it.id }.distinct()
            ids.chunked(500).forEach { chunk ->
                val entities = favoriteDao.getByIds(chunk)
                entities.forEach { entity ->
                    runCatching { File(entity.savedFilePath).delete() }
                }
                favoriteDao.deleteByIds(chunk)
            }
            ids.size
        }
    }

    suspend fun clearNonFavoriteCache(): Long = withContext(Dispatchers.IO) {
        val freed = cacheManager.clearSessionCache()
        cachedPhotoDao.clearAll()
        coordinator.wifiFtpSource.clearInMemoryList()
        freed
    }
}
