package com.sonylink.data.exif

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import com.sonylink.core.model.ExifInfo
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.roundToInt

object ExifParser {

    private val exifDateFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
    }

    private val displayDateFormat = ThreadLocal.withInitial {
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
    }

    fun parseFile(file: File): ExifInfo {
        if (!file.exists() || file.length() <= 0L) return ExifInfo()
        return runCatching {
            val exif = ExifInterface(file)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            extractFromExif(
                exif = exif,
                fallbackEpochMs = file.lastModified(),
                decodedWidth = bounds.outWidth,
                decodedHeight = bounds.outHeight,
                decodedColorSpaceName = bounds.outColorSpace?.name
            )
        }.getOrDefault(ExifInfo(capturedEpochMs = file.lastModified()))
    }

    fun parseBytes(bytes: ByteArray, fallbackEpochMs: Long = System.currentTimeMillis()): ExifInfo {
        if (bytes.isEmpty()) return ExifInfo(capturedEpochMs = fallbackEpochMs)
        return runCatching {
            val exif = bytes.inputStream().use { stream: InputStream -> ExifInterface(stream) }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            extractFromExif(
                exif = exif,
                fallbackEpochMs = fallbackEpochMs,
                decodedWidth = bounds.outWidth,
                decodedHeight = bounds.outHeight,
                decodedColorSpaceName = bounds.outColorSpace?.name
            )
        }.getOrDefault(ExifInfo(capturedEpochMs = fallbackEpochMs))
    }

    private fun extractFromExif(
        exif: ExifInterface,
        fallbackEpochMs: Long,
        decodedWidth: Int,
        decodedHeight: Int,
        decodedColorSpaceName: String?
    ): ExifInfo {
        val focal35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        val focalRaw = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
        val focalStr = when {
            focal35 > 0 -> "${focal35}mm"
            focalRaw > 0.0 -> formatFocalLength(focalRaw)
            else -> null
        }

        val apertureVal = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
        val apertureStr = if (apertureVal > 0.0) formatAperture(apertureVal) else null

        val exposureVal = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
        val shutterStr = if (exposureVal > 0.0) formatShutterSpeed(exposureVal) else null

        val isoAttr = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
            ?.takeIf { it.isNotBlank() }
        val isoStr = isoAttr?.let { "ISO $it" }

        val dateStr = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
        val parsedDate = dateStr?.let { raw ->
            runCatching { exifDateFormat.get()?.parse(raw) }.getOrNull()
        }
        val epochMs = parsedDate?.time ?: fallbackEpochMs
        val displayTime = parsedDate?.let { displayDateFormat.get()?.format(it) }

        val exifWidth = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
        val exifLength = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
        val width = if (decodedWidth > 0) decodedWidth else exifWidth
        val height = if (decodedHeight > 0) decodedHeight else exifLength

        val exifColorSpace = exif.getAttributeInt(ExifInterface.TAG_COLOR_SPACE, -1)
        val colorLabel = when {
            !decodedColorSpaceName.isNullOrBlank() && decodedColorSpaceName != "Unknown" -> decodedColorSpaceName
            exifColorSpace == ExifInterface.COLOR_SPACE_S_RGB -> "sRGB"
            exifColorSpace == ExifInterface.COLOR_SPACE_UNCALIBRATED -> "Adobe RGB"
            else -> null
        }

        return ExifInfo(
            focalLength = focalStr,
            aperture = apertureStr,
            shutterSpeed = shutterStr,
            iso = isoStr,
            capturedAtText = displayTime,
            capturedEpochMs = epochMs,
            width = width,
            height = height,
            colorSpaceLabel = colorLabel
        )
    }

    internal fun formatFocalLength(mm: Double): String {
        val rounded = (mm * 10.0).roundToInt() / 10.0
        return if (rounded % 1.0 == 0.0) {
            "${rounded.toInt()}mm"
        } else {
            String.format(Locale.US, "%.1fmm", rounded)
        }
    }

    internal fun formatAperture(fNumber: Double): String {
        val rounded = (fNumber * 10.0).roundToInt() / 10.0
        return if (rounded % 1.0 == 0.0) {
            "f/${rounded.toInt()}"
        } else {
            String.format(Locale.US, "f/%.1f", rounded)
        }
    }

    internal fun formatShutterSpeed(seconds: Double): String {
        if (seconds <= 0.0) return ""
        return if (seconds < 1.0) {
            val denom = (1.0 / seconds).roundToInt().coerceAtLeast(1)
            "1/${denom}s"
        } else {
            val rounded = (seconds * 10.0).roundToInt() / 10.0
            if (rounded % 1.0 == 0.0) "${rounded.toInt()}s" else String.format(Locale.US, "%.1fs", rounded)
        }
    }
}
