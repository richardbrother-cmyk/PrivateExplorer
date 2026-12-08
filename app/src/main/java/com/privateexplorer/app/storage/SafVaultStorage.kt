package com.privateexplorer.app.storage

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.SeekableByteChannel

/** Bóveda en una carpeta elegida con el selector del sistema (p. ej. en la tarjeta SD). */
class SafVaultStorage(context: Context, private val treeUri: Uri) : VaultStorage {
    private val resolver = context.applicationContext.contentResolver
    private val rootId: String = DocumentsContract.getTreeDocumentId(treeUri)
    private val rootUri: Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
    private val childrenUri: Uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId)
    private val cache = HashMap<String, Uri>()
    private var cacheLoaded = false

    @Synchronized
    private fun refresh() {
        cache.clear()
        try {
            resolver.query(childrenUri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    cache[name] = DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
                }
            }
            cacheLoaded = true
        } catch (e: Exception) {
            cacheLoaded = false
        }
    }

    @Synchronized
    private fun find(name: String): Uri? {
        if (!cacheLoaded) refresh()
        cache[name]?.let { return it }
        refresh()
        return cache[name]
    }

    private fun require(name: String): Uri = find(name) ?: throw FileNotFoundException("No se encuentra el archivo en la tarjeta")

    @Synchronized
    override fun list(): List<String> { refresh(); return cache.keys.toList() }

    override fun exists(name: String) = find(name) != null

    override fun size(name: String): Long {
        val uri = find(name) ?: return 0
        return try {
            resolver.query(uri, arrayOf(Document.COLUMN_SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0
            } ?: 0
        } catch (e: Exception) { 0 }
    }

    @Synchronized
    override fun openOutput(name: String): OutputStream {
        try {
            var uri = find(name)
            if (uri == null) {
                uri = DocumentsContract.createDocument(resolver, rootUri, "application/octet-stream", name)
                    ?: throw IOException("No se pudo crear el archivo en la tarjeta")
                val actual = resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
                if (actual != null && actual != name) {
                    // El proveedor cambió el nombre; sin el nombre exacto la bóveda no lo reconocería.
                    uri = runCatching { DocumentsContract.renameDocument(resolver, uri!!, name) }.getOrNull() ?: run {
                        runCatching { DocumentsContract.deleteDocument(resolver, uri!!) }
                        throw IOException("La carpeta elegida no permite crear archivos con el nombre necesario")
                    }
                }
                cache[name] = uri
            }
            return resolver.openOutputStream(uri, "wt") ?: throw IOException("No se pudo escribir en la tarjeta")
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("No se pudo escribir en la tarjeta: ${e.message}", e)
        }
    }

    override fun openInput(name: String): InputStream = try {
        resolver.openInputStream(require(name)) ?: throw IOException("No se pudo leer de la tarjeta")
    } catch (e: IOException) { throw e } catch (e: Exception) { throw IOException("No se pudo leer de la tarjeta", e) }

    override fun openChannel(name: String): SeekableByteChannel = try {
        val pfd = resolver.openFileDescriptor(require(name), "r") ?: throw IOException("No se pudo leer de la tarjeta")
        ParcelFileDescriptor.AutoCloseInputStream(pfd).channel
    } catch (e: IOException) { throw e } catch (e: Exception) { throw IOException("No se pudo leer de la tarjeta", e) }

    @Synchronized
    override fun delete(name: String): Boolean {
        val uri = find(name) ?: return false
        return try {
            DocumentsContract.deleteDocument(resolver, uri).also { if (it) cache.remove(name) }
        } catch (e: Exception) { false }
    }

    override fun isAvailable(): Boolean = try {
        resolver.query(rootUri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() } ?: false
    } catch (e: Exception) { false }

    override fun freeSpace(): Long = try {
        resolver.openFileDescriptor(rootUri, "r")?.use { pfd ->
            val st = android.system.Os.fstatvfs(pfd.fileDescriptor)
            st.f_bavail * st.f_frsize
        } ?: -1
    } catch (e: Exception) { -1 }
}
