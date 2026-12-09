package com.privateexplorer.app.vaultui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.privateexplorer.app.vault.Vault
import com.privateexplorer.app.vault.VaultEntry
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.Executors

/** Fuente de medios del sistema sobre un canal descifrado. */
class ChannelMediaSource(private val ch: SeekableByteChannel) : MediaDataSource() {
    @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position >= ch.size()) return -1
        ch.position(position)
        val bb = ByteBuffer.wrap(buffer, offset, size)
        var total = 0
        while (bb.hasRemaining()) {
            val n = ch.read(bb)
            if (n < 0) break
            total += n
        }
        return if (total == 0) -1 else total
    }
    @Synchronized override fun getSize(): Long = ch.size()
    @Synchronized override fun close() = ch.close()
}

object Images {
    /** Decodifica una imagen de la bóveda reducida a como mucho [maxSide] px, ya girada según EXIF. */
    fun decode(vault: Vault, e: VaultEntry, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        vault.open(e).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = vault.open(e).use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val rotation = runCatching {
            vault.open(e).use { s ->
                when (ExifInterface(s).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrDefault(0f)
        if (rotation == 0f) return bmp
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation) }, true)
    }
}

/** Miniaturas solo en memoria: nada en claro llega al disco. */
object Thumbnails {
    private const val SIDE = 640
    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun key(e: VaultEntry) = "${e.location}:${e.id}"
    fun cached(e: VaultEntry): Bitmap? = cache.get(key(e))
    fun forget(e: VaultEntry) { cache.remove(key(e)) }
    fun clear() = cache.evictAll()

    fun load(vault: Vault, e: VaultEntry, onReady: (Bitmap) -> Unit) {
        if (!e.isImage && !e.isVideo) return
        pool.execute {
            val bmp = runCatching { if (e.isImage) Images.decode(vault, e, SIDE) else videoFrame(vault, e) }.getOrNull() ?: return@execute
            cache.put(key(e), bmp)
            main.post { onReady(bmp) }
        }
    }

    private fun videoFrame(vault: Vault, e: VaultEntry): Bitmap? {
        val src = ChannelMediaSource(vault.channel(e))
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(src)
            val frame = r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val scale = SIDE.toFloat() / maxOf(frame.width, frame.height)
            return if (scale >= 1f) frame else Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true)
        } finally {
            runCatching { r.release() }
            runCatching { src.close() }
        }
    }
}
