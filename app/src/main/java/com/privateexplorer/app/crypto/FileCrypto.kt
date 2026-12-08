package com.privateexplorer.app.crypto

import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.SeekableByteChannel
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Cifrado de contenido con la clave maestra de una bóveda. */
class FileCrypto(masterKey: ByteArray) {
    private val key = masterKey.copyOf()
    private val streaming = AesGcmHkdfStreaming(key, "HmacSha256", 32, SEGMENT_SIZE, 0)

    fun encryptingStream(out: OutputStream, aad: ByteArray): OutputStream =
        wrap { streaming.newEncryptingStream(out, aad) }

    fun decryptingStream(input: InputStream, aad: ByteArray): InputStream =
        wrap { streaming.newDecryptingStream(input, aad) }

    /** Canal descifrado con acceso aleatorio (para video y PDF). */
    fun seekableChannel(ch: SeekableByteChannel, aad: ByteArray): SeekableByteChannel =
        wrap { streaming.newSeekableDecryptingChannel(ch, aad) }

    /** Tamaño en claro a partir del tamaño cifrado; -1 si el tamaño no es válido. */
    fun plaintextSize(ciphertextSize: Long): Long {
        if (ciphertextSize < HEADER_SIZE + TAG_SIZE) return -1
        val segments = (ciphertextSize + SEGMENT_SIZE - 1) / SEGMENT_SIZE
        return ciphertextSize - HEADER_SIZE - TAG_SIZE * segments
    }

    /** Cifra un bloque pequeño (metadatos, marcadores): nonce (12) | AES-GCM. */
    fun sealBlob(plain: ByteArray, aad: ByteArray): ByteArray {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return nonce + c.doFinal(plain)
    }

    @Throws(IOException::class)
    fun openBlob(sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < 12 + 16) throw IOException("Datos dañados")
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
            c.updateAAD(aad)
            return c.doFinal(sealed, 12, sealed.size - 12)
        } catch (e: GeneralSecurityException) {
            throw IOException("Datos dañados o clave incorrecta", e)
        }
    }

    private inline fun <T> wrap(block: () -> T): T = try {
        block()
    } catch (e: GeneralSecurityException) {
        throw IOException("Error de cifrado", e)
    }

    companion object {
        const val SEGMENT_SIZE = 256 * 1024
        private const val TAG_SIZE = 16
        private const val HEADER_SIZE = 1 + 32 + 7 // longitud + sal + prefijo de nonce
    }
}
