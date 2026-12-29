package com.sonylink.data.cache

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.min

/**
 * Dual-zone storage manager:
 * - [favoritesDir]: permanent offline storage for hearted photos (never auto-cleaned)
 * - [sessionCacheDir]: temporary storage for MTP thumbnails/originals & FTP incoming photos,
 *   bounded by [maxQuotaBytes] (default 2 GB) with oldest-first rolling eviction + 1-tap clear.
 */
class CacheQuotaManager(
    rootDir: File,
    @Volatile var maxQuotaBytes: Long = DEFAULT_QUOTA_BYTES
) {
    val favoritesDir: File = File(rootDir, "favorites").apply { mkdirs() }
    val sessionCacheDir: File = File(rootDir, "session_cache").apply { mkdirs() }
    val thumbsDir: File = File(sessionCacheDir, "thumbs").apply { mkdirs() }
    val originalsDir: File = File(sessionCacheDir, "originals").apply { mkdirs() }
    val ftpIncomingDir: File = File(sessionCacheDir, "ftp").apply { mkdirs() }

    private val quotaMutex = Mutex()

    fun favoriteFileFor(photoId: String, fileName: String, isOriginal: Boolean): File {
        val suffix = if (isOriginal) "orig" else "prev"
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(favoritesDir, "${photoId}_${suffix}_$safeName")
    }

    fun thumbFileFor(photoId: String): File = File(thumbsDir, "$photoId.jpg")

    fun originalCacheFileFor(photoId: String, fileName: String): File {
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(originalsDir, "${photoId}_$safeName")
    }

    suspend fun getSessionCacheBytes(): Long = withContext(Dispatchers.IO) {
        listRegularFiles(sessionCacheDir).sumOf { it.length() }
    }

    /**
     * Enforces rolling quota on [sessionCacheDir] only; [favoritesDir] is never touched.
     * Evicts oldest files until usage drops to 85% of [maxQuotaBytes].
     */
    suspend fun enforceQuota(): Long = quotaMutex.withLock {
        withContext(Dispatchers.IO) {
            val files = listRegularFiles(sessionCacheDir)
                .filter { !it.name.endsWith(".part") }
            var totalBytes = files.sumOf { it.length() }
            if (totalBytes <= maxQuotaBytes) return@withContext 0L

            val targetBytes = (maxQuotaBytes * 0.85).toLong()
            var freed = 0L
            val sortedOldestFirst = files.sortedBy { it.lastModified() }
            for (file in sortedOldestFirst) {
                if (totalBytes <= targetBytes) break
                val len = file.length()
                if (file.delete()) {
                    totalBytes -= len
                    freed += len
                }
            }
            freed
        }
    }

    /**
     * One-tap cleanup of all non-favorite temporary cached files.
     * Never deletes anything in [favoritesDir].
     */
    suspend fun clearSessionCache(): Long = quotaMutex.withLock {
        withContext(Dispatchers.IO) {
            var freed = 0L
            for (file in listRegularFiles(sessionCacheDir)) {
                val len = file.length()
                if (file.delete()) {
                    freed += len
                }
            }
            thumbsDir.mkdirs()
            originalsDir.mkdirs()
            ftpIncomingDir.mkdirs()
            freed
        }
    }

    /**
     * Generates an EXIF-orientation-corrected thumbnail JPEG atomically via `.part` temp file
     * so interrupted writes can never leave a corrupted/gray thumbnail on disk.
     */
    suspend fun generateThumbnail(
        sourceJpeg: File,
        destThumb: File,
        maxDimension: Int = 560
    ): Boolean = withContext(Dispatchers.IO) {
        val tempFile = File(destThumb.parentFile ?: sessionCacheDir, ".${destThumb.name}.part")
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourceJpeg.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching false

            var sampleSize = 1
            val longest = max(bounds.outWidth, bounds.outHeight)
            while (longest / (sampleSize * 2) >= maxDimension) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(sourceJpeg.absolutePath, decodeOpts)
                ?: return@runCatching false

            val rotated = applyExifOrientation(sourceJpeg, decoded)
            try {
                destThumb.parentFile?.mkdirs()
                tempFile.delete()
                FileOutputStream(tempFile).use { out ->
                    val ok = rotated.compress(Bitmap.CompressFormat.JPEG, 86, out)
                    if (!ok) {
                        tempFile.delete()
                        return@runCatching false
                    }
                    out.fd.sync()
                }
            } finally {
                if (rotated !== decoded) decoded.recycle()
                rotated.recycle()
            }

            if (!isValidJpegFile(tempFile)) {
                tempFile.delete()
                return@runCatching false
            }

            if (destThumb.exists()) destThumb.delete()
            if (!tempFile.renameTo(destThumb)) {
                tempFile.copyTo(destThumb, overwrite = true)
                tempFile.delete()
            }
            isValidJpegFile(destThumb)
        }.onFailure {
            tempFile.delete()
        }.getOrDefault(false)
    }

    private fun applyExifOrientation(file: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(file).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)
    }

    private fun listRegularFiles(dir: File): List<File> {
        if (!dir.exists()) return emptyList()
        return dir.walkTopDown().filter { it.isFile }.toList()
    }

    companion object {
        const val DEFAULT_QUOTA_BYTES: Long = 2L * 1024L * 1024L * 1024L // 2 GB
        private const val MIN_VALID_JPEG_BYTES = 128
        private const val EOI_TAIL_WINDOW_BYTES = 64

        /**
         * Verifies JPEG Start-Of-Image (FF D8) and End-Of-Image (FF D9) markers within the trailing
         * window (tolerating camera padding zeros after EOI) to reject 0-byte or truncated buffers.
         */
        fun isValidJpegBytes(bytes: ByteArray?): Boolean {
            if (bytes == null || bytes.size < MIN_VALID_JPEG_BYTES) return false
            if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return false
            val start = (bytes.size - EOI_TAIL_WINDOW_BYTES).coerceAtLeast(2)
            for (i in bytes.size - 2 downTo start) {
                if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD9.toByte()) {
                    return true
                }
            }
            return false
        }

        /**
         * Fast seek-based JPEG integrity check reading only the first 2 bytes and last 64 bytes.
         */
        fun isValidJpegFile(file: File?): Boolean {
            if (file == null || !file.exists() || !file.isFile) return false
            val len = file.length()
            if (len < MIN_VALID_JPEG_BYTES.toLong()) return false
            return runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    val header = ByteArray(2)
                    if (raf.read(header) != 2) return@use false
                    if (header[0] != 0xFF.toByte() || header[1] != 0xD8.toByte()) return@use false

                    val tailLen = min(len, EOI_TAIL_WINDOW_BYTES.toLong()).toInt()
                    val tail = ByteArray(tailLen)
                    raf.seek(len - tailLen)
                    raf.readFully(tail)
                    for (i in tail.size - 2 downTo 0) {
                        if (tail[i] == 0xFF.toByte() && tail[i + 1] == 0xD9.toByte()) {
                            return@use true
                        }
                    }
                    false
                }
            }.getOrDefault(false)
        }

        /**
         * Writes bytes to a hidden `.part` file, fsyncs, and atomically renames into [destFile].
         */
        fun writeBytesAtomically(destFile: File, bytes: ByteArray): Boolean {
            if (bytes.isEmpty()) return false
            val parent = destFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tempFile = File(parent, ".${destFile.name}.part")
            return runCatching {
                tempFile.delete()
                FileOutputStream(tempFile).use { fos ->
                    fos.write(bytes)
                    fos.fd.sync()
                }
                if (destFile.exists()) destFile.delete()
                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = true)
                    tempFile.delete()
                }
                destFile.exists() && destFile.length() == bytes.size.toLong()
            }.onFailure {
                tempFile.delete()
            }.getOrDefault(false)
        }
    }
}
