package com.privateexplorer.app

import com.privateexplorer.app.crypto.CorruptVaultException
import com.privateexplorer.app.crypto.VaultHeader
import com.privateexplorer.app.crypto.WrongPasswordException
import org.junit.Assert.*
import org.junit.Test

class VaultHeaderTest {
    private val key = VaultHeader.newMasterKey()

    @Test fun roundTrip() {
        val h = VaultHeader.create("secreta1".toCharArray(), key, 1000)
        assertArrayEquals(key, VaultHeader.open(h, "secreta1".toCharArray()))
    }

    @Test fun defaultIterationsAre310k() {
        assertEquals(310_000, VaultHeader.DEFAULT_ITERATIONS)
        val h = VaultHeader.create("secreta1".toCharArray(), key)
        assertEquals(310_000, java.nio.ByteBuffer.wrap(h, 4, 4).int)
    }

    @Test fun headerDoesNotContainKey() {
        val h = VaultHeader.create("secreta1".toCharArray(), key, 1000)
        assertFalse(String(h, Charsets.ISO_8859_1).contains(String(key, Charsets.ISO_8859_1)))
    }

    @Test(expected = WrongPasswordException::class) fun wrongPassword() {
        VaultHeader.open(VaultHeader.create("secreta1".toCharArray(), key, 1000), "secreta2".toCharArray())
    }

    @Test(expected = WrongPasswordException::class) fun tamperedCiphertext() {
        val h = VaultHeader.create("secreta1".toCharArray(), key, 1000)
        h[h.size - 1] = (h[h.size - 1].toInt() xor 1).toByte()
        VaultHeader.open(h, "secreta1".toCharArray())
    }

    @Test(expected = CorruptVaultException::class) fun truncated() {
        val h = VaultHeader.create("secreta1".toCharArray(), key, 1000)
        VaultHeader.open(h.copyOf(h.size - 5), "secreta1".toCharArray())
    }

    @Test(expected = CorruptVaultException::class) fun badMagic() {
        val h = VaultHeader.create("secreta1".toCharArray(), key, 1000)
        h[0] = 'Z'.code.toByte()
        VaultHeader.open(h, "secreta1".toCharArray())
    }

    @Test(expected = CorruptVaultException::class) fun absurdIterations() {
        val h = VaultHeader.create("secreta1".toCharArray(), key, 1000)
        java.nio.ByteBuffer.wrap(h, 4, 4).putInt(Int.MAX_VALUE)
        VaultHeader.open(h, "secreta1".toCharArray())
    }

    @Test fun unicodePassword() {
        val h = VaultHeader.create("contraseña€ñ".toCharArray(), key, 1000)
        assertArrayEquals(key, VaultHeader.open(h, "contraseña€ñ".toCharArray()))
    }
}
