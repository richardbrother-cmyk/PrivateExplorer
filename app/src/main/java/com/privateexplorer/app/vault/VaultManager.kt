package com.privateexplorer.app.vault

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.privateexplorer.app.crypto.VaultHeader
import com.privateexplorer.app.crypto.WrongPasswordException
import com.privateexplorer.app.download.Downloader
import com.privateexplorer.app.storage.FileVaultStorage
import com.privateexplorer.app.storage.SafVaultStorage
import com.privateexplorer.app.storage.VaultStorage
import java.io.File
import java.io.IOException

enum class SdState { NOT_CONFIGURED, OK, UNAVAILABLE, NEEDS_PASSWORD }

/** Sesión de la app: qué bóvedas están abiertas y si la interfaz está bloqueada. */
object VaultManager {
    const val MIN_PASSWORD = 6
    private const val PICKER_GRACE_MS = 10 * 60 * 1000L

    lateinit var app: Context
        private set
    lateinit var prefs: SharedPreferences
        private set

    @Volatile var internal: Vault? = null
        private set
    @Volatile var sd: Vault? = null
        private set
    @Volatile var sdState = SdState.NOT_CONFIGURED
        private set
    @Volatile var uiLocked = true
        private set

    private var backgroundedAt = 0L
    private var pickerGraceUntil = 0L

    fun init(context: Context) {
        app = context.applicationContext
        prefs = app.getSharedPreferences("px", Context.MODE_PRIVATE)
    }

    private val internalDir get() = File(app.filesDir, "vault")
    private val internalStorage get() = FileVaultStorage(internalDir)

    fun hasVault(): Boolean = File(internalDir, VaultHeader.FILE_NAME).isFile
    val isReady get() = internal != null && !uiLocked

    fun vault(location: Location): Vault? = when (location) {
        Location.INTERNAL -> internal
        Location.SD -> sd?.takeIf { sdState == SdState.OK }
    }

    // ---- Preferencias ----
    var sdUri: Uri?
        get() = prefs.getString("sdUri", null)?.let(Uri::parse)
        private set(v) { prefs.edit().putString("sdUri", v?.toString()).apply() }
    var downloadToSd: Boolean
        get() = prefs.getBoolean("downloadToSd", false)
        set(v) { prefs.edit().putBoolean("downloadToSd", v).apply() }
    var searchEngine: String
        get() = prefs.getString("search", "duckduckgo") ?: "duckduckgo"
        set(v) { prefs.edit().putString("search", v).apply() }
    var clearOnLock: Boolean
        get() = prefs.getBoolean("clearOnLock", false)
        set(v) { prefs.edit().putBoolean("clearOnLock", v).apply() }

    /** Bóveda donde irán las descargas nuevas; cae a la interna si la SD no está disponible. */
    fun downloadTarget(): Vault {
        if (downloadToSd) {
            refreshSd()
            vault(Location.SD)?.let { return it }
        }
        return internal ?: throw IOException("La bóveda está bloqueada")
    }

    // ---- Intentos fallidos ----
    fun lockoutRemainingMs(): Long = (prefs.getLong("lockUntil", 0) - System.currentTimeMillis()).coerceAtLeast(0)
        .coerceAtMost(15 * 60 * 1000L) // si cambian el reloj, nunca más del máximo

    private fun registerFailure() {
        val fails = prefs.getInt("fails", 0) + 1
        val e = prefs.edit().putInt("fails", fails)
        if (fails >= 5) {
            val wait = (30_000L shl (fails - 5).coerceAtMost(5)).coerceAtMost(15 * 60 * 1000L)
            e.putLong("lockUntil", System.currentTimeMillis() + wait)
        }
        e.apply()
    }

    // ---- Crear / desbloquear ----
    private fun readHeader(storage: VaultStorage): ByteArray? =
        if (storage.exists(VaultHeader.FILE_NAME)) storage.openInput(VaultHeader.FILE_NAME).use { it.readBytes() }.takeIf { it.isNotEmpty() } else null

    /** Deriva primero y escribe después, para no dejar una cabecera vacía si algo se interrumpe. */
    private fun writeHeader(storage: VaultStorage, password: CharArray, key: ByteArray) {
        val bytes = VaultHeader.create(password, key)
        storage.openOutput(VaultHeader.FILE_NAME).use { it.write(bytes) }
    }

    private fun writeInternalHeader(header: ByteArray) {
        internalDir.mkdirs()
        val tmp = File(internalDir, VaultHeader.FILE_NAME + ".tmp")
        tmp.writeBytes(header)
        if (!tmp.renameTo(File(internalDir, VaultHeader.FILE_NAME))) throw IOException("No se pudo guardar la bóveda")
    }

    @Synchronized
    fun create(password: CharArray) {
        check(!hasVault())
        val key = VaultHeader.newMasterKey()
        writeInternalHeader(VaultHeader.create(password, key))
        internal = Vault(Location.INTERNAL, internalStorage, key)
        openSd(password)
        uiLocked = false
    }

    /** Lento (deriva la clave): llamar fuera del hilo principal. */
    @Synchronized
    @Throws(WrongPasswordException::class, IOException::class)
    fun unlock(password: CharArray) {
        if (lockoutRemainingMs() > 0) throw IOException("Demasiados intentos. Espera un momento.")
        val header = readHeader(internalStorage) ?: throw IOException("No hay bóveda")
        val key = try {
            VaultHeader.open(header, password)
        } catch (e: WrongPasswordException) {
            registerFailure()
            throw e
        } catch (e: Exception) {
            throw IOException(e.message ?: "Bóveda dañada")
        }
        prefs.edit().remove("fails").remove("lockUntil").apply()
        internal = Vault(Location.INTERNAL, internalStorage, key).also { v -> runCatching { v.cleanOrphans() } }
        openSd(password)
        uiLocked = false
    }

