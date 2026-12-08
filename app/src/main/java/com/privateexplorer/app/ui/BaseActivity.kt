package com.privateexplorer.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.privateexplorer.app.vault.VaultManager

/** Todas las pantallas: sin capturas ni vista previa, y detrás de la contraseña. */
abstract class BaseActivity : AppCompatActivity() {
    protected open val requiresUnlock = true
    /** Pantallas que no tienen sentido sin las claves en memoria (p. ej. tras morir el proceso). */
    protected open val needsVaultOnCreate = true
    protected var abortedOnCreate = false
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        // La compilación de depuración permite capturas para poder probar; la de entrega nunca.
        if (!com.privateexplorer.app.BuildConfig.DEBUG) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        super.onCreate(savedInstanceState)
        if (requiresUnlock && needsVaultOnCreate && VaultManager.internal == null) {
            abortedOnCreate = true
            finish()
        }
    }

    private val pendingWhenUnlocked = ArrayList<() -> Unit>()
    private val lockListener: () -> Unit = { runOnUiThread { showLockIfNeeded() } }

    override fun onStart() {
        super.onStart()
        if (requiresUnlock) VaultManager.lockListeners.add(lockListener)
        showLockIfNeeded()
    }

    override fun onStop() {
        VaultManager.lockListeners.remove(lockListener)
        super.onStop()
    }

    private fun showLockIfNeeded() {
        if (!requiresUnlock) return
        // Mientras esté bloqueada, el contenido no se dibuja (evita un destello antes de la pantalla de contraseña).
        window.decorView.alpha = if (VaultManager.uiLocked) 0f else 1f
        if (!abortedOnCreate && VaultManager.uiLocked) {
            startActivity(Intent(this, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }

    /**
     * Ejecuta [action] ahora si la app está desbloqueada; si no, cuando el usuario vuelva a
     * introducir la contraseña. Para resultados de selectores del sistema, que pueden llegar
     * justo cuando la app se acaba de bloquear.
     */
    protected fun whenUnlocked(action: () -> Unit) {
        // Se pospone un instante: el bloqueo por tiempo puede dispararse justo después del resultado.
        window.decorView.post {
            if (isFinishing || isDestroyed) return@post
            if (VaultManager.isReady) action() else pendingWhenUnlocked.add(action)
        }
    }

    override fun onResume() {
        super.onResume()
        if (requiresUnlock && !VaultManager.uiLocked) window.decorView.alpha = 1f
        if (VaultManager.isReady && pendingWhenUnlocked.isNotEmpty()) {
            val run = ArrayList(pendingWhenUnlocked)
            pendingWhenUnlocked.clear()
            run.forEach { it() }
        }
    }
}
