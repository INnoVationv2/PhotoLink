package com.sonylink.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.sonylink.core.model.ExifInfo
import com.sonylink.core.model.FavoriteQuality
import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.model.TransportType
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val id: String,
    val fileName: String,
    val quality: String,
    val savedFilePath: String,
    val focalLength: String?,
    val aperture: String?,
    val shutterSpeed: String?,
    val iso: String?,
    val capturedAtText: String?,
    val capturedEpochMs: Long,
    val fileSizeBytes: Long,
    val width: Int,
    val height: Int,
    val colorSpaceLabel: String?,
    val favoritedAtEpochMs: Long
) {
    fun toPhotoItem(): PhotoItem {
        val favQuality = runCatching { FavoriteQuality.valueOf(quality) }
            .getOrDefault(FavoriteQuality.THUMBNAIL)
        val isOrig = favQuality == FavoriteQuality.ORIGINAL
        return PhotoItem(
            id = id,
            fileName = fileName,
            sourceType = TransportType.WIFI_FTP,
            capturedEpochMs = capturedEpochMs,
            fileSizeBytes = fileSizeBytes,
            thumbnailPath = savedFilePath,
            originalPath = if (isOrig) savedFilePath else null,
            originalStatus = if (isOrig) OriginalStatus.READY else OriginalStatus.NOT_DOWNLOADED,
            exif = ExifInfo(
                focalLength = focalLength,
                aperture = aperture,
                shutterSpeed = shutterSpeed,
                iso = iso,
                capturedAtText = capturedAtText,
                capturedEpochMs = capturedEpochMs,
                width = width,
                height = height,
                colorSpaceLabel = colorSpaceLabel
            ),
            isFavorite = true,
            favoriteQuality = favQuality
        )
    }
}

@Entity(tableName = "cached_photos")
data class CachedPhotoEntity(
    @PrimaryKey val id: String,
    val fileName: String,
    val sourceType: String,
    val capturedEpochMs: Long,
    val fileSizeBytes: Long,
    val thumbnailPath: String?,
    val originalPath: String?,
    val originalStatus: String,
    val focalLength: String?,
    val aperture: String?,
    val shutterSpeed: String?,
    val iso: String?,
    val capturedAtText: String?,
    val width: Int,
    val height: Int,
    val colorSpaceLabel: String?
) {
    fun toPhotoItem(): PhotoItem {
        val transport = runCatching { TransportType.valueOf(sourceType) }
            .getOrDefault(TransportType.WIFI_FTP)
        val status = runCatching { OriginalStatus.valueOf(originalStatus) }
            .getOrDefault(OriginalStatus.NOT_DOWNLOADED)
        return PhotoItem(
            id = id,
            fileName = fileName,
            sourceType = transport,
            capturedEpochMs = capturedEpochMs,
            fileSizeBytes = fileSizeBytes,
            thumbnailPath = thumbnailPath,
            originalPath = originalPath,
            originalStatus = status,
            exif = ExifInfo(
                focalLength = focalLength,
                aperture = aperture,
                shutterSpeed = shutterSpeed,
                iso = iso,
                capturedAtText = capturedAtText,
                capturedEpochMs = capturedEpochMs,
                width = width,
                height = height,
                colorSpaceLabel = colorSpaceLabel
            )
        )
    }

    companion object {
        fun fromPhotoItem(item: PhotoItem): CachedPhotoEntity = CachedPhotoEntity(
            id = item.id,
            fileName = item.fileName,
            sourceType = item.sourceType.name,
            capturedEpochMs = item.capturedEpochMs,
            fileSizeBytes = item.fileSizeBytes,
            thumbnailPath = item.thumbnailPath,
            originalPath = item.originalPath,
            originalStatus = item.originalStatus.name,
            focalLength = item.exif.focalLength,
            aperture = item.exif.aperture,
            shutterSpeed = item.exif.shutterSpeed,
            iso = item.exif.iso,
            capturedAtText = item.exif.capturedAtText,
            width = item.exif.width,
            height = item.exif.height,
            colorSpaceLabel = item.exif.colorSpaceLabel
        )
    }
}

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites ORDER BY favoritedAtEpochMs DESC")
    fun observeAll(): Flow<List<FavoriteEntity>>

    @Query("SELECT * FROM favorites WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): FavoriteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM favorites WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<FavoriteEntity>

    @Query("DELETE FROM favorites WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)
}

@Dao
interface CachedPhotoDao {
    @Query("SELECT * FROM cached_photos ORDER BY capturedEpochMs DESC")
    suspend fun getAll(): List<CachedPhotoEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedPhotoEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: CachedPhotoEntity)

    @Query("DELETE FROM cached_photos WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM cached_photos")
    suspend fun clearAll()
}

@Database(
    entities = [FavoriteEntity::class, CachedPhotoEntity::class],
    version = 1,
    exportSchema = false
)
abstract class SonyLinkDatabase : RoomDatabase() {
    abstract fun favoriteDao(): FavoriteDao
    abstract fun cachedPhotoDao(): CachedPhotoDao

    companion object {
        @Volatile
        private var INSTANCE: SonyLinkDatabase? = null

        fun getInstance(context: Context): SonyLinkDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SonyLinkDatabase::class.java,
                    "sonylink.db"
                ).fallbackToDestructiveMigration().build().also { INSTANCE = it }
            }
        }
    }
}
