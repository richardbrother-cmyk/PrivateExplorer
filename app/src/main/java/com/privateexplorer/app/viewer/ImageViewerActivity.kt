package com.privateexplorer.app.viewer

import android.os.Bundle
import android.view.View
import com.privateexplorer.app.databinding.ActivityImageBinding
import com.privateexplorer.app.ui.io
import com.privateexplorer.app.ui.toast
import com.privateexplorer.app.vaultui.Images

class ImageViewerActivity : ViewerBase() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!resolveEntry()) return
        val b = ActivityImageBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.toolbar.title = entry.name
        b.toolbar.setNavigationOnClickListener { finish() }
        b.image.setOnClickListener { b.toolbar.visibility = if (b.toolbar.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        io({ Images.decode(vault, entry, 4096) }, onError = { e ->
            b.progress.visibility = View.GONE
            toast("No se pudo abrir la imagen: ${e.message}")
            finish()
        }) { bmp ->
            b.progress.visibility = View.GONE
            if (bmp == null) { toast("Formato de imagen no compatible"); finish() } else b.image.setImageBitmap(bmp)
        }
    }
}
