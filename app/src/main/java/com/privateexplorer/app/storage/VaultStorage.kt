package com.privateexplorer.app.storage

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.SeekableByteChannel

/** Carpeta plana donde vive una bóveda. Los nombres nunca contienen separadores. */
interface VaultStorage {
    fun list(): List<String>
    fun exists(name: String): Boolean
    fun size(name: String): Long
    fun openOutput(name: String): OutputStream
    fun openInput(name: String): InputStream
    fun openChannel(name: String): SeekableByteChannel
    fun delete(name: String): Boolean
    fun isAvailable(): Boolean
    /** Bytes libres, o -1 si no se puede saber. */
    fun freeSpace(): Long
}

class FileVaultStorage(private val dir: File) : VaultStorage {
    private fun file(name: String): File {
        require(name.isNotEmpty() && !name.contains('/') && name != "..") { "Nombre no válido" }
        return File(dir, name)
    }

    private fun ensureDir() {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("No se puede crear la carpeta de la bóveda")
    }

    override fun list(): List<String> = dir.list()?.toList() ?: emptyList()
    override fun exists(name: String) = file(name).isFile
    override fun size(name: String) = file(name).length()
    override fun openOutput(name: String): OutputStream { ensureDir(); return FileOutputStream(file(name)) }
    override fun openInput(name: String): InputStream = FileInputStream(file(name))
    override fun openChannel(name: String): SeekableByteChannel = FileInputStream(file(name)).channel
    override fun delete(name: String) = file(name).delete()
    override fun isAvailable(): Boolean = dir.isDirectory || dir.mkdirs()
    override fun freeSpace(): Long = if (isAvailable()) dir.usableSpace else -1
}
