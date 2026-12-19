package com.docworkspace.app.data

import android.graphics.Bitmap
import android.util.LruCache

/** Session memory for decoded row thumbnails; disk is the durable cache. */
object ThumbnailMemory {
    private val bitmaps = LruCache<String, Bitmap>(80)

    fun key(fileId: String, rev: Long, edge: Int = 0) = if (edge == 0) "$fileId:$rev" else "$fileId:$rev:$edge"
    fun get(key: String): Bitmap? = bitmaps.get(key)
    fun put(key: String, bitmap: Bitmap) {
        bitmaps.put(key, bitmap)
    }
    fun clear() {
        bitmaps.evictAll()
    }
}
