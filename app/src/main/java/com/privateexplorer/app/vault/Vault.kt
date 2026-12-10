package com.privateexplorer.app.vault

import com.privateexplorer.app.crypto.FileCrypto
import com.privateexplorer.app.storage.VaultStorage
import com.privateexplorer.app.util.FileNames
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.SeekableByteChannel
import java.util.Collections
import java.util.UUID

/**
 * Una bóveda desbloqueada. Cada archivo son dos ficheros con nombre aleatorio:
 * `<id>.pxe` (contenido) y `<id>.pxm` (metadatos), ambos cifrados y ligados al id.
 */
class Vault(val location: Location, val storage: VaultStorage, masterKey: ByteArray) {
    val crypto = FileCrypto(masterKey)

    private fun aad(id: String, kind: String) = "$kind:$id".toByteArray(Charsets.UTF_8)

    fun entries(): List<VaultEntry> {
        val names = storage.list()
        val data = names.filter { it.endsWith(DATA_EXT) }.map { it.removeSuffix(DATA_EXT) }.toSet()
        return names.filter { it.endsWith(META_EXT) }.mapNotNull { metaName ->
            val id = metaName.removeSuffix(META_EXT)
            if (id !in data) return@mapNotNull null
            try {
                readMeta(id)
            } catch (e: Exception) {
                // Metadatos ilegibles: el archivo sigue siendo visible para poder borrarlo.
                VaultEntry(id, "(archivo dañado)", "application/octet-stream", -1, 0, null, location)
            }
        }
    }

    fun find(id: String): VaultEntry? =
        if (storage.exists(id + META_EXT) && storage.exists(id + DATA_EXT)) runCatching { readMeta(id) }.getOrNull() else null

    private fun readMeta(id: String): VaultEntry {
        val sealed = storage.openInput(id + META_EXT).use { it.readBytes() }
        return VaultEntry.fromJson(id, location, String(crypto.openBlob(sealed, aad(id, "meta")), Charsets.UTF_8))
    }

    private fun writeMeta(e: VaultEntry) {
        val sealed = crypto.sealBlob(e.toJson().toByteArray(Charsets.UTF_8), aad(e.id, "meta"))
        storage.openOutput(e.id + META_EXT).use { it.write(sealed) }
    }

    /** Empieza un archivo nuevo. No aparece en [entries] hasta [PendingFile.commit]. */
    fun newFile(name: String, mime: String?, sourceUrl: String?): PendingFile {
        val id = UUID.randomUUID().toString().replace("-", "")
        pending.add(id)
        try {
            val raw = storage.openOutput(id + DATA_EXT)
            val enc = try {
                crypto.encryptingStream(raw, aad(id, "data"))
            } catch (e: Exception) {
                runCatching { raw.close() }
                throw e
            }
            return PendingFile(id, FileNames.sanitize(name), mime, sourceUrl, enc)
        } catch (e: Exception) {
            pending.remove(id)
            runCatching { storage.delete(id + DATA_EXT) }
            throw e
        }
    }

