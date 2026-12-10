package com.privateexplorer.app.vault

import org.json.JSONObject

enum class Location { INTERNAL, SD }

data class VaultEntry(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long,
    val date: Long,
    val sourceUrl: String?,
    val location: Location,
    /** Carpeta dentro de la bóveda; vacío = sin carpeta. Va dentro de los metadatos cifrados. */
    val folder: String = "",
) {
    val isImage get() = mime.startsWith("image/") && mime != "image/svg+xml"
    val isVideo get() = mime.startsWith("video/")
    val isAudio get() = mime.startsWith("audio/")
    val isPdf get() = mime == "application/pdf"

    fun toJson(): String = JSONObject().apply {
        put("name", name); put("mime", mime); put("size", size); put("date", date)
        if (sourceUrl != null) put("url", sourceUrl)
        if (folder.isNotEmpty()) put("folder", folder)
    }.toString()

    companion object {
        fun fromJson(id: String, location: Location, json: String): VaultEntry {
            val o = JSONObject(json)
            return VaultEntry(
                id = id,
                name = o.getString("name"),
                mime = o.optString("mime", "application/octet-stream"),
                size = o.optLong("size", -1),
                date = o.optLong("date", 0),
                sourceUrl = if (o.has("url")) o.getString("url") else null,
                location = location,
                folder = o.optString("folder", ""),
            )
        }
    }
}
