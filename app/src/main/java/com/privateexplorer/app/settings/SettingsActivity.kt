package com.privateexplorer.app.settings

import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.privateexplorer.app.crypto.WrongPasswordException
import com.privateexplorer.app.databinding.ActivitySettingsBinding
import com.privateexplorer.app.ui.BaseActivity
import com.privateexplorer.app.ui.confirm
import com.privateexplorer.app.ui.dp
import com.privateexplorer.app.ui.io
import com.privateexplorer.app.ui.textDialog
import com.privateexplorer.app.ui.toast
import com.privateexplorer.app.util.FileNames
import com.privateexplorer.app.vault.Location
import com.privateexplorer.app.vault.SdState
import com.privateexplorer.app.vault.VaultManager

class SettingsActivity : BaseActivity() {
    private lateinit var b: ActivitySettingsBinding
    private val engines = listOf("duckduckgo" to "DuckDuckGo", "google" to "Google", "bing" to "Bing")

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) whenUnlocked { onFolderPicked(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (abortedOnCreate) return
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.toolbar.setNavigationOnClickListener { finish() }

        b.toInternal.setOnClickListener { VaultManager.downloadToSd = false; refresh() }
        b.toSd.setOnClickListener {
            if (VaultManager.sdUri == null) { b.toInternal.isChecked = true; pickFolder() }
            else { VaultManager.downloadToSd = true; refresh() }
        }
        b.chooseFolder.setOnClickListener { pickFolder() }
        b.forgetFolder.setOnClickListener {
            confirm("Dejar de usar la carpeta", "Los archivos cifrados seguirán en la carpeta, pero dejarán de verse en la app hasta que vuelvas a elegirla.", "Dejar de usar") {
                VaultManager.forgetSd(); refresh()
            }
        }
        b.search.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle("Buscador")
                .setSingleChoiceItems(engines.map { it.second }.toTypedArray(), engines.indexOfFirst { it.first == VaultManager.searchEngine }) { d, i ->
                    VaultManager.searchEngine = engines[i].first; d.dismiss(); refresh()
                }.show()
        }
        b.clearOnLock.setOnCheckedChangeListener { _, on -> VaultManager.clearOnLock = on }
        b.clearNow.setOnClickListener {
            confirm("Borrar datos de navegación", "Se borrarán cookies, sesiones iniciadas y caché. Los archivos de la bóveda no se tocan.", "Borrar") {
                VaultManager.clearBrowsingData(); toast("Datos de navegación borrados")
            }
        }
        b.changePassword.setOnClickListener { changePassword() }
        refresh()
    }

    override fun onStart() { super.onStart(); if (!abortedOnCreate) refresh() }

    private fun refresh() {
        VaultManager.refreshSd()
        val sdReady = VaultManager.vault(Location.SD) != null
        b.toSd.isChecked = VaultManager.downloadToSd
        b.toInternal.isChecked = !VaultManager.downloadToSd
        b.clearOnLock.isChecked = VaultManager.clearOnLock
        b.search.text = "Buscador: ${engines.first { it.first == VaultManager.searchEngine }.second}"
        val uri = VaultManager.sdUri
        b.forgetFolder.isEnabled = uri != null
        b.sdStatus.text = when (VaultManager.sdState) {
            SdState.NOT_CONFIGURED -> "Sin carpeta elegida. Pulsa «Elegir carpeta» y selecciona una carpeta de la tarjeta SD."
            SdState.OK -> "Carpeta: ${folderName(uri)}" + VaultManager.vault(Location.SD)?.storage?.freeSpace()?.takeIf { it >= 0 }?.let { "\nEspacio libre: ${FileNames.humanSize(it)}" }.orEmpty()
            SdState.UNAVAILABLE -> "Carpeta: ${folderName(uri)}\nNo disponible ahora (¿tarjeta retirada?). Las descargas irán a la memoria interna."
            SdState.NEEDS_PASSWORD -> "Carpeta: ${folderName(uri)}\nSu bóveda usa otra contraseña. Vuelve a elegir la carpeta para abrirla."
        }
        val free = VaultManager.vault(Location.INTERNAL)?.storage?.freeSpace() ?: -1
        b.toInternal.text = "Memoria interna" + if (free >= 0) " (${FileNames.humanSize(free)} libres)" else ""
        b.toSd.text = if (sdReady || uri == null) "Tarjeta SD / carpeta elegida" else "Tarjeta SD / carpeta elegida (no disponible)"
    }

    private fun folderName(uri: Uri?): String = uri?.let {
        runCatching { DocumentsContract.getTreeDocumentId(it).substringAfter(':').ifEmpty { "raíz del almacenamiento" } }.getOrNull()
    } ?: "?"

    private fun pickFolder() {
        MaterialAlertDialogBuilder(this).setTitle("Elegir carpeta")
            .setMessage("En la pantalla siguiente abre el menú lateral, elige tu tarjeta SD, entra en la carpeta que quieras usar (o crea una nueva) y pulsa «Usar esta carpeta».\n\nLos archivos se guardan cifrados: fuera de la app no se pueden abrir.")
            .setPositiveButton("Continuar") { _, _ -> VaultManager.expectPicker(); folderPicker.launch(null) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun onFolderPicked(uri: Uri, folderPassword: String? = null) {
        textDialog("Confirma tu contraseña", "Hace falta para preparar la bóveda en esa carpeta.", password = true) { pw ->
            configure(uri, pw, folderPassword)
        }
    }

    private fun configure(uri: Uri, pw: String, folderPassword: String?) {
        io({ VaultManager.configureSd(uri, pw.toCharArray(), folderPassword?.toCharArray()) }, onError = { e ->
            toast(if (e is WrongPasswordException) "Contraseña incorrecta" else "No se pudo usar la carpeta: ${e.message}")
            refresh()
        }) { ok ->
            if (ok) {
                VaultManager.downloadToSd = true
                toast("Carpeta lista. Las descargas nuevas se guardarán ahí.")
                refresh()
            } else {
                textDialog("Bóveda existente", "Esa carpeta ya contiene una bóveda creada con otra contraseña. Introduce la contraseña de esa bóveda para abrirla.", password = true) { other ->
                    configure(uri, pw, other)
                }
            }
        }
    }

    private fun changePassword() {
        fun field(hint: String) = EditText(this).apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val old = field("Contraseña actual")
        val new1 = field("Contraseña nueva")
        val new2 = field("Repite la contraseña nueva")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(old); addView(new1); addView(new2)
        }
        MaterialAlertDialogBuilder(this).setTitle("Cambiar contraseña").setView(box)
            .setPositiveButton("Cambiar") { _, _ ->
                val n = new1.text.toString()
                when {
                    n.length < VaultManager.MIN_PASSWORD -> toast("La contraseña nueva debe tener al menos ${VaultManager.MIN_PASSWORD} caracteres")
                    n != new2.text.toString() -> toast("Las contraseñas nuevas no coinciden")
                    else -> io({ VaultManager.changePassword(old.text.toString().toCharArray(), n.toCharArray()) }, onError = { e ->
                        toast(if (e is WrongPasswordException) "La contraseña actual no es correcta" else "No se pudo cambiar: ${e.message}")
                    }) { sdUpdated ->
                        toast(if (sdUpdated) "Contraseña cambiada" else "Contraseña cambiada. La tarjeta SD no estaba disponible y conserva la contraseña anterior.")
                    }
                }
            }
            .setNegativeButton("Cancelar", null).show()
    }
}