    inner class PendingFile internal constructor(
        val id: String,
        var name: String,
        var mime: String?,
        private val sourceUrl: String?,
        enc: OutputStream,
    ) {
        /** Carpeta en la que quedará el archivo al confirmar. */
        var folder: String = ""
        var bytesWritten = 0L
            private set
        private var done = false

        val stream: OutputStream = object : FilterOutputStream(enc) {
            override fun write(b: Int) { out.write(b); bytesWritten++ }
            override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); bytesWritten += len }
        }

        fun commit(): VaultEntry {
            check(!done)
            try {
                stream.close()
                val finalName = FileNames.sanitize(name)
                val entry = VaultEntry(id, finalName, FileNames.mimeFor(finalName, mime), bytesWritten,
                    System.currentTimeMillis(), sourceUrl, location, folder)
                writeMeta(entry)
                done = true
                pending.remove(id)
                return entry
            } catch (e: Exception) {
                abort()
                throw e
            }
        }

        fun abort() {
            if (done) return
            done = true
            runCatching { stream.close() }
            runCatching { storage.delete(id + DATA_EXT) }
            runCatching { storage.delete(id + META_EXT) }
            pending.remove(id)
        }
    }

    fun open(e: VaultEntry): InputStream {
        val raw = storage.openInput(e.id + DATA_EXT)
        return try {
            crypto.decryptingStream(raw, aad(e.id, "data"))
        } catch (ex: Exception) {
            runCatching { raw.close() }
            throw ex
        }
    }

    fun channel(e: VaultEntry): SeekableByteChannel {
        val raw = storage.openChannel(e.id + DATA_EXT)
        return try {
            crypto.seekableChannel(raw, aad(e.id, "data"))
        } catch (ex: Exception) {
            runCatching { raw.close() }
            throw ex
        }
    }

    fun rename(e: VaultEntry, newName: String): VaultEntry {
        val name = FileNames.sanitize(newName)
        val updated = e.copy(name = name, mime = FileNames.mimeFromExtension(name) ?: e.mime)
        writeMeta(updated)
        return updated
    }

    /** Cambia la carpeta de un archivo (vacío = sin carpeta). Solo reescribe los metadatos. */
    fun setFolder(e: VaultEntry, folder: String): VaultEntry {
        val updated = e.copy(folder = folder)
        writeMeta(updated)
        return updated
    }

    /** Carpetas creadas a mano, para que una carpeta vacía no desaparezca. */
    fun folders(): Set<String> {
        if (!storage.exists(FOLDERS_FILE)) return emptySet()
        return try {
            val sealed = storage.openInput(FOLDERS_FILE).use { it.readBytes() }
            val arr = org.json.JSONArray(String(crypto.openBlob(sealed, FOLDERS_AAD), Charsets.UTF_8))
            (0 until arr.length()).mapTo(LinkedHashSet()) { arr.getString(it) }
        } catch (e: Exception) {
            emptySet()
        }
    }

    fun saveFolders(folders: Set<String>) {
        val json = org.json.JSONArray(folders.toList()).toString()
        val sealed = crypto.sealBlob(json.toByteArray(Charsets.UTF_8), FOLDERS_AAD)
        storage.openOutput(FOLDERS_FILE).use { it.write(sealed) }
    }

    fun delete(e: VaultEntry) {
        // Primero los metadatos: si algo falla a medias, queda un huérfano que se limpia solo.
        storage.delete(e.id + META_EXT)
        if (!storage.delete(e.id + DATA_EXT) && storage.exists(e.id + DATA_EXT)) throw IOException("No se pudo eliminar el archivo")
    }

    /** Copia un archivo de otra bóveda a esta (recifrando) y devuelve la nueva entrada. */
    fun copyFrom(source: Vault, e: VaultEntry, onProgress: ((Long) -> Unit)? = null): VaultEntry {
        val p = newFile(e.name, e.mime, e.sourceUrl)
        p.folder = e.folder
        try {
            source.open(e).use { input ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    p.stream.write(buf, 0, n)
                    onProgress?.invoke(p.bytesWritten)
                }
            }
            val created = p.commit()
            // Conserva la fecha original.
            val fixed = created.copy(date = e.date)
            writeMeta(fixed)
            return fixed
        } catch (ex: Exception) {
            p.abort()
            throw ex
        }
    }

    /** Borra restos de descargas interrumpidas (contenido sin metadatos o al revés). */
    fun cleanOrphans() {
        val names = storage.list()
        val data = names.filter { it.endsWith(DATA_EXT) }.map { it.removeSuffix(DATA_EXT) }.toSet()
        val meta = names.filter { it.endsWith(META_EXT) }.map { it.removeSuffix(META_EXT) }.toSet()
        for (id in data - meta) if (id !in pending) runCatching { storage.delete(id + DATA_EXT) }
        for (id in meta - data) if (id !in pending) runCatching { storage.delete(id + META_EXT) }
    }

    companion object {
        const val DATA_EXT = ".pxe"
        const val META_EXT = ".pxm"
        const val FOLDERS_FILE = "folders.pxf"
        private val FOLDERS_AAD = "folders".toByteArray(Charsets.UTF_8)
        /** Archivos en escritura en este proceso; [cleanOrphans] no los toca. */
        private val pending: MutableSet<String> = Collections.synchronizedSet(HashSet())
    }
}
