package com.privateexplorer.app.viewer

import com.privateexplorer.app.ui.BaseActivity
import com.privateexplorer.app.ui.toast
import com.privateexplorer.app.vault.Location
import com.privateexplorer.app.vault.Vault
import com.privateexplorer.app.vault.VaultEntry
import com.privateexplorer.app.vault.VaultManager

abstract class ViewerBase : BaseActivity() {
    protected lateinit var vault: Vault
    protected lateinit var entry: VaultEntry

    /** Resuelve el archivo pedido; si ya no existe, cierra la pantalla y devuelve false. */
    protected fun resolveEntry(): Boolean {
        if (abortedOnCreate) return false
        val loc = runCatching { Location.valueOf(intent.getStringExtra("loc") ?: "") }.getOrNull()
        val v = loc?.let { VaultManager.vault(it) }
        val e = intent.getStringExtra("id")?.let { id -> runCatching { v?.find(id) }.getOrNull() }
        if (v == null || e == null) {
            toast("El archivo ya no está disponible")
            finish()
            return false
        }
        vault = v
        entry = e
        return true
    }
}
