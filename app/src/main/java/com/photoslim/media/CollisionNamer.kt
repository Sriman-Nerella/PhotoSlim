package com.photoslim.media

object CollisionNamer {

    /** "IMG_20261216_101010.jpg" -> "IMG_20261216_101010.heic". */
    fun heicName(sourceName: String): String {
        val base = sourceName.substringBeforeLast('.', sourceName).ifBlank { "photo" }
        return "$base.heic"
    }

    /**
     * Returns [desired] if it is free, else "name_1.heic", "name_2.heic", ...
     * [taken] is compared case-insensitively because shared storage is case-insensitive.
     */
    fun resolve(desired: String, taken: Set<String>): String {
        val lower = taken.mapTo(HashSet()) { it.lowercase() }
        if (desired.lowercase() !in lower) return desired
        val base = desired.substringBeforeLast('.')
        val ext = desired.substringAfterLast('.', "")
        var i = 1
        while (true) {
            val candidate = if (ext.isEmpty()) "${base}_$i" else "${base}_$i.$ext"
            if (candidate.lowercase() !in lower) return candidate
            i++
        }
    }
}
