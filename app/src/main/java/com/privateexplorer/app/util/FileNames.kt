package com.privateexplorer.app.util

import java.net.URLDecoder

object FileNames {
    private const val MAX_LENGTH = 120

    private val MIME_BY_EXT = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif",
        "webp" to "image/webp", "bmp" to "image/bmp", "heic" to "image/heic", "svg" to "image/svg+xml",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm", "mkv" to "video/x-matroska",
        "mov" to "video/quicktime", "avi" to "video/x-msvideo", "3gp" to "video/3gpp", "ts" to "video/mp2t",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "ogg" to "audio/ogg",
        "opus" to "audio/ogg", "wav" to "audio/wav", "flac" to "audio/flac",
        "pdf" to "application/pdf", "zip" to "application/zip", "txt" to "text/plain",
        "apk" to "application/vnd.android.package-archive", "html" to "text/html",
    )
    private val EXT_BY_MIME = mapOf(
        "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp",
        "video/mp4" to "mp4", "video/webm" to "webm", "video/quicktime" to "mov",
        "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/ogg" to "ogg",
        "application/pdf" to "pdf", "application/zip" to "zip", "text/plain" to "txt", "text/html" to "html",
    )

    /** Quita separadores, caracteres de control y espacios sobrantes; nunca devuelve vacío. */
    fun sanitize(raw: String?): String {
        var s = (raw ?: "").replace(Regex("[\\u0000-\\u001f\\u007f/\\\\:*?\"<>|]"), "_").trim().trim('.')
        if (s.length > MAX_LENGTH) {
            val ext = extension(s)
            val keepExt = if (ext.isNotEmpty() && ext.length <= 10) ".$ext" else ""
            s = s.take(MAX_LENGTH - keepExt.length).trimEnd('.', ' ') + keepExt
        }
        return s.ifEmpty { "descarga" }
    }

    fun extension(name: String): String {
        val i = name.lastIndexOf('.')
        return if (i > 0 && i < name.length - 1) name.substring(i + 1).lowercase() else ""
    }

    fun cleanMime(mime: String?): String? =
        mime?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.contains('/') }

    fun mimeFromExtension(name: String): String? = MIME_BY_EXT[extension(name)]

    /** Tipo MIME final: el del servidor si es específico; si no, el que indique la extensión. */
    fun mimeFor(name: String, serverMime: String?): String {
        val m = cleanMime(serverMime)
        if (m != null && m != "application/octet-stream" && m != "binary/octet-stream" && m != "application/force-download") return m
        return MIME_BY_EXT[extension(name)] ?: "application/octet-stream"
    }

    /** Nombre a partir de Content-Disposition, la URL y el tipo MIME, ya saneado y con extensión. */
    fun guess(url: String?, contentDisposition: String?, mime: String?): String {
        var name = fromContentDisposition(contentDisposition) ?: fromUrl(url) ?: ""
        name = sanitize(name)
        if (extension(name).isEmpty()) {
            EXT_BY_MIME[cleanMime(mime)]?.let { name = sanitize("$name.$it") }
        }
        return name
    }

    private fun fromContentDisposition(cd: String?): String? {
        if (cd.isNullOrBlank()) return null
        Regex("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let { m ->
            val charset = m.groupValues[1].ifBlank { "UTF-8" }
            runCatching { URLDecoder.decode(m.groupValues[2].trim(), charset) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { return it }
        }
        Regex("filename\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(cd)?.let { m ->
            m.groupValues[1].takeIf { it.isNotBlank() }?.let { return it }
        }
        Regex("filename\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let { m ->
            m.groupValues[1].trim().takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun fromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val path = url.substringBefore('#').substringBefore('?').trimEnd('/')
        val last = path.substringAfterLast('/', "")
        if (last.isEmpty() || !path.contains("://") || path.substringAfter("://").indexOf('/') < 0) return null
        return runCatching { URLDecoder.decode(last, "UTF-8") }.getOrDefault(last).takeIf { it.isNotBlank() }
    }

    fun humanSize(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes / 1024.0
        var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return String.format(java.util.Locale("es"), "%.1f %s", v, units[i])
    }
}
