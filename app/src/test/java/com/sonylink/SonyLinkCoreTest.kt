package com.sonylink

import com.sonylink.core.model.ExifInfo
import com.sonylink.core.model.PhotoFingerprint
import com.sonylink.data.cache.CacheQuotaManager
import com.sonylink.data.exif.ExifParser
import com.sonylink.data.ftp.EmbeddedFtpServer
import com.sonylink.data.ftp.ReceivedFtpPhoto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.file.Files

class SonyLinkCoreTest {

    @Test
    fun `jpeg filter strictly accepts JPG and rejects ARW RAW and macOS AppleDouble files`() {
        assertTrue(PhotoFingerprint.isJpegFileName("DSC01234.JPG"))
        assertTrue(PhotoFingerprint.isJpegFileName("dsc01234.jpeg"))
        assertTrue(PhotoFingerprint.isJpegFileName("/DCIM/100MSDCF/DSC09999.JPG"))

        assertFalse(PhotoFingerprint.isJpegFileName("DSC01234.ARW"))
        assertFalse(PhotoFingerprint.isJpegFileName("DSC01234.HIF"))
        assertFalse(PhotoFingerprint.isJpegFileName("C0001.MP4"))
        assertFalse(PhotoFingerprint.isJpegFileName("._DSC01234.JPG"))
        assertFalse(PhotoFingerprint.isJpegFileName(""))
    }

    @Test
    fun `fingerprint prevents SD card counter reset filename collisions`() {
        val card1Id = PhotoFingerprint.compute("DSC00001.JPG", "12-28 10:15:00", 11_420_000L)
        val card2Id = PhotoFingerprint.compute("DSC00001.JPG", "12-29 14:22:10", 10_980_120L)
        val sameCard1Id = PhotoFingerprint.compute("dsc00001.jpg", "12-28 10:15:00", 11_420_000L)

        assertEquals(card1Id, sameCard1Id)
        assertNotEquals(card1Id, card2Id)
        assertEquals(24, card1Id.length)
    }

    @Test
    fun `exif formatting renders crisp camera parameters`() {
        assertEquals("35mm", ExifParser.formatFocalLength(35.0))
        assertEquals("24.5mm", ExifParser.formatFocalLength(24.5))
        assertEquals("f/1.8", ExifParser.formatAperture(1.8))
        assertEquals("f/4", ExifParser.formatAperture(4.0))
        assertEquals("1/500s", ExifParser.formatShutterSpeed(0.002))
        assertEquals("2s", ExifParser.formatShutterSpeed(2.0))

        val summary = ExifInfo(
            focalLength = "35mm",
            aperture = "f/1.8",
            shutterSpeed = "1/500s",
            iso = "ISO 200"
        ).summaryLine()
        assertEquals("35mm  ·  f/1.8  ·  1/500s  ·  ISO 200", summary)
    }

