package com.privateexplorer.app.vaultui

import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.privateexplorer.app.R
import com.privateexplorer.app.databinding.ActivityVaultBinding
import com.privateexplorer.app.databinding.ItemFileBinding
import com.privateexplorer.app.ui.BaseActivity
import com.privateexplorer.app.ui.confirm
import com.privateexplorer.app.ui.io
import com.privateexplorer.app.ui.textDialog
import com.privateexplorer.app.ui.toast
import com.privateexplorer.app.util.FileNames
import com.privateexplorer.app.vault.Location
import com.privateexplorer.app.vault.SdState
import com.privateexplorer.app.vault.VaultEntry
import com.privateexplorer.app.vault.VaultManager
import com.privateexplorer.app.viewer.ImageViewerActivity
import com.privateexplorer.app.viewer.MediaViewerActivity
import com.privateexplorer.app.viewer.PdfViewerActivity
import java.io.IOException
import java.util.Date

@Suppress("DEPRECATION")
class VaultActivity : BaseActivity() {
    private lateinit var b: ActivityVaultBinding
    private val adapter = Adapter()
    private var all: List<VaultEntry> = emptyList()
    private var filter: Location? = null
    private var query = ""
    private var sort = 0 // 0 fecha, 1 nombre, 2 tamaño
    private var exporting: VaultEntry? = null
    private var exportingMany: List<VaultEntry> = emptyList()
    /** Archivos marcados en el modo de selección múltiple (clave: ubicación + id). */
    private val selected = LinkedHashSet<String>()
    private var selecting = false
    /** Carpeta abierta; vacío = pantalla principal de la bóveda. */
    private var currentFolder = ""
    /** Carpetas creadas a mano (se guardan cifradas en la bóveda interna). */
    private var folderNames: Set<String> = emptySet()
    private val backExitsSelection = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = goBack()
    }
    private class FolderRow(val name: String, val count: Int, val size: Long)
    private val VaultEntry.key get() = "${location.name}:$id"

    private val importPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) whenUnlocked { importFiles(uris, fromGallery = false) }
    }
    private val galleryPicker = registerForActivityResult(object : ActivityResultContracts.OpenMultipleDocuments() {
        override fun createIntent(context: android.content.Context, input: Array<String>): Intent =
            super.createIntent(context, input).putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                android.provider.DocumentsContract.buildRootUri("com.android.providers.media.documents", "videos_root"))
    }) { uris ->
        if (uris.isNotEmpty()) whenUnlocked { importFiles(uris, fromGallery = true) }
    }
    private val exportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val e = exporting
        exporting = null
        if (uri != null && e != null) whenUnlocked { export(e, uri) }
    }

    private val exportFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val list = exportingMany
        exportingMany = emptyList()
        if (tree != null && list.isNotEmpty()) whenUnlocked { exportMany(list, tree) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (abortedOnCreate) return
        b = ActivityVaultBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.toolbar.setNavigationOnClickListener { if (selecting || currentFolder.isNotEmpty()) goBack() else finish() }
        onBackPressedDispatcher.addCallback(this, backExitsSelection)
        buildMenu()
        b.list.layoutManager = GridLayoutManager(this, spanCount())
        b.list.adapter = adapter
        b.chips.setOnCheckedStateChangeListener { _, ids ->
            filter = when (ids.firstOrNull()) { R.id.chipInternal -> Location.INTERNAL; R.id.chipSd -> Location.SD; else -> null }
            show()
        }
        b.search.setOnQueryTextListener(object : androidx.appcompat.widget.SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(q: String?) = true
            override fun onQueryTextChange(q: String?): Boolean { query = q.orEmpty(); show(); return true }
        })
    }

    private fun buildMenu() {
        val always = android.view.MenuItem.SHOW_AS_ACTION_ALWAYS or android.view.MenuItem.SHOW_AS_ACTION_WITH_TEXT
        b.toolbar.menu.apply {
            clear()
            if (selecting) {
                add("Mover a carpeta").apply { setShowAsAction(always); setOnMenuItemClickListener { pickFolder(chosen()); true } }
                add("Exportar").apply { setShowAsAction(always); setOnMenuItemClickListener { askExportMany(chosen()); true } }
                add("Eliminar").apply { setShowAsAction(always); setOnMenuItemClickListener { askDeleteMany(chosen()); true } }
                add("Seleccionar todo").setOnMenuItemClickListener {
                    adapter.items.forEach { selected += it.key }; adapter.notifyDataSetChanged(); showSelection(); true
                }
                if (VaultManager.vault(Location.INTERNAL) != null && VaultManager.vault(Location.SD) != null) {
                    add("Mover a la tarjeta SD").setOnMenuItemClickListener { moveMany(chosen(), Location.SD); true }
                    add("Mover a la memoria interna").setOnMenuItemClickListener { moveMany(chosen(), Location.INTERNAL); true }
                }
                return
            }
            add("Importar de la galería").apply {
                setShowAsAction(always)
                setOnMenuItemClickListener { VaultManager.expectPicker(); galleryPicker.launch(arrayOf("image/*", "video/*")); true }
            }
            add("Seleccionar varios").setOnMenuItemClickListener { setSelecting(true); true }
            if (currentFolder.isEmpty()) {
                add("Nueva carpeta").setOnMenuItemClickListener { newFolder(); true }
            } else {
                add("Renombrar carpeta").setOnMenuItemClickListener { renameFolder(currentFolder); true }
                add("Eliminar carpeta").setOnMenuItemClickListener { deleteFolder(currentFolder); true }
            }
            add("Importar otros archivos").setOnMenuItemClickListener { VaultManager.expectPicker(); importPicker.launch(arrayOf("*/*")); true }
            add("Ordenar").setOnMenuItemClickListener {
                MaterialAlertDialogBuilder(this@VaultActivity).setTitle("Ordenar por")
                    .setSingleChoiceItems(arrayOf("Más recientes", "Nombre", "Tamaño"), sort) { d, i -> sort = i; d.dismiss(); show() }.show()
                true
            }
        }
    }

    private fun setSelecting(on: Boolean) {
        selecting = on
        if (!on) selected.clear()
        syncBack()
        buildMenu()
        adapter.notifyDataSetChanged()
        show()
    }

    private fun syncBack() { backExitsSelection.isEnabled = selecting || currentFolder.isNotEmpty() }

    private fun goBack() {
        if (selecting) setSelecting(false) else openFolder("")
    }

    private fun openFolder(name: String) {
        currentFolder = name
        syncBack()
        buildMenu()
        b.list.scrollToPosition(0)
        show()
    }

    private fun allFolders(): List<String> =
        (folderNames + all.map { it.folder }.filter { it.isNotEmpty() }).distinct().sortedBy { it.lowercase() }

    private fun cleanFolderName(raw: String) = raw.trim().replace(Regex("\\s+"), " ").take(60)

    private fun saveFolderNames(names: Set<String>): Set<String> {
        (VaultManager.vault(Location.INTERNAL) ?: throw IOException("Bóveda no disponible")).saveFolders(names)
        return names
    }

    /** Crea una carpeta; con [then] se usa enseguida (p. ej. para mover archivos a ella). */
    private fun newFolder(then: ((String) -> Unit)? = null) {
        textDialog("Nueva carpeta", hint = "Nombre de la carpeta", ok = "Crear") { raw ->
            val name = cleanFolderName(raw)
            if (name.isEmpty()) return@textDialog
            val existing = allFolders().firstOrNull { it.equals(name, ignoreCase = true) }
            if (existing != null) {
                if (then != null) then(existing) else toast("Ya existe una carpeta con ese nombre")
                return@textDialog
            }
            io({ saveFolderNames(folderNames + name) }) { folderNames = it; if (then != null) then(name) else show() }
        }
    }

    private fun renameFolder(old: String) {
        textDialog("Renombrar carpeta", initial = old) { raw ->
            val name = cleanFolderName(raw)
            if (name.isEmpty() || name == old) return@textDialog
            if (allFolders().any { it != old && it.equals(name, ignoreCase = true) }) { toast("Ya existe una carpeta con ese nombre"); return@textDialog }
            val inside = all.filter { it.folder == old }
            val dlg = progress("Renombrando…")
            io({
                saveFolderNames(folderNames - old + name)
                for (e in inside) (VaultManager.vault(e.location) ?: throw IOException("Bóveda no disponible")).setFolder(e, name)
            }, onError = { ex -> dlg.dismiss(); toast("No se pudo renombrar: ${ex.message}"); reload() }) {
                dlg.dismiss()
                if (currentFolder == old) currentFolder = name
                reload()
            }
        }
    }

    private fun deleteFolder(name: String) {
        val inside = all.filter { it.folder == name }
        val msg = if (inside.isEmpty()) "¿Eliminar la carpeta «$name»?"
        else "¿Eliminar la carpeta «$name»? Sus ${inside.size} archivo(s) NO se borran: vuelven a la pantalla principal de la bóveda."
        confirm("Eliminar carpeta", msg, "Eliminar carpeta") {
            val dlg = progress("Eliminando carpeta…")
            io({
                for (e in inside) (VaultManager.vault(e.location) ?: throw IOException("Bóveda no disponible")).setFolder(e, "")
                saveFolderNames(folderNames - name)
            }, onError = { ex -> dlg.dismiss(); toast("No se pudo eliminar la carpeta: ${ex.message}"); reload() }) {
                dlg.dismiss()
                if (currentFolder == name) { currentFolder = ""; syncBack(); buildMenu() }
                reload()
            }
        }
    }

    private fun folderActions(name: String, anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 0, 0, "Abrir"); m.menu.add(0, 1, 1, "Renombrar carpeta"); m.menu.add(0, 2, 2, "Eliminar carpeta")
        m.setOnMenuItemClickListener {
            when (it.itemId) { 0 -> openFolder(name); 1 -> renameFolder(name); else -> deleteFolder(name) }
            true
        }
        m.show()
    }

    /** Pregunta a qué carpeta llevar [list] (o sacarlos de la carpeta). */
    private fun pickFolder(list: List<VaultEntry>) {
        if (list.isEmpty()) { toast("No hay archivos seleccionados"); return }
        val folders = allFolders()
        val options = listOf("Bóveda (sin carpeta)") + folders + "Nueva carpeta…"
        MaterialAlertDialogBuilder(this).setTitle("Mover ${list.size} archivo(s) a")
            .setItems(options.toTypedArray()) { _, i ->
                when (i) {
                    0 -> moveToFolder(list, "")
                    options.lastIndex -> newFolder { moveToFolder(list, it) }
                    else -> moveToFolder(list, folders[i - 1])
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun moveToFolder(list: List<VaultEntry>, folder: String) {
        val todo = list.filter { it.folder != folder }
        if (todo.isEmpty()) { toast("Los archivos ya están ahí"); setSelecting(false); return }
        batch("Moviendo", todo, "movieron") { e ->
            (VaultManager.vault(e.location) ?: throw IOException("Bóveda no disponible")).setFolder(e, folder)
        }
    }

    private fun toggle(e: VaultEntry) {
        if (!selected.remove(e.key)) selected += e.key
        adapter.notifyItemChanged(adapter.folders.size + adapter.items.indexOf(e))
        showSelection()
    }

    /** Los archivos marcados que siguen existiendo, en el orden en que se ven. */
    private fun chosen(): List<VaultEntry> = all.filter { it.key in selected }

    private fun showSelection() {
        val list = chosen()
        b.toolbar.title = if (list.isEmpty()) "Toca para seleccionar" else "${list.size} seleccionado(s)"
        b.toolbar.subtitle = FileNames.humanSize(list.sumOf { it.size.coerceAtLeast(0) })
    }

    /** Columnas según el ancho: cada miniatura ocupa al menos [CELL_DP] dp. */
    private fun spanCount(): Int =
        (resources.displayMetrics.widthPixels / resources.displayMetrics.density / CELL_DP).toInt().coerceAtLeast(2)

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!abortedOnCreate) (b.list.layoutManager as? GridLayoutManager)?.spanCount = spanCount()
    }

    override fun onStart() {
        super.onStart()
        if (!abortedOnCreate && VaultManager.isReady) reload()
    }

    private fun reload() {
        io({
            VaultManager.refreshSd()
            val list = ArrayList<VaultEntry>()
            VaultManager.vault(Location.INTERNAL)?.let { list += it.entries() }
            VaultManager.vault(Location.SD)?.let { v -> runCatching { list += v.entries() } }
            list to (VaultManager.vault(Location.INTERNAL)?.folders() ?: emptySet())
        }) { (list, names) ->
            all = list
            folderNames = names
            b.notice.visibility = View.VISIBLE
            when (VaultManager.sdState) {
                SdState.UNAVAILABLE -> b.notice.text = "La tarjeta SD no está disponible. Solo se muestran los archivos de la memoria interna."
                SdState.NEEDS_PASSWORD -> b.notice.text = "La bóveda de la tarjeta SD usa otra contraseña. Vuelve a elegir la carpeta en Ajustes para abrirla."
                else -> b.notice.visibility = View.GONE
            }
            b.chips.visibility = if (VaultManager.sdState == SdState.NOT_CONFIGURED) View.GONE else View.VISIBLE
            show()
        }
    }

    private fun show() {
        if (currentFolder.isNotEmpty() && currentFolder !in allFolders()) { currentFolder = ""; syncBack(); buildMenu() }
        val inLocation = all.filter { filter == null || it.location == filter }
        // En la pantalla principal, buscar encuentra archivos de cualquier carpeta.
        val searchingAll = currentFolder.isEmpty() && query.isNotEmpty()
        var list = inLocation.filter { it.name.contains(query, ignoreCase = true) && (searchingAll || it.folder == currentFolder) }
        adapter.folders = if (currentFolder.isNotEmpty()) emptyList() else allFolders()
            .filter { it.contains(query, ignoreCase = true) }
            .map { name -> inLocation.filter { it.folder == name }.let { FolderRow(name, it.size, it.sumOf { e -> e.size.coerceAtLeast(0) }) } }
        list = when (sort) {
            1 -> list.sortedBy { it.name.lowercase() }
            2 -> list.sortedByDescending { it.size }
            else -> list.sortedByDescending { it.date }
        }
        adapter.items = list
        adapter.notifyDataSetChanged()
        b.empty.visibility = if (list.isEmpty() && adapter.folders.isEmpty()) View.VISIBLE else View.GONE
        b.empty.text = when {
            all.isEmpty() -> "La bóveda está vacía.\nLo que descargues desde el navegador aparecerá aquí."
            currentFolder.isNotEmpty() && query.isEmpty() -> "Esta carpeta está vacía.\nEn la bóveda, selecciona archivos y usa «Mover a carpeta»."
            else -> "Ningún archivo coincide."
        }
        if (selecting) { selected.retainAll(all.map { it.key }.toSet()); showSelection(); return }
        b.toolbar.title = currentFolder.ifEmpty { "Bóveda" }
        b.toolbar.subtitle = "${list.size} archivos · ${FileNames.humanSize(list.sumOf { it.size.coerceAtLeast(0) })}"
    }

    private fun open(e: VaultEntry) {
        val cls = when {
            e.isImage -> ImageViewerActivity::class.java
            e.isVideo || e.isAudio -> MediaViewerActivity::class.java
            e.isPdf -> PdfViewerActivity::class.java
            else -> null
        }
        if (cls == null) {
            confirm(e.name, "Este tipo de archivo no se puede ver dentro de la app. Puedes exportarlo (descifrado) para abrirlo con otra aplicación.", "Exportar") { askExport(e) }
            return
        }
        if (cls == MediaViewerActivity::class.java) {
            // El reproductor recibe los videos y audios en el mismo orden en que se ven aquí.
            MediaViewerActivity.playlist = adapter.items.filter { it.isVideo == e.isVideo && (it.isVideo || it.isAudio) }
        }
        startActivity(Intent(this, cls).putExtra("loc", e.location.name).putExtra("id", e.id))
    }

    private fun actions(e: VaultEntry, anchor: View) {
        val other = if (e.location == Location.INTERNAL) Location.SD else Location.INTERNAL
        val m = PopupMenu(this, anchor)
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += "Abrir" to { open(e) }
        items += "Renombrar" to { rename(e) }
        if (VaultManager.vault(other) != null)
            items += (if (other == Location.SD) "Mover a la tarjeta SD" else "Mover a la memoria interna") to { move(e, other) }
        items += "Mover a carpeta…" to { pickFolder(listOf(e)) }
        items += "Exportar (descifrar)" to { askExport(e) }
        items += "Detalles" to { details(e) }
        items += "Eliminar" to {
            confirm("Eliminar", "¿Eliminar «${e.name}» definitivamente?", "Eliminar") {
                io({ VaultManager.vault(e.location)?.delete(e) ?: throw IOException("Bóveda no disponible") }) { Thumbnails.forget(e); reload() }
            }
        }
        items.forEachIndexed { i, p -> m.menu.add(0, i, i, p.first) }
        m.setOnMenuItemClickListener { items[it.itemId].second(); true }
        m.show()
    }

    private fun rename(e: VaultEntry) {
        textDialog("Renombrar", initial = e.name) { name ->
            if (name.isBlank()) return@textDialog
            io({ VaultManager.vault(e.location)?.rename(e, name) ?: throw IOException("Bóveda no disponible") }) { reload() }
        }
    }

    private fun details(e: VaultEntry) {
        val where = if (e.location == Location.SD) "Tarjeta SD" else "Memoria interna"
        val date = if (e.date > 0) DateFormat.getMediumDateFormat(this).format(Date(e.date)) + " " + DateFormat.getTimeFormat(this).format(Date(e.date)) else "?"
        MaterialAlertDialogBuilder(this).setTitle(e.name)
            .setMessage("Tipo: ${e.mime}\nTamaño: ${FileNames.humanSize(e.size)}\nFecha: $date\nUbicación: $where" +
                (e.sourceUrl?.let { "\nOrigen: $it" } ?: ""))
            .setPositiveButton("Cerrar", null).show()
    }

    private fun progress(title: String): ProgressDialog = ProgressDialog(this).apply {
        setMessage(title); setCancelable(false); show()
    }

    private fun move(e: VaultEntry, to: Location) {
        val dlg = progress("Moviendo…")
        io({
            val src = VaultManager.vault(e.location) ?: throw IOException("Bóveda de origen no disponible")
            val dst = VaultManager.vault(to) ?: throw IOException("Bóveda de destino no disponible")
            val free = dst.storage.freeSpace()
            if (free in 0 until e.size) throw IOException("No hay espacio suficiente en el destino")
            dst.copyFrom(src, e)
            // Solo se borra el original cuando la copia ya está completa.
            src.delete(e)
        }, onError = { ex -> dlg.dismiss(); toast("No se pudo mover: ${ex.message}"); reload() }) {
            dlg.dismiss(); Thumbnails.forget(e); reload()
        }
    }

    private fun askExport(e: VaultEntry) {
        confirm("Exportar", "El archivo se guardará SIN cifrar donde elijas y cualquiera con acceso a la tablet podrá verlo. La copia de la bóveda se conserva.", "Elegir destino") {
            exporting = e
            VaultManager.expectPicker()
            exportPicker.launch(e.name)
        }
    }

    private fun export(e: VaultEntry, uri: Uri) {
        val dlg = progress("Exportando…")
        io({
            val v = VaultManager.vault(e.location) ?: throw IOException("Bóveda no disponible")
            try {
                (contentResolver.openOutputStream(uri) ?: throw IOException("No se pudo escribir en el destino")).use { out ->
                    v.open(e).use { it.copyTo(out, 128 * 1024) }
                }
            } catch (ex: Exception) {
                runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) }
                throw ex
            }
        }, onError = { ex -> dlg.dismiss(); toast("No se pudo exportar: ${ex.message}") }) {
            dlg.dismiss(); toast("Archivo exportado")
        }
    }

    private fun askDeleteMany(list: List<VaultEntry>) {
        if (list.isEmpty()) { toast("No hay archivos seleccionados"); return }
        confirm("Eliminar", "¿Eliminar ${list.size} archivo(s) definitivamente?", "Eliminar") {
            batch("Eliminando", list, "eliminaron") { e ->
                (VaultManager.vault(e.location) ?: throw IOException("Bóveda no disponible")).delete(e)
                Thumbnails.forget(e)
            }
        }
    }

    private fun moveMany(list: List<VaultEntry>, to: Location) {
        val movable = list.filter { it.location != to }
        if (movable.isEmpty()) { toast(if (list.isEmpty()) "No hay archivos seleccionados" else "Los archivos seleccionados ya están ahí"); return }
        batch("Moviendo", movable, "movieron") { e ->
            val src = VaultManager.vault(e.location) ?: throw IOException("Bóveda de origen no disponible")
            val dst = VaultManager.vault(to) ?: throw IOException("Bóveda de destino no disponible")
            val free = dst.storage.freeSpace()
            if (free in 0 until e.size) throw IOException("No hay espacio suficiente en el destino")
            dst.copyFrom(src, e)
            src.delete(e)
            Thumbnails.forget(e)
        }
    }

    private fun askExportMany(list: List<VaultEntry>) {
        if (list.isEmpty()) { toast("No hay archivos seleccionados"); return }
        confirm("Exportar ${list.size} archivo(s)", "Se guardarán SIN cifrar en la carpeta que elijas y cualquiera con acceso a la tablet podrá verlos. Las copias de la bóveda se conservan.", "Elegir carpeta") {
            exportingMany = list
            VaultManager.expectPicker()
            exportFolderPicker.launch(null)
        }
    }

    private fun exportMany(list: List<VaultEntry>, tree: Uri) {
        val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
        batch("Exportando", list, "exportaron") { e ->
            val v = VaultManager.vault(e.location) ?: throw IOException("Bóveda no disponible")
            val doc = android.provider.DocumentsContract.createDocument(contentResolver, parent, e.mime.ifBlank { "application/octet-stream" }, e.name)
                ?: throw IOException("No se pudo crear el archivo en la carpeta")
            try {
                (contentResolver.openOutputStream(doc) ?: throw IOException("No se pudo escribir en el destino")).use { out ->
                    v.open(e).use { it.copyTo(out, 128 * 1024) }
                }
            } catch (ex: Exception) {
                runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, doc) }
                throw ex
            }
        }
    }

    /** Aplica [step] a cada archivo; un fallo no detiene el resto y al final se informa cuántos salieron bien. */
    private fun batch(verb: String, list: List<VaultEntry>, done: String, step: (VaultEntry) -> Unit) {
        val dlg = progress("$verb 1 de ${list.size}…")
        io({
            var ok = 0
            var lastError: Exception? = null
            list.forEachIndexed { i, e ->
                runOnUiThread { dlg.setMessage("$verb ${i + 1} de ${list.size}…") }
                try { step(e); ok++ } catch (ex: Exception) { lastError = ex }
            }
            ok to lastError
        }, onError = { ex -> dlg.dismiss(); toast("Error: ${ex.message}"); setSelecting(false); reload() }) { (ok, err) ->
            dlg.dismiss()
            toast(if (err == null) "Se $done $ok archivo(s)" else "Se $done $ok de ${list.size}. Error: ${err.message}")
            setSelecting(false)
            reload()
        }
    }

    private fun importFiles(uris: List<Uri>, fromGallery: Boolean) {
        val dlg = progress("Importando y cifrando…")
        val folder = currentFolder
        io({
            val v = VaultManager.downloadTarget()
            val imported = ArrayList<Uri>()
            var lastError: Exception? = null
            for (uri in uris) {
                var name: String? = null
                runCatching {
                    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) name = c.getString(0)
                    }
                }
                val p = v.newFile(name ?: "importado", contentResolver.getType(uri), null)
                p.folder = folder
                try {
                    (contentResolver.openInputStream(uri) ?: throw IOException("No se pudo leer el archivo")).use { it.copyTo(p.stream, 128 * 1024) }
                    p.commit()
                    imported += uri
                } catch (ex: Exception) {
                    p.abort()
                    lastError = ex
                }
            }
            Triple(imported, v.location, lastError)
        }, onError = { ex -> dlg.dismiss(); toast("No se pudo importar: ${ex.message}"); reload() }) { (imported, where, err) ->
            dlg.dismiss()
            reload()
            val place = if (where == Location.SD) "la tarjeta SD" else "la memoria interna"
            if (imported.size < uris.size) toast("Importados ${imported.size} de ${uris.size}. Error: ${err?.message}")
            if (imported.isEmpty()) return@io
            val what = if (fromGallery) "de la galería" else "originales"
            MaterialAlertDialogBuilder(this)
                .setTitle("${imported.size} archivo(s) cifrado(s) en $place")
                .setMessage("Los originales siguen sin cifrar y a la vista de cualquiera. ¿Eliminarlos $what? Solo quedará la copia de la bóveda.")
                .setPositiveButton("Eliminar originales") { _, _ -> deleteOriginals(imported) }
                .setNegativeButton("Conservar", null)
                .show()
        }
    }

    /** Borra los originales ya importados. Solo se llama con archivos cuya copia cifrada está completa. */
    private fun deleteOriginals(uris: List<Uri>) {
        io({
            uris.count { uri ->
                runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) }.getOrDefault(false)
            }
        }) { deleted ->
            toast(if (deleted == uris.size) "Originales eliminados"
            else "Se eliminaron $deleted de ${uris.size}. El resto no se pudo borrar desde la app: elimínalos a mano en la galería.")
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        var folders: List<FolderRow> = emptyList()
        var items: List<VaultEntry> = emptyList()
        override fun getItemCount() = folders.size + items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(ItemFileBinding.inflate(layoutInflater, parent, false))
        override fun onBindViewHolder(h: Holder, position: Int) {
            if (position < folders.size) {
                val f = folders[position]
                h.entry = null
                h.b.name.text = f.name
                h.b.info.text = "${f.count} archivo(s) · ${FileNames.humanSize(f.size)}"
                h.b.play.visibility = View.GONE
                h.b.thumb.scaleType = android.widget.ImageView.ScaleType.CENTER
                h.b.thumb.setImageResource(R.drawable.ic_folder)
                h.b.root.isChecked = false
                h.b.root.alpha = if (selecting) 0.4f else 1f
                h.b.more.visibility = if (selecting) View.INVISIBLE else View.VISIBLE
                h.b.more.contentDescription = "Acciones de carpeta"
                h.b.root.setOnClickListener { if (!selecting) openFolder(f.name) }
                h.b.root.setOnLongClickListener { if (!selecting) folderActions(f.name, it); true }
                h.b.more.setOnClickListener { folderActions(f.name, it) }
                return
            }
            val e = items[position - folders.size]
            h.entry = e
            h.b.root.alpha = 1f
            h.b.more.contentDescription = "Más acciones"
            h.b.name.text = e.name
            h.b.info.text = FileNames.humanSize(e.size) + (if (e.location == Location.SD) " · SD" else "") +
                (if (e.folder.isNotEmpty() && currentFolder.isEmpty()) " · ${e.folder}" else "")
            h.b.play.visibility = if (e.isVideo) View.VISIBLE else View.GONE
            val cached = Thumbnails.cached(e)
            if (cached != null) {
                h.b.thumb.setImageBitmap(cached); h.b.thumb.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            } else {
                h.b.thumb.scaleType = android.widget.ImageView.ScaleType.CENTER
                h.b.thumb.setImageResource(if (e.isImage || e.isVideo || e.isAudio || e.isPdf) R.drawable.ic_file else R.drawable.ic_file)
                VaultManager.vault(e.location)?.let { v ->
                    Thumbnails.load(v, e) { bmp ->
                        if (h.entry?.id == e.id) { h.b.thumb.setImageBitmap(bmp); h.b.thumb.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
                    }
                }
            }
            h.b.root.isCheckable = true
            h.b.root.isChecked = selecting && e.key in selected
            h.b.more.visibility = if (selecting) View.INVISIBLE else View.VISIBLE
            h.b.root.setOnClickListener { if (selecting) toggle(e) else open(e) }
            h.b.root.setOnLongClickListener {
                if (!selecting) { selected += e.key; setSelecting(true) } else toggle(e)
                true
            }
            h.b.more.setOnClickListener { actions(e, it) }
        }
    }

    companion object { private const val CELL_DP = 230 }

    private class Holder(val b: ItemFileBinding) : RecyclerView.ViewHolder(b.root) { var entry: VaultEntry? = null }
}
