package com.example.data.storage

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.data.model.AudioQuality
import com.example.data.model.BeatportException
import com.example.data.network.BeatportUrlParser
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

data class PreparedDestination(
    val finalFileName: String,
    val displayLocation: String,
    val outputStream: OutputStream,
    private val commitAction: () -> Unit,
    private val abortAction: () -> Unit,
) {
    fun commit() = commitAction()
    fun abort() = abortAction()
}

/**
 * Writes downloaded tracks to public Downloads/<subfolder>/ via MediaStore on API 29+
 * and legacy public storage with MediaScanner on API 24-28.
 */
class MediaStoreDownloader(private val context: Context) {

    private val appContext = context.applicationContext

    fun openDestination(
        fileName: String,
        quality: AudioQuality,
        subfolder: String,
    ): PreparedDestination {
        val safeFolder = BeatportUrlParser.sanitizeSubfolder(subfolder)
        val safeName = ensureExtension(fileName, quality.extension)

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            openMediaStoreDestination(safeName, quality.mimeType, safeFolder)
        } else {
            openLegacyDestination(safeName, quality.mimeType, safeFolder)
        }
    }

    private fun openMediaStoreDestination(
        safeName: String,
        mimeType: String,
        safeFolder: String,
    ): PreparedDestination {
        val resolver = appContext.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$safeFolder"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw BeatportException.Storage("Could not create file in Downloads/$safeFolder.")

        val stream = try {
            resolver.openOutputStream(uri)
                ?: throw BeatportException.Storage("Could not open output stream for $safeName.")
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            if (e is BeatportException) throw e
            throw BeatportException.Storage(e.message ?: "Storage write error.", e)
        }

        return PreparedDestination(
            finalFileName = safeName,
            displayLocation = "$relativePath/$safeName",
            outputStream = stream,
            commitAction = {
                val complete = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, complete, null, null)
            },
            abortAction = {
                runCatching { resolver.delete(uri, null, null) }
            },
        )
    }

    @Suppress("DEPRECATION")
    private fun openLegacyDestination(
        safeName: String,
        mimeType: String,
        safeFolder: String,
    ): PreparedDestination {
        val downloadsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val targetDir = File(downloadsRoot, safeFolder)
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw BeatportException.Storage("Could not create folder Downloads/$safeFolder. Check storage permission.")
        }

        val canonicalRoot = targetDir.canonicalPath
        val targetFile = deduplicateFile(targetDir, safeName)
        if (!targetFile.canonicalPath.startsWith(canonicalRoot + File.separator)) {
            throw BeatportException.Storage("Invalid destination file path.")
        }

        val stream = try {
            FileOutputStream(targetFile)
        } catch (e: Exception) {
            throw BeatportException.Storage("Unable to write to Downloads/$safeFolder. Grant storage permission and retry.", e)
        }

        val displayLocation = "${Environment.DIRECTORY_DOWNLOADS}/$safeFolder/${targetFile.name}"

        return PreparedDestination(
            finalFileName = targetFile.name,
            displayLocation = displayLocation,
            outputStream = stream,
            commitAction = {
                MediaScannerConnection.scanFile(
                    appContext,
                    arrayOf(targetFile.absolutePath),
                    arrayOf(mimeType),
                    null,
                )
            },
            abortAction = {
                runCatching {
                    if (targetFile.exists()) targetFile.delete()
                }
            },
        )
    }

    private fun deduplicateFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dotIndex = name.lastIndexOf('.')
        val base = if (dotIndex > 0) name.substring(0, dotIndex) else name
        val ext = if (dotIndex > 0) name.substring(dotIndex) else ""
        var counter = 1
        while (candidate.exists() && counter < 100) {
            candidate = File(dir, "$base ($counter)$ext")
            counter++
        }
        return candidate
    }

    private fun ensureExtension(fileName: String, expectedExt: String): String {
        val trimmed = fileName.trim()
        return if (trimmed.endsWith(".$expectedExt", ignoreCase = true)) {
            trimmed
        } else {
            "$trimmed.$expectedExt"
        }
    }
}
