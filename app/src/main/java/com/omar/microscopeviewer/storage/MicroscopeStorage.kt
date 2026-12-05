package com.omar.microscopeviewer.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.omar.microscopeviewer.settings.SettingsStore
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** [relativePath]/[displayName] is the human-readable save location, e.g.
 *  "Pictures/MicroscopeViewer/20260908/20260908_163529.jpg". */
data class CaptureResult(val uri: Uri, val relativePath: String, val displayName: String) {
    val displayPath: String get() = "$relativePath/$displayName"
}

/**
 * Session/project folder management + MediaStore writes (design doc
 * Section 7 `storage` module, Section 9 naming convention). Phase 1 has no
 * session/project UI yet (that's Phase 2), so every capture currently goes
 * under a single date-based default session per Section 9's fallback rule.
 *
 * Writes via MediaStore rather than app-private storage so captures show up
 * in the device's normal Files/Gallery apps, per Section 7 (there's no
 * in-app gallery — the system one already covers browsing, per design
 * discussion 2026-09-08: redundant to duplicate that). Branches on SDK_INT
 * per Section 11 item 7: RELATIVE_PATH-based insert on API 29+ (scoped
 * storage), legacy DATA-path insert below that (needs
 * WRITE_EXTERNAL_STORAGE, declared maxSdkVersion=28 in the manifest).
 */
object MicroscopeStorage {

    private const val RELATIVE_DIR = "Pictures/MicroscopeViewer"
    private const val MAX_NAME_LENGTH = 40

    fun dateFolderName(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    /** The folder from the settings, or one named for today. */
    fun defaultSessionName(context: Context): String =
        cleanName(SettingsStore.get(context).current.folderName).ifEmpty { dateFolderName() }

    /** [text] made safe to use as a file or folder name; may come back empty. */
    fun cleanName(text: String): String = text
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
        .trim()
        // A leading dot hides the file; "." and ".." aren't names at all.
        .trimStart('.')
        .take(MAX_NAME_LENGTH)
        .trim()

    /**
     * Copies [sourceFile] (e.g. a temp/cache file the UVC library just
     * wrote a JPEG to) into MediaStore under
     * Pictures/MicroscopeViewer/<sessionName>/<timestamp>.jpg, then deletes
     * the source.
     */
    fun insertCapture(
        context: Context,
        sourceFile: File,
        sessionName: String = defaultSessionName(context)
    ): CaptureResult {
        val result = insertCapture(context, sessionName) { out ->
            sourceFile.inputStream().use { it.copyTo(out) }
        }
        sourceFile.delete()
        return result
    }

    /**
     * JPEG-encodes [bitmap] directly into MediaStore — used for freeze-frame
     * captures (design doc Section 6/12 step 3), where the frame shown on
     * screen is a static Bitmap the app already grabbed, not the library's
     * live stream, so there's no source file to copy from.
     */
    fun insertCapture(
        context: Context,
        bitmap: Bitmap,
        sessionName: String = defaultSessionName(context)
    ): CaptureResult = insertCapture(context, sessionName) { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
    }

    /**
     * Copies a finished MP4 into the same folder as the snapshots, named for
     * when recording started. The caller owns [sourceFile].
     */
    fun insertVideo(
        context: Context,
        sourceFile: File,
        startedOn: Date,
        sessionName: String = defaultSessionName(context)
    ): CaptureResult = insert(
        context, sessionName, startedOn, "mp4", "video/mp4", MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    ) { out -> sourceFile.inputStream().use { it.copyTo(out) } }

    private fun insertCapture(context: Context, sessionName: String, writeBytes: (OutputStream) -> Unit): CaptureResult =
        insert(
            context, sessionName, Date(), "jpg", "image/jpeg", MediaStore.Images.Media.EXTERNAL_CONTENT_URI, writeBytes
        )

    private fun insert(
        context: Context,
        sessionName: String,
        takenOn: Date,
        extension: String,
        mimeType: String,
        collection: Uri,
        writeBytes: (OutputStream) -> Unit
    ): CaptureResult {
        val prefix = cleanName(SettingsStore.get(context).current.filePrefix)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(takenOn)
        val displayName = (if (prefix.isEmpty()) stamp else "${prefix}_$stamp") + ".$extension"
        val relativePath = "$RELATIVE_DIR/$sessionName"

        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                // Hidden from other apps until fully written.
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val inserted = context.contentResolver.insert(collection, values)
                ?: throw IOException("MediaStore insert failed")
            try {
                context.contentResolver.openOutputStream(inserted)?.use { writeBytes(it) }
                    ?: throw IOException("Could not open output stream for $inserted")
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(inserted, done, null, null)
            } catch (e: Exception) {
                context.contentResolver.delete(inserted, null, null)
                throw e
            }
            inserted
        } else {
            @Suppress("DEPRECATION")
            val targetDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "MicroscopeViewer/$sessionName"
            )
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                throw IOException("Could not create $targetDir")
            }
            val targetFile = File(targetDir, displayName)
            targetFile.outputStream().use { writeBytes(it) }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                @Suppress("DEPRECATION")
                put(MediaStore.MediaColumns.DATA, targetFile.absolutePath)
            }
            context.contentResolver.insert(collection, values)
                ?: throw IOException("MediaStore insert failed")
        }

        return CaptureResult(uri, relativePath, displayName)
    }
}
