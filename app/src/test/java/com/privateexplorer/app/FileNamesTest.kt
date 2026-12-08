package com.privateexplorer.app

import com.privateexplorer.app.util.FileNames
import org.junit.Assert.*
import org.junit.Test

class FileNamesTest {
    @Test fun sanitize() {
        assertEquals("descarga", FileNames.sanitize(null))
        assertEquals("descarga", FileNames.sanitize("   "))
        assertEquals("descarga", FileNames.sanitize(".."))
        assertEquals("a_b_c.txt", FileNames.sanitize("a/b\\c.txt"))
        assertEquals("_etc_passwd", FileNames.sanitize("../etc/passwd").removePrefix(".."))
        assertFalse(FileNames.sanitize("../../x").contains('/'))
        assertEquals("ñandú 😀.jpg", FileNames.sanitize("ñandú 😀.jpg"))
        assertEquals("a_b", FileNames.sanitize("a\u0000b"))
    }

    @Test fun longNamesKeepExtension() {
        val s = FileNames.sanitize("x".repeat(500) + ".mp4")
        assertTrue(s.length <= 120)
        assertTrue(s.endsWith(".mp4"))
    }

    @Test fun guessFromContentDisposition() {
        assertEquals("informe final.pdf", FileNames.guess("https://a.com/dl?id=3", "attachment; filename=\"informe final.pdf\"", "application/pdf"))
        assertEquals("año.pdf", FileNames.guess("https://a.com/dl", "attachment; filename*=UTF-8''a%C3%B1o.pdf", null))
        assertEquals("x.zip", FileNames.guess("https://a.com/dl", "attachment; filename=x.zip", null))
    }

    @Test fun guessFromUrl() {
        assertEquals("mi video.mp4", FileNames.guess("https://a.com/p/mi%20video.mp4?token=1#t", null, "video/mp4"))
        assertEquals("foto.jpg", FileNames.guess("https://a.com/p/foto", null, "image/jpeg; charset=x"))
        assertEquals("descarga.pdf", FileNames.guess("https://a.com/", null, "application/pdf"))
        assertEquals("descarga", FileNames.guess("https://a.com", null, null))
        assertEquals("descarga", FileNames.guess(null, "", null))
        assertEquals("a_b.bin", FileNames.guess("https://a.com/a%2Fb.bin", null, null))
    }

    @Test fun mimeFor() {
        assertEquals("video/mp4", FileNames.mimeFor("a.MP4", "application/octet-stream"))
        assertEquals("image/png", FileNames.mimeFor("a.jpg", "image/png"))
        assertEquals("application/octet-stream", FileNames.mimeFor("raro", null))
        assertEquals("application/pdf", FileNames.mimeFor("a.pdf", "garbage"))
    }

    @Test fun humanSize() {
        assertEquals("512 B", FileNames.humanSize(512))
        assertEquals("1,5 MB", FileNames.humanSize(1024 * 1024 * 3 / 2))
        assertEquals("?", FileNames.humanSize(-1))
    }
}