    /** Comprueba la contraseña actual sin cambiar el estado. */
    fun verify(password: CharArray): ByteArray {
        val header = readHeader(internalStorage) ?: throw IOException("No hay bóveda")
        return try { VaultHeader.open(header, password) } catch (e: WrongPasswordException) { throw e }
        catch (e: Exception) { throw IOException(e.message ?: "Bóveda dañada") }
    }

    private fun openSd(password: CharArray) {
        sd = null
        val uri = sdUri
        if (uri == null) { sdState = SdState.NOT_CONFIGURED; return }
        val storage = SafVaultStorage(app, uri)
        if (!storage.isAvailable()) { sdState = SdState.UNAVAILABLE; return }
        try {
            val header = readHeader(storage)
            val key = if (header == null) {
                VaultHeader.newMasterKey().also { k -> writeHeader(storage, password, k) }
            } else {
                VaultHeader.open(header, password)
            }
            sd = Vault(Location.SD, storage, key).also { v -> runCatching { v.cleanOrphans() } }
            sdState = SdState.OK
        } catch (e: WrongPasswordException) {
            sdState = SdState.NEEDS_PASSWORD
        } catch (e: Exception) {
            sdState = SdState.UNAVAILABLE
        }
    }

    /** Vuelve a mirar si la tarjeta sigue ahí (puede haberse retirado). */
    fun refreshSd() {
        val v = sd ?: return
        sdState = if (v.storage.isAvailable()) SdState.OK else SdState.UNAVAILABLE
    }

    /**
     * Usa [uri] como carpeta de la bóveda externa. [password] es la contraseña actual de la app;
     * [folderPassword] solo hace falta si la carpeta ya contiene una bóveda creada con otra contraseña.
     * @return false si la carpeta tiene una bóveda que no abre con las contraseñas dadas.
     */
    @Synchronized
    fun configureSd(uri: Uri, password: CharArray, folderPassword: CharArray? = null): Boolean {
        verify(password)
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        app.contentResolver.takePersistableUriPermission(uri, flags)
        val storage = SafVaultStorage(app, uri)
        if (!storage.isAvailable()) throw IOException("No se puede acceder a la carpeta elegida")
        val header = readHeader(storage)
        val key = when {
            header == null -> VaultHeader.newMasterKey()
            else -> try {
                VaultHeader.open(header, password)
            } catch (e: WrongPasswordException) {
                if (folderPassword == null) return false
                try { VaultHeader.open(header, folderPassword) } catch (e2: WrongPasswordException) { return false }
            } catch (e: Exception) {
                throw IOException(e.message ?: "La bóveda de esa carpeta está dañada")
            }
        }
        // (Re)escribe la cabecera con la contraseña actual para que abra sola en adelante.
        writeHeader(storage, password, key)
        val old = sdUri
        sdUri = uri
        if (old != null && old != uri) runCatching { app.contentResolver.releasePersistableUriPermission(old, flags) }
        sd = Vault(Location.SD, storage, key).also { v -> runCatching { v.cleanOrphans() } }
        sdState = SdState.OK
        return true
    }

    /** Deja de usar la carpeta externa (no borra nada de ella). */
    @Synchronized
    fun forgetSd() {
        sdUri?.let { u ->
            runCatching {
                app.contentResolver.releasePersistableUriPermission(u,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        }
        sdUri = null
        sd = null
        sdState = SdState.NOT_CONFIGURED
        downloadToSd = false
    }

    /** @return false si la SD no estaba accesible y conserva la contraseña anterior. */
    @Synchronized
    fun changePassword(old: CharArray, new: CharArray): Boolean {
        val key = verify(old)
        var sdUpdated = true
        if (sdUri != null) {
            refreshSd()
            val v = vault(Location.SD)
            if (v == null) {
                sdUpdated = false
            } else {
                // Primero la SD: si falla, no se ha cambiado nada.
                val sdKey = VaultHeader.open(readHeader(v.storage) ?: throw IOException("Falta la cabecera de la tarjeta"), old)
                writeHeader(v.storage, new, sdKey)
            }
        }
        writeInternalHeader(VaultHeader.create(new, key))
        return sdUpdated
    }

    // ---- Bloqueo ----
    /** Evita que abrir un selector del sistema (que nos manda a segundo plano) bloquee la app. */
    fun expectPicker() { pickerGraceUntil = SystemClock.elapsedRealtime() + PICKER_GRACE_MS }

    fun onBackground() {
        backgroundedAt = SystemClock.elapsedRealtime()
        if (backgroundedAt < pickerGraceUntil) return
        lockNow()
    }

    fun onForeground() {
        if (pickerGraceUntil != 0L && SystemClock.elapsedRealtime() > pickerGraceUntil && backgroundedAt != 0L && !uiLocked) lockNow()
        pickerGraceUntil = 0
        backgroundedAt = 0
    }

    /** Pantallas visibles que deben tapar su contenido en cuanto la app se bloquea. */
    val lockListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    fun lockNow() {
        if (uiLocked) return
        uiLocked = true
        lockListeners.forEach { it() }
        if (clearOnLock) clearBrowsingData()
        wipeIfIdle()
    }

    /** Suelta las claves si la app está bloqueada y no quedan descargas que las necesiten. */
    fun wipeIfIdle() {
        if (uiLocked && Downloader.activeCount() == 0) {
            internal = null
            sd = null
        }
    }

    fun clearBrowsingData() {
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
        clearRequested = true
    }

    /** El navegador vacía la caché de sus WebView cuando ve esta marca. */
    @Volatile var clearRequested = false
}
