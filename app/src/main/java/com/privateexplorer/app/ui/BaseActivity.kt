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

    override fun onStart() {
        super.onStart()
        // Mientras esté bloqueada, el contenido no se dibuja (evita un destello antes de la pantalla de contraseña).
        if (requiresUnlock) window.decorView.alpha = if (VaultManager.uiLocked) 0f else 1f
        if (requiresUnlock && !abortedOnCreate && VaultManager.uiLocked) {
            startActivity(Intent(this, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }

    override fun onResume() {
        super.onResume()
        if (requiresUnlock && !VaultManager.uiLocked) window.decorView.alpha = 1f
    }
}
