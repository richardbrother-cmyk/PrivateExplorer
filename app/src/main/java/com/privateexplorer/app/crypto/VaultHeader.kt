package com.privateexplorer.app.crypto

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class WrongPasswordException : Exception("Contraseña incorrecta")
class CorruptVaultException(msg: String) : Exception(msg)

/**
 * Cabecera de una bóveda: la clave maestra envuelta con una clave derivada de la contraseña.
 * Formato: "PXV1" | iteraciones (int) | sal (16) | nonce (12) | AES-GCM(clave maestra) (32+16).
 */
object VaultHeader {
    const val FILE_NAME = "vault.hdr"
    const val DEFAULT_ITERATIONS = 310_000
    const val MASTER_KEY_SIZE = 32
    private val MAGIC = byteArrayOf('P'.code.toByte(), 'X'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
    private const val SALT_SIZE = 16
    private const val NONCE_SIZE = 12
    private const val MAX_ITERATIONS = 10_000_000

    fun newMasterKey(): ByteArray = ByteArray(MASTER_KEY_SIZE).also { SecureRandom().nextBytes(it) }

    fun create(password: CharArray, masterKey: ByteArray, iterations: Int = DEFAULT_ITERATIONS): ByteArray {
        require(masterKey.size == MASTER_KEY_SIZE)
        val rnd = SecureRandom()
        val salt = ByteArray(SALT_SIZE).also { rnd.nextBytes(it) }
        val nonce = ByteArray(NONCE_SIZE).also { rnd.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, derive(password, salt, iterations), GCMParameterSpec(128, nonce))
        cipher.updateAAD(MAGIC)
        val wrapped = cipher.doFinal(masterKey)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            write(MAGIC); writeInt(iterations); write(salt); write(nonce); write(wrapped)
        }
        return out.toByteArray()
    }

    fun open(header: ByteArray, password: CharArray): ByteArray {
        val expected = MAGIC.size + 4 + SALT_SIZE + NONCE_SIZE + MASTER_KEY_SIZE + 16
        if (header.size != expected) throw CorruptVaultException("Cabecera de bóveda dañada")
        val din = DataInputStream(ByteArrayInputStream(header))
        val magic = ByteArray(MAGIC.size).also { din.readFully(it) }
        if (!magic.contentEquals(MAGIC)) throw CorruptVaultException("No es una bóveda de PrivateExplorer")
        val iterations = din.readInt()
        if (iterations < 1 || iterations > MAX_ITERATIONS) throw CorruptVaultException("Cabecera de bóveda dañada")
        val salt = ByteArray(SALT_SIZE).also { din.readFully(it) }
        val nonce = ByteArray(NONCE_SIZE).also { din.readFully(it) }
        val wrapped = ByteArray(MASTER_KEY_SIZE + 16).also { din.readFully(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, derive(password, salt, iterations), GCMParameterSpec(128, nonce))
        cipher.updateAAD(MAGIC)
        return try {
            cipher.doFinal(wrapped)
        } catch (e: AEADBadTagException) {
            // Un GCM que no valida puede ser contraseña errónea o datos alterados; no se distinguen.
            throw WrongPasswordException()
        }
    }

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(key, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
