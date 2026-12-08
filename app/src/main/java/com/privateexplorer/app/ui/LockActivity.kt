package com.privateexplorer.app.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.OnBackPressedCallback
import com.privateexplorer.app.crypto.WrongPasswordException
import com.privateexplorer.app.databinding.ActivityLockBinding
import com.privateexplorer.app.vault.VaultManager

class LockActivity : BaseActivity() {
    override val requiresUnlock = false
    private lateinit var b: ActivityLockBinding
    private val handler = Handler(Looper.getMainLooper())
    private var setup = false
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLockBinding.inflate(layoutInflater)
        setContentView(b.root)
        setup = !VaultManager.hasVault()
        if (setup) {
            b.title.text = "Crea tu contraseña"
            b.message.text = "Protege la app y cifra tus archivos. Mínimo ${VaultManager.MIN_PASSWORD} caracteres.\n\n" +
                "No hay forma de recuperarla: si la olvidas, los archivos guardados se pierden."
            b.confirmLayout.visibility = View.VISIBLE
            b.button.text = "Crear"
            b.password.imeOptions = EditorInfo.IME_ACTION_NEXT
        } else {
            b.title.text = "PrivateExplorer"
            b.message.text = "Introduce tu contraseña"
            b.button.text = "Desbloquear"
        }
        b.button.setOnClickListener { submit() }
        val last = if (setup) b.confirm else b.password
        // Acepta tanto el botón "hecho" del teclado en pantalla como Intro de un teclado físico.
        last.setOnEditorActionListener { _, id, ev ->
            val enter = id == EditorInfo.IME_NULL && ev != null && ev.action == android.view.KeyEvent.ACTION_DOWN
            if (id == EditorInfo.IME_ACTION_DONE || enter) { submit(); true } else id == EditorInfo.IME_NULL
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }
        })
        tickLockout()
    }

    override fun onStart() {
        super.onStart()
        if (!VaultManager.uiLocked) finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun tickLockout() {
        val ms = VaultManager.lockoutRemainingMs()
        if (!setup && ms > 0) {
            b.button.isEnabled = false
            b.error.text = "Demasiados intentos. Espera ${(ms + 999) / 1000} s."
            handler.postDelayed({ tickLockout() }, 1000)
        } else if (!busy) {
            b.button.isEnabled = true
            if (b.error.text.startsWith("Demasiados")) b.error.text = ""
        }
    }

    private fun submit() {
        if (busy || !b.button.isEnabled) return
        val pw = b.password.text.toString()
        if (setup) {
            if (pw.length < VaultManager.MIN_PASSWORD) { b.error.text = "La contraseña debe tener al menos ${VaultManager.MIN_PASSWORD} caracteres."; return }
            if (pw != b.confirm.text.toString()) { b.error.text = "Las contraseñas no coinciden."; return }
        } else if (pw.isEmpty()) return
        busy = true
        b.button.isEnabled = false
        b.progress.visibility = View.VISIBLE
        b.error.text = ""
        io({
            if (setup) VaultManager.create(pw.toCharArray()) else VaultManager.unlock(pw.toCharArray())
        }, onError = { e ->
            busy = false
            b.progress.visibility = View.GONE
            b.password.setText("")
            b.error.text = if (e is WrongPasswordException) "Contraseña incorrecta." else (e.message ?: "Error")
            b.button.isEnabled = true
            tickLockout()
        }) {
            finish()
            overridePendingTransition(0, 0)
        }
    }
}
