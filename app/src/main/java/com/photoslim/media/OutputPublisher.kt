package com.photoslim.media

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import java.io.File

/**
 * Publishes a verified HEIC into shared storage. The row stays IS_PENDING (invisible to
 * Gallery and Google Photos) until every byte is written, and is deleted on any failure.
 */
object OutputPublisher {

    const val OUTPUT_RELATIVE_PATH = "DCIM/PhotoSlim/"
    const val HEIC_MIME = "image/heic"

    data class Published(val uri: Uri, val displayName: String)

    fun publish(
        resolver: ContentResolver,
        file: File,
        sourceName: String,
        dateTakenMs: Long?,
        relativePath: String = OUTPUT_RELATIVE_PATH,
    ): Published {
        val name = CollisionNamer.resolve(CollisionNamer.heicName(sourceName), existingNames(resolver, relativePath))
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, HEIC_MIME)
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
            if (dateTakenMs != null) put(MediaStore.Images.Media.DATE_TAKEN, dateTakenMs)
        }
        val uri = resolver.insert(CameraSource.collection, values)
            ?: throw IllegalStateException("MediaStore refused to create $relativePath$name")
        try {
            resolver.openOutputStream(uri, "w")?.use { out ->
                file.inputStream().use { it.copyTo(out, 1 shl 16) }
            } ?: throw IllegalStateException("Cannot open output stream for $uri")
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            if (resolver.update(uri, done, null, null) != 1) {
                throw IllegalStateException("Could not publish $uri")
            }
            return Published(uri, name)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    /** Names already in the output folder, including our own pending rows. */
    private fun existingNames(resolver: ContentResolver, relativePath: String): Set<String> {
        val names = HashSet<String>()
        val args = android.os.Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(relativePath))
            if (android.os.Build.VERSION.SDK_INT >= 30) putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        @Suppress("DEPRECATION")
        val collection = if (android.os.Build.VERSION.SDK_INT >= 30) CameraSource.collection
        else MediaStore.setIncludePending(CameraSource.collection)
        resolver.query(collection, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), args, null)?.use { c ->
            while (c.moveToNext()) c.getString(0)?.let(names::add)
        }
        return names
    }
}
