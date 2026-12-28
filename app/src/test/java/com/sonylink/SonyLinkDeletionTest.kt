package com.sonylink

import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.TransportType
import com.sonylink.data.cache.CacheQuotaManager
import com.sonylink.data.ftp.EmbeddedFtpServer
import com.sonylink.data.ftp.WifiFtpSource
import com.sonylink.data.local.CachedPhotoDao
import com.sonylink.data.local.CachedPhotoEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

private class FakeCachedPhotoDao : CachedPhotoDao {
    val rows = LinkedHashMap<String, CachedPhotoEntity>()

    override suspend fun getAll(): List<CachedPhotoEntity> =
        rows.values.sortedByDescending { it.capturedEpochMs }

    override suspend fun upsertAll(items: List<CachedPhotoEntity>) {
        items.forEach { rows[it.id] = it }
    }

    override suspend fun upsert(item: CachedPhotoEntity) {
        rows[item.id] = item
    }

    override suspend fun deleteByIds(ids: List<String>) {
        ids.forEach { rows.remove(it) }
    }

    override suspend fun clearAll() {
        rows.clear()
    }
}

class SonyLinkDeletionTest {

    @Test
    fun `batch delete removes selected album photos and disk files while keeping unselected and favorites intact`() = runBlocking {
        val tempRoot = Files.createTempDirectory("sonylink_delete_test").toFile()
        try {
            val cacheManager = CacheQuotaManager(tempRoot)
            val dao = FakeCachedPhotoDao()
            val ftpServer = EmbeddedFtpServer(incomingDir = cacheManager.ftpIncomingDir, port = 0)
            val source = WifiFtpSource(ftpServer = ftpServer, cacheManager = cacheManager, cachedPhotoDao = dao)

            fun seedCachedPhoto(id: String, name: String, ts: Long): Pair<File, File> {
                val orig = File(cacheManager.ftpIncomingDir, "${ts}__$name").apply {
                    writeBytes(ByteArray(2048) { 0x42 })
                }
                val thumb = cacheManager.thumbFileFor(id).apply {
                    writeBytes(ByteArray(512) { 0x24 })
                }
                val entity = CachedPhotoEntity(
                    id = id,
                    fileName = name,
                    sourceType = TransportType.WIFI_FTP.name,
                    capturedEpochMs = ts,
                    fileSizeBytes = orig.length(),
                    thumbnailPath = thumb.absolutePath,
                    originalPath = orig.absolutePath,
                    originalStatus = OriginalStatus.READY.name,
                    focalLength = "35mm",
                    aperture = "f/1.8",
                    shutterSpeed = "1/500s",
                    iso = "ISO 200",
                    capturedAtText = "12-28 16:00:00",
                    width = 7008,
                    height = 4672,
                    colorSpaceLabel = "sRGB"
                )
                runBlocking { dao.upsert(entity) }
                return orig to thumb
            }

            val (orig1, thumb1) = seedCachedPhoto("p1", "DSC0001.JPG", 1000L)
            val (orig2, thumb2) = seedCachedPhoto("p2", "DSC0002.JPG", 2000L)
            val (orig3, thumb3) = seedCachedPhoto("p3", "DSC0003.JPG", 3000L)

            // Also simulate an independent favorite copy of p1 inside favorites/
            val favCopyOfP1 = cacheManager.favoriteFileFor("p1", "DSC0001.JPG", isOriginal = true).apply {
                writeBytes(ByteArray(2048) { 0x7F })
            }

            source.loadCachedPhotos()
            assertEquals(3, source.photosFlow.value.size)

            // Select p1 and p3 for batch deletion, keep p2
            val toDelete = source.photosFlow.value.filter { it.id == "p1" || it.id == "p3" }
            val deletedCount = source.deletePhotos(toDelete)

            assertEquals(2, deletedCount)
            assertEquals(listOf("p2"), source.photosFlow.value.map { it.id })
            assertEquals(listOf("p2"), dao.getAll().map { it.id })

            // Verify p1 & p3 session_cache files are deleted from disk
            assertFalse(orig1.exists())
            assertFalse(thumb1.exists())
            assertFalse(orig3.exists())
            assertFalse(thumb3.exists())

            // Verify p2 files and favorites/ copy of p1 remain untouched
            assertTrue(orig2.exists())
            assertTrue(thumb2.exists())
            assertTrue("Independent copy in favorites/ must remain safe", favCopyOfP1.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
