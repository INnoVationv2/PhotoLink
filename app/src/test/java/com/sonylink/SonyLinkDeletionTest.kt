package com.sonylink

import com.sonylink.core.model.OriginalStatus
import com.sonylink.core.model.PhotoFingerprint
import com.sonylink.core.model.PhotoItem
import com.sonylink.core.model.TransportType
import com.sonylink.data.cache.CacheQuotaManager
import com.sonylink.data.ftp.EmbeddedFtpServer
import com.sonylink.data.ftp.WifiFtpSource
import com.sonylink.data.local.CachedPhotoDao
import com.sonylink.data.local.CachedPhotoEntity
import com.sonylink.data.local.DeletedPhotoDao
import com.sonylink.data.local.DeletedPhotoEntity
import com.sonylink.data.local.DeletedPhotoFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket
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

private class FakeDeletedPhotoDao : DeletedPhotoDao {
    private val state = MutableStateFlow<LinkedHashMap<String, DeletedPhotoEntity>>(LinkedHashMap())

    override fun observeAll(): Flow<List<DeletedPhotoEntity>> =
        state.map { map -> map.values.sortedByDescending { it.deletedAtEpochMs } }

    override suspend fun getAll(): List<DeletedPhotoEntity> =
        state.value.values.sortedByDescending { it.deletedAtEpochMs }

    override suspend fun upsertAll(items: List<DeletedPhotoEntity>) {
        val next = LinkedHashMap(state.value)
        items.forEach { next[it.id] = it }
        state.value = next
    }

    override suspend fun deleteByIds(ids: List<String>) {
        val next = LinkedHashMap(state.value)
        ids.forEach { next.remove(it) }
        state.value = next
    }

    override suspend fun clearAll() {
        state.value = LinkedHashMap()
    }
}

private fun makeSyntheticJpeg(size: Int = 512, fill: Byte = 0x42): ByteArray {
    val bytes = ByteArray(size) { fill }
    bytes[0] = 0xFF.toByte()
    bytes[1] = 0xD8.toByte()
    bytes[2] = 0xFF.toByte()
    bytes[3] = 0xE0.toByte()
    bytes[size - 2] = 0xFF.toByte()
    bytes[size - 1] = 0xD9.toByte()
    return bytes
}

class SonyLinkDeletionTest {

