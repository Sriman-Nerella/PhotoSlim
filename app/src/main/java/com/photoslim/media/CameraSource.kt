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

    /** Newest first. Pending (still being written) items are excluded by MediaStore. */
    fun latest(resolver: ContentResolver, limit: Int): List<Photo> {
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Images.Media.MIME_TYPE} = ?"
        val args = arrayOf("$CAMERA_RELATIVE_PATH%", "image/jpeg")
        val out = ArrayList<Photo>()
        resolver.query(collection, projection, selection, args, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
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
