package com.privateexplorer.app.ui

import android.app.Activity
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun Activity.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

fun Activity.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** Ejecuta [work] en segundo plano y entrega el resultado (o el error) en el hilo principal. */
fun <T> ComponentActivity.io(work: () -> T, onError: (Exception) -> Unit = { toast(it.message ?: "Error") }, onDone: (T) -> Unit) {
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { runCatching(work) }
        r.fold(onDone) { t -> if (t is Exception) onError(t) else throw t }
    }
}

fun Activity.textDialog(
    title: String, message: String? = null, initial: String = "", hint: String = "",
    password: Boolean = false, ok: String = "Aceptar", onOk: (String) -> Unit,
) {
    val input = EditText(this).apply {
        setText(initial); this.hint = hint; setSingleLine()
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSelection(text.length)
    }
    val box = FrameLayout(this).apply {
        setPadding(dp(24), dp(8), dp(24), 0)
        addView(input, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    MaterialAlertDialogBuilder(this).setTitle(title).apply { if (message != null) setMessage(message) }
        .setView(box)
        .setPositiveButton(ok) { _, _ -> onOk(input.text.toString()) }
        .setNegativeButton("Cancelar", null)
        .show()
    input.requestFocus()
}

fun Activity.confirm(title: String, message: String, ok: String = "Aceptar", onOk: () -> Unit) {
    MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message)
        .setPositiveButton(ok) { _, _ -> onOk() }.setNegativeButton("Cancelar", null).show()
}