    @Test
    fun `batch delete removes selected album photos and disk files while keeping unselected and favorites intact`() = runBlocking {
        val tempRoot = Files.createTempDirectory("sonylink_delete_test").toFile()
        try {
            val cacheManager = CacheQuotaManager(tempRoot)
            val dao = FakeCachedPhotoDao()
            val deletedDao = FakeDeletedPhotoDao()
            val ftpServer = EmbeddedFtpServer(incomingDir = cacheManager.ftpIncomingDir, port = 0)
            val source = WifiFtpSource(
                ftpServer = ftpServer,
                cacheManager = cacheManager,
                cachedPhotoDao = dao,
                deletedPhotoDao = deletedDao
            )

            fun seedCachedPhoto(id: String, name: String, ts: Long): Pair<File, File> {
                val orig = File(cacheManager.ftpIncomingDir, "${ts}__$name").apply {
                    writeBytes(makeSyntheticJpeg(2048, 0x42))
                }
                val thumb = cacheManager.thumbFileFor(id).apply {
                    writeBytes(makeSyntheticJpeg(512, 0x24))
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

            val favCopyOfP1 = cacheManager.favoriteFileFor("p1", "DSC0001.JPG", isOriginal = true).apply {
                writeBytes(makeSyntheticJpeg(2048, 0x7F))
            }

            source.loadCachedPhotos()
            assertEquals(3, source.photosFlow.value.size)

            val toDelete = source.photosFlow.value.filter { it.id == "p1" || it.id == "p3" }
            val deletedCount = source.deletePhotos(toDelete)

            assertEquals(2, deletedCount)
            assertEquals(listOf("p2"), source.photosFlow.value.map { it.id })
            assertEquals(listOf("p2"), dao.getAll().map { it.id })
            assertEquals(setOf("p1", "p3"), deletedDao.getAll().map { it.id }.toSet())

            assertFalse(orig1.exists())
            assertFalse(thumb1.exists())
            assertFalse(orig3.exists())
            assertFalse(thumb3.exists())

            assertTrue(orig2.exists())
            assertTrue(thumb2.exists())
            assertTrue("Independent copy in favorites/ must remain safe", favCopyOfP1.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `blacklisted photos still reload and ingest on live FTP so repository routes them to deleted section`() = runBlocking {
        val tempRoot = Files.createTempDirectory("sonylink_persist_delete").toFile()
        val cachedDao = FakeCachedPhotoDao()
        val deletedDao = FakeDeletedPhotoDao()
        val cacheManager = CacheQuotaManager(tempRoot)

        val deletedBytes = makeSyntheticJpeg(1024, 0x33)
        val deletedId = PhotoFingerprint.compute("DSC02001.JPG", "12-29 10:00:00", deletedBytes.size.toLong())

        val keptBytes = makeSyntheticJpeg(1280, 0x55)
        val keptId = PhotoFingerprint.compute("DSC02002.JPG", "12-29 10:01:00", keptBytes.size.toLong())

        val staleOrig = File(cacheManager.ftpIncomingDir, "100__DSC02001.JPG").apply { writeBytes(deletedBytes) }
        val staleThumb = cacheManager.thumbFileFor(deletedId).apply { writeBytes(makeSyntheticJpeg(256, 0x11)) }
        cachedDao.upsert(
            CachedPhotoEntity(
                id = deletedId,
                fileName = "DSC02001.JPG",
                sourceType = TransportType.WIFI_FTP.name,
                capturedEpochMs = 100L,
                fileSizeBytes = deletedBytes.size.toLong(),
                thumbnailPath = staleThumb.absolutePath,
                originalPath = staleOrig.absolutePath,
                originalStatus = OriginalStatus.READY.name,
                focalLength = null, aperture = null, shutterSpeed = null, iso = null,
                capturedAtText = null, width = 7008, height = 4672, colorSpaceLabel = null
            )
        )
        val keptOrig = File(cacheManager.ftpIncomingDir, "200__DSC02002.JPG").apply { writeBytes(keptBytes) }
        val keptThumb = cacheManager.thumbFileFor(keptId).apply { writeBytes(makeSyntheticJpeg(256, 0x22)) }
        cachedDao.upsert(
            CachedPhotoEntity(
                id = keptId,
                fileName = "DSC02002.JPG",
                sourceType = TransportType.WIFI_FTP.name,
                capturedEpochMs = 200L,
                fileSizeBytes = keptBytes.size.toLong(),
                thumbnailPath = keptThumb.absolutePath,
                originalPath = keptOrig.absolutePath,
                originalStatus = OriginalStatus.READY.name,
                focalLength = null, aperture = null, shutterSpeed = null, iso = null,
                capturedAtText = null, width = 7008, height = 4672, colorSpaceLabel = null
            )
        )

        deletedDao.upsertAll(
            listOf(
                DeletedPhotoEntity(
                    id = deletedId,
                    fileName = "DSC02001.JPG",
                    fileSizeBytes = deletedBytes.size.toLong(),
                    deletedAtEpochMs = 500L
                )
            )
        )

        val ftpServer = EmbeddedFtpServer(incomingDir = cacheManager.ftpIncomingDir, port = 0)
        val restartedSource = WifiFtpSource(
            ftpServer = ftpServer,
            cacheManager = cacheManager,
            cachedPhotoDao = cachedDao,
            deletedPhotoDao = deletedDao
        )
        try {
            restartedSource.start()
            // 1. Soft-deleted/blacklisted photo remains loaded so PhotoRepository routes it into 「已删除」
            val loadedIds = restartedSource.photosFlow.value.map { it.id }.toSet()
            assertEquals(setOf(keptId, deletedId), loadedIds)

            // 2. Re-uploading the blacklisted photo over live FTP ingests normally (not silently discarded)
            val port = ftpServer.actualBoundPort
            Socket("127.0.0.1", port).use { ctrl ->
                val reader = BufferedReader(InputStreamReader(ctrl.getInputStream(), Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(ctrl.getOutputStream(), Charsets.UTF_8))
                fun cmd(s: String): String {
                    writer.write("$s\r\n")
                    writer.flush()
                    return reader.readLine()
                }
                assertTrue(reader.readLine().startsWith("220"))
                assertTrue(cmd("USER sony").startsWith("331"))
                assertTrue(cmd("PASS 1234").startsWith("230"))
                assertTrue(cmd("TYPE I").startsWith("200"))

                val epsv = cmd("EPSV")
                assertTrue(epsv.startsWith("229"))
                val dataPort = epsv.substringAfter("(|||").substringBefore("|)").toInt()
                Socket("127.0.0.1", dataPort).use { ds ->
                    writer.write("STOR DSC02001.JPG\r\n")
                    writer.flush()
                    assertTrue(reader.readLine().startsWith("150"))
                    ds.getOutputStream().write(deletedBytes)
                    ds.getOutputStream().flush()
                }
                assertTrue(reader.readLine().startsWith("226"))
                cmd("QUIT")
            }

            delay(250L)
            val snapshot = DeletedPhotoFilter.fromEntities(deletedDao.getAll())
            val normalPhotos = restartedSource.photosFlow.value.filterNot {
                snapshot.isDeleted(it.id, it.fileName, it.fileSizeBytes)
            }
            val deletedPhotos = restartedSource.photosFlow.value.filter {
                snapshot.isDeleted(it.id, it.fileName, it.fileSizeBytes)
            }
            assertEquals(listOf(keptId), normalPhotos.map { it.id })
            assertEquals(1, deletedPhotos.size)
            assertEquals("DSC02001.JPG", deletedPhotos.first().fileName)
            assertTrue(
                "Blacklisted photo in deleted section must keep a valid file for full viewing",
                deletedPhotos.first().originalPath?.let(::File)?.exists() == true
            )
        } finally {
            restartedSource.stop()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `DeletedPhotoDao sorts descending and supports selective remove and clearAll while findMatchingIds handles cross-transport`() = runBlocking {
        val dao = FakeDeletedPhotoDao()
        val eOld = DeletedPhotoEntity("id_old", "DSC00001.JPG", 1000L, 100L)
        val eMid = DeletedPhotoEntity("id_mid", "DSC00002.JPG", 2000L, 300L)
        val eNew = DeletedPhotoEntity("id_new", "DSC00003.JPG", 3000L, 500L)
        dao.upsertAll(listOf(eOld, eMid, eNew))

        assertEquals(listOf("id_new", "id_mid", "id_old"), dao.getAll().map { it.id })

        val crossTransportPhoto = PhotoItem(
            id = "different_usb_id",
            fileName = "dsc00002.jpg",
            sourceType = TransportType.USB_MTP,
            capturedEpochMs = 999L,
            fileSizeBytes = 2000L,
            thumbnailPath = null,
            originalPath = null,
            originalStatus = OriginalStatus.NOT_DOWNLOADED
        )
        assertEquals(
            listOf("id_mid"),
            DeletedPhotoFilter.findMatchingIds(listOf(crossTransportPhoto), dao.getAll())
        )

        dao.deleteByIds(listOf("id_mid"))
        assertEquals(listOf("id_new", "id_old"), dao.getAll().map { it.id })

        dao.clearAll()
        assertTrue(dao.getAll().isEmpty())
    }

    @Test
    fun `DeletedPhotoFilter matches exact id or case-insensitive name and size without blocking reset counters`() {
        val snapshot = DeletedPhotoFilter.fromEntities(
            listOf(
                DeletedPhotoEntity(
                    id = "abc123",
                    fileName = "DSC00001.JPG",
                    fileSizeBytes = 11_420_000L,
                    deletedAtEpochMs = 1_000L
                )
            )
        )

        // Exact ID match
        assertTrue(snapshot.isDeleted("abc123", "OTHER.JPG", 999L))
        // Cross-transport timestamp mismatch: same filename (different case) + exact size
        assertTrue(snapshot.isDeleted("different_id", "dsc00001.jpg", 11_420_000L))
        // Freshly shot photo after SD card counter reset: same name, different byte size -> ALLOWED
        assertFalse(snapshot.isDeleted("new_card_id", "DSC00001.JPG", 10_850_111L))
        // Zero size must not wildcard-match unrelated IDs
        val zeroSnapshot = DeletedPhotoFilter.fromEntities(
            listOf(DeletedPhotoEntity("z1", "DSC00001.JPG", 0L, 1_000L))
        )
        assertFalse(zeroSnapshot.isDeleted("other_id", "DSC00001.JPG", 0L))
    }
}
