package com.privateexplorer.app

import com.privateexplorer.app.crypto.FileCrypto
import com.privateexplorer.app.crypto.VaultHeader
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Random

class FileCryptoTest {
    @get:Rule val tmp = TemporaryFolder()
    private val crypto = FileCrypto(VaultHeader.newMasterKey())
    private val aad = "data:abc".toByteArray()

    private fun encrypt(plain: ByteArray, c: FileCrypto = crypto, a: ByteArray = aad): ByteArray {
        val out = ByteArrayOutputStream()
        c.encryptingStream(out, a).use { it.write(plain) }
        return out.toByteArray()
    }

    private fun decrypt(ct: ByteArray, c: FileCrypto = crypto, a: ByteArray = aad): ByteArray =
        c.decryptingStream(ByteArrayInputStream(ct), a).use { it.readBytes() }

    private fun random(n: Int) = ByteArray(n).also { Random(n.toLong()).nextBytes(it) }

    @Test fun roundTripAndSizes() {
        val seg = FileCrypto.SEGMENT_SIZE
        for (n in listOf(0, 1, 1000, seg - 57, seg - 56, seg - 55, seg, 2 * seg - 72, 2 * seg - 71, 5 * 1024 * 1024 + 3)) {
            val plain = random(n)
            val ct = encrypt(plain)
            assertArrayEquals("size $n", plain, decrypt(ct))
            assertEquals("plaintextSize $n", n.toLong(), crypto.plaintextSize(ct.size.toLong()))
        }
    }

    @Test fun plaintextSizeRejectsTooSmall() {
        assertEquals(-1, crypto.plaintextSize(10))
    }

    @Test fun ciphertextHidesContent() {
        val plain = "texto muy reconocible ".repeat(100).toByteArray()
        assertFalse(String(encrypt(plain), Charsets.ISO_8859_1).contains("reconocible"))
    }

    @Test fun randomAccessMatches() {
        val plain = random(3 * 1024 * 1024 + 123)
        val f = tmp.newFile()
        f.writeBytes(encrypt(plain))
        FileInputStream(f).channel.use { raw ->
            crypto.seekableChannel(raw, aad).use { ch ->
                assertEquals(plain.size.toLong(), ch.size())
                val rnd = Random(7)
                repeat(40) {
                    val pos = rnd.nextInt(plain.size - 1)
                    val len = minOf(1 + rnd.nextInt(200_000), plain.size - pos)
                    val buf = ByteBuffer.allocate(len)
                    ch.position(pos.toLong())
                    while (buf.hasRemaining()) if (ch.read(buf) < 0) break
                    assertArrayEquals(plain.copyOfRange(pos, pos + len), buf.array())
                }
            }
        }
    }

    @Test(expected = IOException::class) fun flippedBitFails() {
        val ct = encrypt(random(100_000))
        ct[50_000] = (ct[50_000].toInt() xor 1).toByte()
        decrypt(ct)
    }

    @Test(expected = IOException::class) fun truncatedFails() {
        val ct = encrypt(random(600_000))
        decrypt(ct.copyOf(ct.size - 300_000))
    }

    @Test(expected = IOException::class) fun wrongAadFails() {
        decrypt(encrypt(random(1000)), a = "data:other".toByteArray())
    }

    @Test(expected = IOException::class) fun wrongKeyFails() {
        decrypt(encrypt(random(1000)), c = FileCrypto(VaultHeader.newMasterKey()))
    }

    @Test fun blobRoundTrip() {
        val p = "hola".toByteArray()
        assertArrayEquals(p, crypto.openBlob(crypto.sealBlob(p, aad), aad))
    }

    @Test(expected = IOException::class) fun blobTamperFails() {
        val s = crypto.sealBlob("hola".toByteArray(), aad)
        s[s.size - 1] = (s[s.size - 1].toInt() xor 1).toByte()
        crypto.openBlob(s, aad)
    }

    @Test(expected = IOException::class) fun blobTooShortFails() {
        crypto.openBlob(ByteArray(5), aad)
    }
}
