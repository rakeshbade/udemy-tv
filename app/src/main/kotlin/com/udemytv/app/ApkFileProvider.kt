package com.udemytv.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Minimal read-only ContentProvider serving downloaded APK updates from cacheDir/updates
 * so Android 7+ package installers can read content:// URIs without FileUriExposedException
 * and without requiring AndroidX FileProvider dependencies.
 */
class ApkFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String {
        val file = resolveUpdateFile(uri)
        return if (file?.name?.endsWith(".apk", ignoreCase = true) == true) {
            APK_MIME_TYPE
        } else {
            "application/octet-stream"
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = resolveUpdateFile(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val row = Array<Any?>(cols.size) { idx ->
            when (cols[idx]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> if (file.exists()) file.length() else 0L
                else -> null
            }
        }
        return MatrixCursor(cols, 1).apply { addRow(row) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("Only read mode is supported")
        }
        val file = resolveUpdateFile(uri) ?: throw FileNotFoundException("Invalid update URI")
        if (!file.exists() || !file.isFile) {
            throw FileNotFoundException("Update APK not found: ${file.name}")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("Read-only provider")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("Read-only provider")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int {
        throw UnsupportedOperationException("Read-only provider")
    }

    private fun resolveUpdateFile(uri: Uri): File? {
        val ctx = context ?: return null
        val segment = uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: return null
        val safeName = File(segment).name
        if (safeName != segment || safeName == "." || safeName == "..") return null
        return File(updatesDir(ctx), safeName)
    }

    companion object {
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        fun updatesDir(context: Context): File {
            return File(context.cacheDir, "updates").apply { mkdirs() }
        }

        fun uriFor(context: Context, apkFile: File): Uri {
            return Uri.Builder()
                .scheme("content")
                .authority("${context.packageName}.apkprovider")
                .appendPath(apkFile.name)
                .build()
        }
    }
}
