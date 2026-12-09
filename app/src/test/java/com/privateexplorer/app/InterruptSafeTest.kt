package com.privateexplorer.app

import com.privateexplorer.app.crypto.VaultHeader
import com.privateexplorer.app.storage.FileVaultStorage
import com.privateexplorer.app.vault.InterruptSafe
import com.privateexplorer.app.vault.Location
import com.privateexplorer.app.vault.Vault
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.InterruptedIOException
import java.nio.ByteBuffer

/**
 * El reproductor cancela una carga interrumpiendo su hilo y luego reutiliza ese mismo hilo.
 * La lectura cancelada debe fallar con InterruptedIOException y dejar el hilo limpio.
 */
class InterruptSafeTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun interruptedReadIsReportedAsCancelAndLeavesThreadUsable() {
        val vault = Vault(Location.INTERNAL, FileVaultStorage(tmp.newFolder()), VaultHeader.newMasterKey())
        val content = ByteArray(900_000) { (it % 251).toByte() }
        val entry = vault.newFile("v.mp4", null, null).let { p -> p.stream.write(content); p.commit() }
        var failure: Throwable? = null
        val t = Thread {
            try {
                // Carga cancelada: el hilo llega interrumpido a la lectura.
                Thread.currentThread().interrupt()
                try {
                    InterruptSafe.io { vault.channel(entry).use { it.read(ByteBuffer.allocate(1000)) } }
                    fail("debía cancelarse")
                } catch (e: InterruptedIOException) { /* esperado */ }
                assertFalse("el hilo no debe quedar marcado como interrumpido", Thread.currentThread().isInterrupted)
                // Siguiente carga en el mismo hilo (lo que ocurre al adelantar el video).
                val buf = ByteBuffer.allocate(1000)
                InterruptSafe.io { vault.channel(entry).use { ch -> ch.position(500_000); while (buf.hasRemaining()) if (ch.read(buf) < 0) break } }
                assertArrayEquals(content.copyOfRange(500_000, 501_000), buf.array())
            } catch (e: Throwable) { failure = e }
        }
        t.start(); t.join()
        failure?.let { throw it }
    }

    @Test fun otherErrorsPassThrough() {
        try { InterruptSafe.io<Unit> { throw java.io.IOException("x") }; fail() }
        catch (e: java.io.IOException) { assertFalse(e is InterruptedIOException); assertEquals("x", e.message) }
    }
}