    @Test
    fun `cache quota manager evicts oldest session files while never touching favorites`() = runBlocking {
        val tempRoot = Files.createTempDirectory("sonylink_quota_test").toFile()
        try {
            val manager = CacheQuotaManager(rootDir = tempRoot, maxQuotaBytes = 10_000L)

            val favFile = manager.favoriteFileFor("fav1", "DSC0001.JPG", isOriginal = true)
            favFile.writeBytes(ByteArray(8_000) { 0x11 })

            val oldTemp = manager.originalCacheFileFor("old1", "DSC0002.JPG")
            oldTemp.writeBytes(ByteArray(6_000) { 0x22 })
            oldTemp.setLastModified(1_000L)

            val newTemp = manager.originalCacheFileFor("new1", "DSC0003.JPG")
            newTemp.writeBytes(ByteArray(6_000) { 0x33 })
            newTemp.setLastModified(9_000L)

            val freed = manager.enforceQuota()
            assertTrue(freed >= 6_000L)
            assertFalse("Oldest temp cache file should be evicted", oldTemp.exists())
            assertTrue("Newest temp cache file should be kept", newTemp.exists())
            assertTrue("Favorite file must never be evicted", favFile.exists())

            manager.clearSessionCache()
            assertEquals(0L, manager.getSessionCacheBytes())
            assertTrue("Favorite file must survive one-tap session cache clear", favFile.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `embedded FTP server streams JPEG atomically via PASV and discards RAW without disk bloat`() = runBlocking {
        val tempDir = Files.createTempDirectory("sonylink_ftp_test").toFile()
        val server = EmbeddedFtpServer(incomingDir = tempDir, port = 0)
        try {
            server.start()
            val boundPort = server.actualBoundPort
            assertTrue(boundPort > 0)

            val subscribed = CompletableDeferred<Unit>()
            val nextReceivedDeferred = async(Dispatchers.Default) {
                withTimeout(5_000L) {
                    server.receivedPhotos
                        .onSubscription { subscribed.complete(Unit) }
                        .first()
                }
            }
            subscribed.await()

            val sampleJpegBytes = byteArrayOf(
                0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
                1, 2, 3, 4, 5, 6, 7, 8, 9,
                0xFF.toByte(), 0xD9.toByte()
            )

            Socket("127.0.0.1", boundPort).use { ctrl ->
                val reader = BufferedReader(InputStreamReader(ctrl.getInputStream(), Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(ctrl.getOutputStream(), Charsets.UTF_8))

                fun sendCmd(cmd: String): String {
                    writer.write("$cmd\r\n")
                    writer.flush()
                    return reader.readLine()
                }

                val banner = reader.readLine()
                assertTrue(banner.startsWith("220"))
                assertTrue(sendCmd("USER sony").startsWith("331"))
                assertTrue(sendCmd("PASS 1234").startsWith("230"))
                assertTrue(sendCmd("TYPE I").startsWith("200"))
                assertTrue(sendCmd("CWD /A7C2").startsWith("250"))

                // 1. Upload RAW (.ARW) -> should return 226 and write 0 files to disk
                val epsvRaw = sendCmd("EPSV")
                assertTrue(epsvRaw.startsWith("229"))
                val rawDataPort = epsvRaw.substringAfter("(|||").substringBefore("|)").toInt()
                Socket("127.0.0.1", rawDataPort).use { ds ->
                    writer.write("STOR DSC01001.ARW\r\n")
                    writer.flush()
                    assertTrue(reader.readLine().startsWith("150"))
                    ds.getOutputStream().write(ByteArray(4096) { 0x55 })
                    ds.getOutputStream().flush()
                }
                assertTrue(reader.readLine().startsWith("226"))
                assertEquals(0, tempDir.listFiles()?.size ?: 0)

                // 2. Upload JPEG (.JPG) via PASV -> should save atomically & emit event immediately
                val pasvLine = sendCmd("PASV")
                assertTrue(pasvLine.startsWith("227"))
                val nums = pasvLine.substringAfter('(').substringBefore(')').split(',').map { it.toInt() }
                val pasvPort = nums[4] * 256 + nums[5]

                Socket("127.0.0.1", pasvPort).use { ds ->
                    writer.write("STOR /DCIM/100MSDCF/DSC01001.JPG\r\n")
                    writer.flush()
                    assertTrue(reader.readLine().startsWith("150"))
                    ds.getOutputStream().write(sampleJpegBytes)
                    ds.getOutputStream().flush()
                }
                assertTrue(reader.readLine().startsWith("226"))
                assertTrue(sendCmd("QUIT").startsWith("221"))
            }

            val received: ReceivedFtpPhoto = nextReceivedDeferred.await()
            assertEquals("DSC01001.JPG", received.originalFileName)
            assertTrue(received.savedFile.exists())
            assertArrayEquals(sampleJpegBytes, received.savedFile.readBytes())
            assertTrue(tempDir.listFiles().orEmpty().none { it.name.endsWith(".part") })
        } finally {
            server.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `jpeg integrity validator and atomic writer reject truncated or empty thumbnails`() {
        val tempRoot = Files.createTempDirectory("sonylink_jpeg_valid").toFile()
        try {
            // Valid JPEG with trailing camera padding zeros after EOI (FF D9)
            val validBytes = ByteArray(256) { 0x44 }.apply {
                this[0] = 0xFF.toByte()
                this[1] = 0xD8.toByte()
                this[248] = 0xFF.toByte()
                this[249] = 0xD9.toByte()
                this[250] = 0x00
                this[251] = 0x00
            }
            assertTrue(CacheQuotaManager.isValidJpegBytes(validBytes))

            val dest = tempRoot.resolve("thumb.jpg")
            assertTrue(CacheQuotaManager.writeBytesAtomically(dest, validBytes))
            assertTrue(CacheQuotaManager.isValidJpegFile(dest))
            assertArrayEquals(validBytes, dest.readBytes())
            assertTrue(tempRoot.listFiles().orEmpty().none { it.name.endsWith(".part") })

            // Truncated JPEG missing EOI marker (simulates USB cable unplugged mid-transfer)
            val truncated = validBytes.copyOf(200)
            assertFalse(CacheQuotaManager.isValidJpegBytes(truncated))
            val truncatedFile = tempRoot.resolve("truncated.jpg").apply { writeBytes(truncated) }
            assertFalse(CacheQuotaManager.isValidJpegFile(truncatedFile))

            // 0-byte and non-JPEG files
            val emptyFile = tempRoot.resolve("empty.jpg").apply { writeBytes(ByteArray(0)) }
            val garbage = ByteArray(256) { 0x22 }
            val garbageFile = tempRoot.resolve("garbage.jpg").apply { writeBytes(garbage) }
            assertFalse(CacheQuotaManager.isValidJpegBytes(ByteArray(0)))
            assertFalse(CacheQuotaManager.isValidJpegBytes(garbage))
            assertFalse(CacheQuotaManager.isValidJpegFile(emptyFile))
            assertFalse(CacheQuotaManager.isValidJpegFile(garbageFile))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
