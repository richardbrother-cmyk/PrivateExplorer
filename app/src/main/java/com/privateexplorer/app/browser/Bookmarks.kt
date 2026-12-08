package com.privateexplorer.app.browser

import com.privateexplorer.app.vault.VaultManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Bookmark(val title: String, val url: String)

/** Marcadores, guardados cifrados con la clave de la bóveda interna. */
object Bookmarks {
    private val AAD = "bookmarks".toByteArray()
    private val file get() = File(VaultManager.app.filesDir, "bookmarks.bin")

    fun load(): List<Bookmark> {
        val crypto = VaultManager.internal?.crypto ?: return emptyList()
        if (!file.isFile) return emptyList()
        return try {
            val arr = JSONArray(String(crypto.openBlob(file.readBytes(), AAD), Charsets.UTF_8))
            (0 until arr.length()).map { i -> arr.getJSONObject(i).let { Bookmark(it.getString("t"), it.getString("u")) } }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun save(list: List<Bookmark>) {
        val crypto = VaultManager.internal?.crypto ?: return
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("t", it.title).put("u", it.url)) }
        file.writeBytes(crypto.sealBlob(arr.toString().toByteArray(Charsets.UTF_8), AAD))
    }

    fun add(b: Bookmark) = save(load().filter { it.url != b.url } + b)
    fun remove(b: Bookmark) = save(load().filter { it.url != b.url })
}
