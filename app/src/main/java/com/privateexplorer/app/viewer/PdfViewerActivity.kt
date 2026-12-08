package com.privateexplorer.app.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.privateexplorer.app.databinding.ActivityListBinding
import com.privateexplorer.app.ui.dp
import com.privateexplorer.app.ui.io
import com.privateexplorer.app.ui.toast
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.Executors

/** PDF renderizado desde un descriptor proxy: el archivo nunca se copia en claro. */
class PdfViewerActivity : ViewerBase() {
    private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var thread: HandlerThread? = null
    private val render = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!resolveEntry()) return
        val b = ActivityListBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.toolbar.title = entry.name
        b.toolbar.setNavigationOnClickListener { finish() }
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.setBackgroundColor(Color.DKGRAY)
        io({
            val ch = vault.channel(entry)
            val t = HandlerThread("pdf-proxy").also { it.start() }
            thread = t
            val fd = getSystemService(StorageManager::class.java)
                .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, Proxy(ch), Handler(t.looper))
            pfd = fd
            PdfRenderer(fd)
        }, onError = { e ->
            toast(if (e is SecurityException) "Este PDF está protegido con contraseña" else "No se pudo abrir el PDF")
            finish()
        }) { r ->
            if (isDestroyed) { runCatching { r.close() }; return@io }
            renderer = r
            b.toolbar.subtitle = "${r.pageCount} páginas"
            b.list.adapter = Adapter(r)
        }
    }

    override fun onDestroy() {
        val r = renderer
        renderer = null
        render.execute {
            runCatching { r?.close() }
            runCatching { pfd?.close() }
            thread?.quitSafely()
        }
        render.shutdown()
        super.onDestroy()
    }

    private class Proxy(private val ch: SeekableByteChannel) : ProxyFileDescriptorCallback() {
        override fun onGetSize(): Long = try { ch.size() } catch (e: Exception) { throw ErrnoException("size", OsConstants.EIO) }
        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            try {
                if (offset >= ch.size()) return 0
                ch.position(offset)
                val bb = ByteBuffer.wrap(data, 0, size)
                var total = 0
                while (bb.hasRemaining()) {
                    val n = ch.read(bb)
                    if (n < 0) break
                    total += n
                }
                return total
            } catch (e: Exception) {
                throw ErrnoException("read", OsConstants.EIO)
            }
        }
        override fun onRelease() { runCatching { ch.close() } }
    }

    private inner class Adapter(private val r: PdfRenderer) : RecyclerView.Adapter<Holder>() {
        private val count = r.pageCount
        override fun getItemCount() = count
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val iv = ImageView(this@PdfViewerActivity).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(400)).apply { bottomMargin = dp(8) }
                adjustViewBounds = true
                setBackgroundColor(Color.WHITE)
            }
            return Holder(iv)
        }
        override fun onBindViewHolder(h: Holder, position: Int) {
            h.page = position
            h.view.setImageBitmap(null)
            val width = resources.displayMetrics.widthPixels.coerceAtMost(2000)
            render.execute {
                if (h.page != position || renderer == null) return@execute
                val bmp = runCatching {
                    r.openPage(position).use { page ->
                        val height = (width.toFloat() * page.height / page.width).toInt().coerceIn(1, 6000)
                        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                            it.eraseColor(Color.WHITE)
                            page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }.getOrNull() ?: return@execute
                runOnUiThread {
                    if (h.page == position) {
                        h.view.layoutParams = h.view.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
                        h.view.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private class Holder(val view: ImageView) : RecyclerView.ViewHolder(view) { var page = -1 }
}
