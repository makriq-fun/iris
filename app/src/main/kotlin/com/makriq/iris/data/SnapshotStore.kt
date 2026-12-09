package com.makriq.iris.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Saves full-resolution snapshots into `Pictures/Iris` in the system gallery
 * and maintains lightweight per-camera preview thumbnails for the Home screen.
 */
class SnapshotStore(private val context: Context) {

    private val thumbDir = File(context.cacheDir, "camera_thumbs").apply { mkdirs() }

    private val _thumbVersions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val thumbVersions: StateFlow<Map<String, Long>> = _thumbVersions.asStateFlow()

    fun thumbnailFile(serial: String): File = File(thumbDir, "${sanitize(serial)}.jpg")

    suspend fun savePreviewThumbnail(serial: String, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        val target = thumbnailFile(serial)
        val tmp = File(thumbDir, "${sanitize(serial)}.tmp")
        runCatching {
            val scaled = scaleDown(bitmap, maxDim = 960)
            FileOutputStream(tmp).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 84, out)
            }
            if (scaled !== bitmap) scaled.recycle()
            if (!tmp.renameTo(target)) {
                target.writeBytes(tmp.readBytes())
                runCatching { tmp.delete() }
            }
            _thumbVersions.update { it + (serial to System.currentTimeMillis()) }
        }
    }

    suspend fun saveToGallery(bitmap: Bitmap, namePrefix: String = "iris"): Uri? =
        withContext(Dispatchers.IO) {
            val fileName = "${namePrefix}_${System.currentTimeMillis()}.jpg"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + File.separator + "Iris",
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext null
                val ok = runCatching {
                    resolver.openOutputStream(uri)?.use { out ->
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out))
                    } ?: error("Cannot open output stream")
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }.isSuccess
                if (!ok) {
                    runCatching { resolver.delete(uri, null, null) }
                    return@withContext null
                }
                uri
            } else {
                val dir = File(
                    context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
                    "Iris",
                ).apply { mkdirs() }
                val file = File(dir, fileName)
                runCatching {
                    FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) }
                }.getOrNull() ?: return@withContext null
                Uri.fromFile(file)
            }
        }

    suspend fun savePreviewThumbnailBytes(serial: String, jpegBytes: ByteArray) =
        withContext(Dispatchers.IO) {
            if (jpegBytes.isEmpty()) return@withContext
            val target = thumbnailFile(serial)
            val tmp = File(thumbDir, "${sanitize(serial)}.tmp")
            runCatching {
                tmp.writeBytes(jpegBytes)
                if (!tmp.renameTo(target)) {
                    target.writeBytes(jpegBytes)
                    runCatching { tmp.delete() }
                }
                _thumbVersions.update { it + (serial to System.currentTimeMillis()) }
            }
        }

    suspend fun saveVideoToGallery(
        fileName: String,
        writer: suspend (OutputStream) -> Boolean,
    ): Uri? = withContext(Dispatchers.IO) {
        val safeName = fileName.ifBlank { "iris_${System.currentTimeMillis()}.mp4" }
            .let { if (it.endsWith(".mp4", ignoreCase = true)) it else "$it.mp4" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, safeName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + File.separator + "Iris",
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext null
            val ok = runCatching {
                val written = resolver.openOutputStream(uri)?.use { out -> writer(out) } ?: false
                check(written)
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }.isSuccess
            if (!ok) {
                runCatching { resolver.delete(uri, null, null) }
                return@withContext null
            }
            uri
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir,
                "Iris",
            ).apply { mkdirs() }
            val file = File(dir, safeName)
            val ok = runCatching {
                FileOutputStream(file).use { out -> writer(out) }
            }.getOrDefault(false)
            if (!ok) {
                runCatching { file.delete() }
                return@withContext null
            }
            Uri.fromFile(file)
        }
    }

    private fun scaleDown(source: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(source.width, source.height)
        if (maxSide <= maxDim || source.width <= 0 || source.height <= 0) return source
        val ratio = maxDim.toFloat() / maxSide
        return Bitmap.createScaledBitmap(
            source,
            (source.width * ratio).toInt().coerceAtLeast(1),
            (source.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun sanitize(serial: String): String =
        serial.replace(Regex("[^a-zA-Z0-9_-]"), "_")
}
