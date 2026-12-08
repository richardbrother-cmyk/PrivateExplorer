package com.privateexplorer.app.download

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.privateexplorer.app.databinding.ActivityListBinding
import com.privateexplorer.app.databinding.ItemDownloadBinding
import com.privateexplorer.app.ui.BaseActivity
import com.privateexplorer.app.util.FileNames
import com.privateexplorer.app.vault.Location

class DownloadsActivity : BaseActivity() {
    override val needsVaultOnCreate = false
    private lateinit var b: ActivityListBinding
    private val adapter = Adapter()
    private val listener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityListBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.toolbar.title = "Descargas"
        b.toolbar.setNavigationOnClickListener { finish() }
        b.toolbar.menu.add("Limpiar terminadas").setOnMenuItemClickListener { Downloader.clearFinished(); true }
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        b.list.itemAnimator = null
        b.empty.text = "No hay descargas en esta sesión.\nLos archivos descargados están en la Bóveda."
    }

    override fun onStart() { super.onStart(); Downloader.addListener(listener); refresh() }
    override fun onStop() { Downloader.removeListener(listener); super.onStop() }

    private fun refresh() {
        adapter.items = Downloader.items.toList()
        adapter.notifyDataSetChanged()
        b.empty.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        var items: List<Downloader.Item> = emptyList()
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemDownloadBinding.inflate(layoutInflater, parent, false))
        override fun onBindViewHolder(h: Holder, position: Int) {
            val it = items[position]
            val v = h.b
            v.name.text = it.name
            val where = when (it.location) { Location.SD -> " · Tarjeta SD"; Location.INTERNAL -> " · Memoria interna"; null -> "" }
            v.progress.visibility = if (it.active) View.VISIBLE else View.GONE
            when (it.state) {
                Downloader.State.QUEUED -> { v.status.text = "En cola"; v.progress.isIndeterminate = true }
                Downloader.State.RUNNING -> {
                    if (it.total > 0) {
                        v.progress.isIndeterminate = false
                        v.progress.progress = (it.bytes * 100 / it.total).toInt()
                        v.status.text = "${FileNames.humanSize(it.bytes)} de ${FileNames.humanSize(it.total)}$where"
                    } else {
                        v.progress.isIndeterminate = true
                        v.status.text = "${FileNames.humanSize(it.bytes)}$where"
                    }
                }
                Downloader.State.DONE -> v.status.text = "Completada · ${FileNames.humanSize(it.bytes)}$where"
                Downloader.State.FAILED -> v.status.text = "Falló: ${it.error}"
                Downloader.State.CANCELED -> v.status.text = "Cancelada"
            }
            when {
                it.active -> { v.action.visibility = View.VISIBLE; v.action.text = "Cancelar"; v.action.setOnClickListener { _ -> Downloader.cancel(it) } }
                it.state == Downloader.State.DONE -> v.action.visibility = View.GONE
                else -> { v.action.visibility = View.VISIBLE; v.action.text = "Reintentar"; v.action.setOnClickListener { _ -> Downloader.retry(this@DownloadsActivity, it) } }
            }
        }
    }

    private class Holder(val b: ItemDownloadBinding) : RecyclerView.ViewHolder(b.root)
}
