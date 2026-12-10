package com.privateexplorer.app

import com.privateexplorer.app.crypto.VaultHeader
import com.privateexplorer.app.storage.FileVaultStorage
import com.privateexplorer.app.vault.Location
import com.privateexplorer.app.vault.Vault
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

class VaultTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var dir: File
    private lateinit var vault: Vault

    @Before fun setUp() {
        dir = tmp.newFolder("v")
        vault = Vault(Location.INTERNAL, FileVaultStorage(dir), VaultHeader.newMasterKey())
    }

    private fun add(v: Vault, name: String, content: ByteArray, mime: String? = null) =
        v.newFile(name, mime, "https://ejemplo.com/x").let { p -> p.stream.write(content); p.commit() }

    @Test fun addListAndRead() {
        val content = "contenido secreto".toByteArray()
        val e = add(vault, "foto vacaciones.jpg", content)
        assertEquals("foto vacaciones.jpg", e.name)
        assertEquals("image/jpeg", e.mime)
        assertEquals(content.size.toLong(), e.size)
        val listed = vault.entries().single()
        assertEquals(e, listed)
        assertEquals("https://ejemplo.com/x", listed.sourceUrl)
        assertArrayEquals(content, vault.open(listed).use { it.readBytes() })
        vault.channel(listed).use { ch ->
            ch.position(10)
            val b = ByteBuffer.allocate(7); while (b.hasRemaining()) if (ch.read(b) < 0) break
            assertEquals("secreto", String(b.array()))
        }
    }

    @Test fun nothingOnDiskRevealsNameOrContent() {
        add(vault, "nombre-delator.txt", "contenido-delator".toByteArray())
        for (f in dir.listFiles()!!) {
            assertFalse(f.name.contains("delator"))
            assertFalse(String(f.readBytes(), Charsets.ISO_8859_1).contains("delator"))
        }
        assertEquals(2, dir.listFiles()!!.size)
    }

    @Test fun pendingFileIsInvisibleAndAbortLeavesNothing() {
        val p = vault.newFile("a.bin", null, null)
        p.stream.write(ByteArray(1000))
        assertTrue(vault.entries().isEmpty())
        vault.cleanOrphans() // no debe borrar una descarga en curso
        assertEquals(1, dir.listFiles()!!.size)
        p.abort()
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun cleanOrphansRemovesLeftovers() {
        add(vault, "ok.txt", "x".toByteArray())
        File(dir, "deadbeef.pxe").writeBytes(ByteArray(10))
        File(dir, "cafecafe.pxm").writeBytes(ByteArray(10))
        File(dir, "vault.hdr").writeBytes(ByteArray(10))
        vault.cleanOrphans()
        assertEquals(setOf("vault.hdr"), dir.list()!!.filter { !it.endsWith(".pxe") && !it.endsWith(".pxm") }.toSet())
        assertEquals(3, dir.list()!!.size)
        assertEquals(1, vault.entries().size)
    }

    @Test fun renameKeepsContentAndUpdatesMime() {
        val e = add(vault, "a.jpg", "abc".toByteArray())
        val r = vault.rename(e, "b/c.png")
        assertEquals("b_c.png", r.name)
        assertEquals("image/png", vault.entries().single().mime)
        assertArrayEquals("abc".toByteArray(), vault.open(r).use { it.readBytes() })
    }

    @Test fun deleteRemovesBothFiles() {
        val e = add(vault, "a.jpg", "abc".toByteArray())
        vault.delete(e)
        assertTrue(vault.entries().isEmpty())
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun copyBetweenVaultsWithDifferentKeys() {
        val other = Vault(Location.SD, FileVaultStorage(tmp.newFolder("sd")), VaultHeader.newMasterKey())
        val content = ByteArray(700_000) { (it % 251).toByte() }
        val e = add(vault, "video.mp4", content)
        val copied = other.copyFrom(vault, e)
        assertEquals(Location.SD, copied.location)
        assertEquals(e.date, copied.date)
        assertEquals(e.name, copied.name)
        assertArrayEquals(content, other.open(other.entries().single()).use { it.readBytes() })
    }

    @Test fun swappedFilesAreRejected() {
        val a = add(vault, "a.txt", "aaa".toByteArray())
        val b = add(vault, "b.txt", "bbb".toByteArray())
        File(dir, b.id + ".pxe").copyTo(File(dir, a.id + ".pxe"), overwrite = true)
        try { vault.open(a).use { it.readBytes() }; fail() } catch (_: IOException) {}
    }

    @Test fun truncatedDataFailsCleanly() {
        val e = add(vault, "a.bin", ByteArray(600_000))
        val f = File(dir, e.id + ".pxe")
        f.writeBytes(f.readBytes().copyOf(100_000))
        try { vault.open(e).use { it.readBytes() }; fail() } catch (_: IOException) {}
    }

    @Test fun corruptMetadataStillListedSoItCanBeDeleted() {
        val e = add(vault, "a.bin", ByteArray(10))
        File(dir, e.id + ".pxm").writeBytes(ByteArray(40))
        val listed = vault.entries().single()
        assertEquals(e.id, listed.id)
        vault.delete(listed)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun missingFolderListsEmpty() {
        val gone = Vault(Location.SD, FileVaultStorage(File(tmp.root, "no-existe/x")), VaultHeader.newMasterKey())
        assertTrue(gone.entries().isEmpty())
        gone.cleanOrphans()
    }

    @Test fun emptyFile() {
        val e = add(vault, "vacio.txt", ByteArray(0))
        assertEquals(0, e.size)
        assertEquals(0, vault.open(e).use { it.readBytes() }.size)
    }

    @Test fun folderIsStoredEncryptedAndSurvivesRenameAndCopy() {
        val e = add(vault, "a.mp4", "abc".toByteArray())
        assertEquals("", e.folder)
        val moved = vault.setFolder(e, "carpeta-delatora")
        assertEquals("carpeta-delatora", vault.entries().single().folder)
        for (f in dir.listFiles()!!) assertFalse(String(f.readBytes(), Charsets.ISO_8859_1).contains("delatora"))
        assertEquals("carpeta-delatora", vault.rename(moved, "b.mp4").folder)
        val other = Vault(Location.SD, FileVaultStorage(tmp.newFolder("sd2")), VaultHeader.newMasterKey())
        assertEquals("carpeta-delatora", other.copyFrom(vault, vault.entries().single()).folder)
        assertEquals("", vault.setFolder(vault.entries().single(), "").folder)
    }

    @Test fun newFileCanBeCreatedInsideFolder() {
        val p = vault.newFile("a.jpg", null, null)
        p.folder = "Viajes"
        p.stream.write(1)
        assertEquals("Viajes", p.commit().folder)
        assertEquals("Viajes", vault.entries().single().folder)
    }

    @Test fun folderListIsSavedEncryptedAndIgnoredAsOrphan() {
        assertTrue(vault.folders().isEmpty())
        vault.saveFolders(setOf("nombre-delator", "Otra"))
        assertEquals(setOf("nombre-delator", "Otra"), vault.folders())
        for (f in dir.listFiles()!!) assertFalse(String(f.readBytes(), Charsets.ISO_8859_1).contains("delator"))
        vault.cleanOrphans()
        assertEquals(setOf("nombre-delator", "Otra"), vault.folders())
        assertTrue(vault.entries().isEmpty())
    }
}
