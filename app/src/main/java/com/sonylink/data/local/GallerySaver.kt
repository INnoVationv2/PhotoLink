package com.sonylink.data.local

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object GallerySaver {

    /**
     * Saves a local JPEG file to Android system gallery under Pictures/SonyLink/.
     */
    suspend fun saveJpegToGallery(context: Context, sourceFile: File, displayFileName: String): Result<Uri> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(sourceFile.exists() && sourceFile.length() > 0L) { "照片文件不存在" }

                val resolver = context.contentResolver
                val cleanName = displayFileName.ifBlank { sourceFile.name }
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, cleanName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/SonyLink"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }

                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建系统相册条目")

                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { input ->
                            input.copyTo(out, bufferSize = 64 * 1024)
                        }
                    } ?: error("无法写入系统相册输出流")

                    val doneValues = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    resolver.update(uri, doneValues, null, null)
                    uri
                } catch (t: Throwable) {
                    resolver.delete(uri, null, null)
                    throw t
                }
            }
        }
}
