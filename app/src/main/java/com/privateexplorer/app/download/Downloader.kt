package com.privateexplorer.app.download

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.privateexplorer.app.util.FileNames
import com.privateexplorer.app.vault.Location
import com.privateexplorer.app.vault.Vault
import com.privateexplorer.app.vault.VaultManager
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Descarga por HTTP escribiendo directamente al flujo cifrado de la bóveda. */
object Downloader {
    enum class State { QUEUED, RUNNING, DONE, FAILED, CANCELED }

    class Item(
        val id: Int, val url: String, val name: String, val mime: String?,
        val referer: String?, val userAgent: String?, val cookies: String?,
    ) {
        @Volatile var state = State.QUEUED
        @Volatile var bytes = 0L
        @Volatile var total = -1L
        @Volatile var error: String? = null
        @Volatile var location: Location? = null
        @Volatile internal var canceled = false
        @Volatile internal var call: Call? = null
        val active get() = state == State.QUEUED || state == State.RUNNING
    }

    val items = CopyOnWriteArrayList<Item>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(3)
    private val ids = AtomicInteger()
    @Volatile private var notifyPending = false

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun activeCount() = items.count { it.active }

    private fun changed(now: Boolean = false) {
        if (now) { main.post { listeners.forEach { it() } }; return }
        if (notifyPending) return
        notifyPending = true
        main.postDelayed({ notifyPending = false; listeners.forEach { it() } }, 300)
    }

    fun enqueue(context: Context, url: String, name: String, mime: String?, referer: String?, userAgent: String?, cookies: String?): Item {
        val item = Item(ids.incrementAndGet(), url, FileNames.sanitize(name), mime, referer, userAgent, cookies)
        items.add(0, item)
        startService(context)
        pool.execute { run(item) }
        changed(true)
        return item
    }

    fun retry(context: Context, old: Item) {
        items.remove(old)
        enqueue(context, old.url, old.name, old.mime, old.referer, old.userAgent, old.cookies)
    }

    fun cancel(item: Item) {
        item.canceled = true
        item.call?.cancel()
        if (item.state == State.QUEUED) item.state = State.CANCELED
        changed(true)
    }

    fun clearFinished() {
        items.removeAll { !it.active }
        changed(true)
    }

    private fun startService(context: Context) {
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
        }
    }

    private fun run(item: Item) {
        if (item.canceled) { item.state = State.CANCELED; finished(); return }
        item.state = State.RUNNING
        changed(true)
        var pending: Vault.PendingFile? = null
        try {
            val vault = VaultManager.downloadTarget()
            item.location = vault.location
            val req = Request.Builder().url(item.url).apply {
                item.userAgent?.let { header("User-Agent", it) }
                item.referer?.takeIf { it.startsWith("http") }?.let { header("Referer", it) }
                item.cookies?.let { header("Cookie", it) }
            }.build()
            val call = client.newCall(req)
            item.call = call
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("El servidor respondió con error ${resp.code}")
                val body = resp.body ?: throw IOException("Respuesta vacía")
                item.total = body.contentLength()
                val mime = FileNames.cleanMime(item.mime)?.takeIf { it != "application/octet-stream" } ?: resp.header("Content-Type")
                val p = vault.newFile(item.name, mime, item.url)
                pending = p
                val buf = ByteArray(128 * 1024)
                body.byteStream().use { input ->
                    while (true) {
                        if (item.canceled) throw IOException("Cancelada")
                        val n = input.read(buf)
                        if (n < 0) break
                        p.stream.write(buf, 0, n)
                        item.bytes = p.bytesWritten
                        changed()
                    }
                }
                if (item.total >= 0 && p.bytesWritten < item.total) throw IOException("La descarga se cortó antes de terminar")
                p.commit()
                pending = null
            }
            item.state = State.DONE
        } catch (e: Exception) {
            pending?.abort()
            if (item.canceled) {
                item.state = State.CANCELED
            } else {
                item.state = State.FAILED
                item.error = when (e) {
                    is java.net.UnknownHostException -> "Sin conexión o dirección no encontrada"
                    is java.net.SocketTimeoutException -> "La conexión tardó demasiado"
                    is IllegalArgumentException -> "Dirección no válida"
                    else -> e.message ?: "Error de descarga"
                }
            }
        } finally {
            item.call = null
            finished()
        }
    }

    private fun finished() {
        changed(true)
        main.post { VaultManager.wipeIfIdle() }
    }

    /** Guarda datos ya en memoria (enlaces data: y blob:). Llamar fuera del hilo principal. */
    fun saveBytes(name: String, mime: String?, bytes: ByteArray, sourceUrl: String?): Location {
        val vault = VaultManager.downloadTarget()
        val p = vault.newFile(name, mime, sourceUrl)
        try {
            p.stream.write(bytes)
            p.commit()
        } catch (e: Exception) {
            p.abort()
            throw e
        }
        return vault.location
    }
}
