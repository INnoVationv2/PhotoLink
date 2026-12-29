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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.sonylink.core.model.ExifInfo
import com.sonylink.core.model.FavoriteQuality
import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.model.TransportType
import kotlinx.coroutines.flow.Flow
import java.util.Locale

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

@Entity(tableName = "deleted_photos")
data class DeletedPhotoEntity(
    @PrimaryKey val id: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val deletedAtEpochMs: Long
)

/**
 * Pure blocklist matcher for persistently suppressed deleted photos.
 * Matches exact fingerprint IDs as well as case-insensitive (fileName, fileSizeBytes) pairs
 * for positive byte sizes so cross-transport (USB/FTP) timestamp differences never re-import
 * a deleted photo, while a freshly shot photo with a reset counter and different byte size is allowed.
 */
object DeletedPhotoFilter {
    data class Snapshot(
        val ids: Set<String>,
        val nameAndSizes: Set<Pair<String, Long>>
    ) {
        fun isDeleted(photoId: String, fileName: String, fileSizeBytes: Long): Boolean {
            if (photoId in ids) return true
            if (fileSizeBytes > 0L) {
                val key = fileName.trim().uppercase(Locale.US) to fileSizeBytes
                if (key in nameAndSizes) return true
            }
            return false
        }
    }

    fun fromEntities(entities: List<DeletedPhotoEntity>): Snapshot {
        if (entities.isEmpty()) return Snapshot(emptySet(), emptySet())
        val ids = HashSet<String>(entities.size)
        val nameAndSizes = HashSet<Pair<String, Long>>(entities.size)
        for (entity in entities) {
            ids.add(entity.id)
            if (entity.fileSizeBytes > 0L) {
                nameAndSizes.add(entity.fileName.trim().uppercase(Locale.US) to entity.fileSizeBytes)
            }
        }
        return Snapshot(ids = ids, nameAndSizes = nameAndSizes)
    }

    /**
     * Returns the exact primary-key IDs of [entities] that match any item in [photos],
     * covering cross-transport matches where the entity ID differs from [PhotoItem.id]
     * but case-insensitive (fileName, fileSizeBytes) matches.
     */
    fun findMatchingIds(
        photos: List<PhotoItem>,
        entities: List<DeletedPhotoEntity>
    ): List<String> {
        if (photos.isEmpty() || entities.isEmpty()) return emptyList()
        val photoIds = photos.map { it.id }.toHashSet()
        val photoNameAndSizes = photos.mapNotNull { photo ->
            if (photo.fileSizeBytes > 0L) {
                photo.fileName.trim().uppercase(Locale.US) to photo.fileSizeBytes
            } else {
                null
            }
        }.toHashSet()
        return entities.mapNotNull { entity ->
            val idMatch = entity.id in photoIds
            val nameSizeMatch = entity.fileSizeBytes > 0L &&
                (entity.fileName.trim().uppercase(Locale.US) to entity.fileSizeBytes) in photoNameAndSizes
            if (idMatch || nameSizeMatch) entity.id else null
        }.distinct()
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

@Dao
interface DeletedPhotoDao {
    @Query("SELECT * FROM deleted_photos ORDER BY deletedAtEpochMs DESC")
    fun observeAll(): Flow<List<DeletedPhotoEntity>>

    @Query("SELECT * FROM deleted_photos ORDER BY deletedAtEpochMs DESC")
    suspend fun getAll(): List<DeletedPhotoEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<DeletedPhotoEntity>)

    @Query("DELETE FROM deleted_photos WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM deleted_photos")
    suspend fun clearAll()
}

@Database(
    entities = [FavoriteEntity::class, CachedPhotoEntity::class, DeletedPhotoEntity::class],
    version = 2,
    exportSchema = false
)
abstract class SonyLinkDatabase : RoomDatabase() {
    abstract fun favoriteDao(): FavoriteDao
    abstract fun cachedPhotoDao(): CachedPhotoDao
    abstract fun deletedPhotoDao(): DeletedPhotoDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `deleted_photos` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `fileName` TEXT NOT NULL,
                        `fileSizeBytes` INTEGER NOT NULL,
                        `deletedAtEpochMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: SonyLinkDatabase? = null

        fun getInstance(context: Context): SonyLinkDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SonyLinkDatabase::class.java,
                    "sonylink.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
