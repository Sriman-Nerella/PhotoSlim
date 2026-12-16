package com.photoslim.media

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore

/** JPEGs the stock camera saved under DCIM/Camera. */
object CameraSource {

    const val CAMERA_RELATIVE_PATH = "DCIM/Camera/"

    data class Photo(
        val id: Long,
        val uri: Uri,
        val displayName: String,
        val size: Long,
        val dateTakenMs: Long?,
        val dateAddedSec: Long,
        val dateModifiedSec: Long,
        val width: Int,
        val height: Int,
    )

    val collection: Uri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

    private val projection = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.SIZE,
        MediaStore.Images.Media.DATE_TAKEN,
        MediaStore.Images.Media.DATE_ADDED,
        MediaStore.Images.Media.DATE_MODIFIED,
        MediaStore.Images.Media.WIDTH,
        MediaStore.Images.Media.HEIGHT,
    )

    private const val CAMERA_JPEG_SELECTION =
        "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Images.Media.MIME_TYPE} = ?"

    /** Newest first. Pending (still being written) items are excluded by MediaStore. */
    fun latest(resolver: ContentResolver, limit: Int): List<Photo> =
        query(resolver, CAMERA_JPEG_SELECTION, arrayOf("$CAMERA_RELATIVE_PATH%", "image/jpeg"),
            "${MediaStore.Images.Media.DATE_ADDED} DESC", limit)

    /**
     * Camera JPEGs added at or after [minDateAddedSec], oldest first. Only JPEGs under
     * DCIM/Camera are ever returned, so PhotoSlim's own HEIC output can never be picked up.
     */
    fun since(resolver: ContentResolver, minDateAddedSec: Long): List<Photo> =
        query(
            resolver,
            "$CAMERA_JPEG_SELECTION AND ${MediaStore.Images.Media.DATE_ADDED} >= ?",
            arrayOf("$CAMERA_RELATIVE_PATH%", "image/jpeg", minDateAddedSec.toString()),
            "${MediaStore.Images.Media.DATE_ADDED} ASC",
            Int.MAX_VALUE,
        )

    /** Current size of the file on disk (MediaStore's SIZE column can lag behind writes). */
    fun fileSize(resolver: ContentResolver, uri: Uri): Long? =
        runCatching { resolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull()

    /** The last [n] bytes of the file (or all of it if smaller), or null if unreadable. */
    fun readTail(resolver: ContentResolver, uri: Uri, n: Int): ByteArray? = runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { input ->
                val size = pfd.statSize
                val skip = (size - n).coerceAtLeast(0)
                input.channel.position(skip)
                input.readBytes()
            }
        }
    }.getOrNull()

    private fun query(
        resolver: ContentResolver,
        selection: String,
        args: Array<String>,
        sort: String,
        limit: Int,
    ): List<Photo> {
        val out = ArrayList<Photo>()
        resolver.query(collection, projection, selection, args, sort)?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val iName = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val iSize = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val iTaken = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val iAdded = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val iMod = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val iW = c.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val iH = c.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            while (c.moveToNext() && out.size < limit) {
                val id = c.getLong(iId)
                out += Photo(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    displayName = c.getString(iName) ?: "photo_$id.jpg",
                    size = c.getLong(iSize),
                    dateTakenMs = if (c.isNull(iTaken)) null else c.getLong(iTaken),
                    dateAddedSec = c.getLong(iAdded),
                    dateModifiedSec = c.getLong(iMod),
                    width = c.getInt(iW),
                    height = c.getInt(iH),
                )
            }
        }
        return out
    }
}
