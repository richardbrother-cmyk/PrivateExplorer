package com.privateexplorer.app.browser

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.PopupMenu
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.privateexplorer.app.R
import com.privateexplorer.app.databinding.ActivityBrowserBinding
import com.privateexplorer.app.download.Downloader
import com.privateexplorer.app.download.DownloadsActivity
import com.privateexplorer.app.settings.SettingsActivity
import com.privateexplorer.app.ui.BaseActivity
import com.privateexplorer.app.ui.io
import com.privateexplorer.app.ui.textDialog
import com.privateexplorer.app.ui.toast
import com.privateexplorer.app.util.FileNames
import com.privateexplorer.app.vault.Location
import com.privateexplorer.app.vault.VaultManager
import com.privateexplorer.app.vaultui.VaultActivity
import org.json.JSONArray
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom

class BrowserActivity : BaseActivity() {
    override val needsVaultOnCreate = false
    private lateinit var b: ActivityBrowserBinding
    private val tabs = ArrayList<WebView>()
    private var current = -1
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    /** Tokens de un solo uso para que solo nuestro propio script pueda entregar un blob. */
    private val blobTokens = HashMap<String, String>()

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCallback = null
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val web: WebView? get() = tabs.getOrNull(current)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityBrowserBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.back.setOnClickListener { web?.let { if (it.canGoBack()) it.goBack() } }
        b.forward.setOnClickListener { web?.let { if (it.canGoForward()) it.goForward() } }
        b.reload.setOnClickListener { web?.let { if (b.progress.visibility == View.VISIBLE) it.stopLoading() else it.reload() } }
        b.tabsButton.setOnClickListener { showTabs() }
        b.menu.setOnClickListener { showMenu() }
        b.url.setOnEditorActionListener { _, id, ev ->
            val enter = id == EditorInfo.IME_NULL && ev != null && ev.action == android.view.KeyEvent.ACTION_DOWN
            if (id == EditorInfo.IME_ACTION_GO || enter) { go(b.url.text.toString()); true } else id == EditorInfo.IME_NULL
        }
        b.url.setOnFocusChangeListener { _, focused -> if (!focused) showUrl() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val w = web
                when {
                    customView != null -> hideCustomView()
                    b.url.hasFocus() -> { b.url.clearFocus(); w?.requestFocus() }
                    w != null && w.canGoBack() -> w.goBack()
                    tabs.size > 1 -> closeTab(current)
                    else -> moveTaskToBack(true)
                }
            }
        })
        newTab(null)
    }

    override fun onStart() {
        super.onStart()
        if (VaultManager.clearRequested) {
            VaultManager.clearRequested = false
            tabs.forEach { it.clearCache(true); it.clearFormData() }
        }
    }

    override fun onResume() { super.onResume(); web?.onResume() }
    override fun onPause() { web?.onPause(); super.onPause() }

    override fun onDestroy() {
        tabs.forEach { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        tabs.clear()
        super.onDestroy()
    }

    // ---- Pestañas ----
    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val w = WebView(this)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportMultipleWindows(true)
            allowFileAccess = false
            allowContentAccess = false
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, false)
        w.webViewClient = Client()
        w.webChromeClient = Chrome()
        w.addJavascriptInterface(Bridge(), "PXBridge")
        w.setDownloadListener { url, userAgent, contentDisposition, mime, _ ->
            onDownloadRequested(url, contentDisposition, mime, userAgent, w.url)
        }
        w.setOnTouchListener { _, ev -> lastTouchX = ev.x; lastTouchY = ev.y; false }
        w.setOnLongClickListener { onLongPress(w) }
        return w
    }

    private fun newTab(url: String?, select: Boolean = true): WebView {
        val w = createWebView()
        tabs.add(w)
        if (select) selectTab(tabs.size - 1)
        if (url != null) w.loadUrl(url)
        else if (select) focusUrlBar()
        updateTabCount()
        return w
    }

    private fun selectTab(index: Int) {
        web?.onPause()
        current = index
        val w = tabs[index]
        b.webContainer.removeAllViews()
        b.webContainer.addView(w, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        w.onResume()
        b.progress.visibility = if (w.progress in 1..99) View.VISIBLE else View.GONE
        showUrl()
        updateNav()
    }

    private fun closeTab(index: Int) {
        val w = tabs.removeAt(index)
        (w.parent as? ViewGroup)?.removeView(w)
        w.destroy()
        if (tabs.isEmpty()) { current = -1; newTab(null) }
        else {
            val next = when { index < current -> current - 1; index == current -> minOf(index, tabs.size - 1); else -> current }
            current = -1
            selectTab(next)
        }
        updateTabCount()
    }

    private fun updateTabCount() { b.tabsButton.text = tabs.size.toString() }

    private fun showTabs() {
        val titles = tabs.mapIndexed { i, w ->
            val t = w.title?.takeIf { it.isNotBlank() && it != "about:blank" } ?: displayUrl(w.url).ifEmpty { "Pestaña nueva" }
            (if (i == current) "● " else "") + t
        }.toTypedArray()
        MaterialAlertDialogBuilder(this).setTitle("Pestañas")
            .setItems(titles) { _, i -> selectTab(i) }
            .setPositiveButton("Nueva pestaña") { _, _ -> newTab(null) }
            .setNeutralButton("Cerrar actual") { _, _ -> closeTab(current) }
            .setNegativeButton("Cerrar todas") { _, _ -> while (tabs.size > 1) closeTab(tabs.size - 1); closeTab(0) }
            .show()
    }

    // ---- Barra de direcciones ----
    private fun displayUrl(url: String?) = if (url == null || url == "about:blank") "" else url

    private fun showUrl() { if (!b.url.hasFocus()) b.url.setText(displayUrl(web?.url)) }

    private fun updateNav() {
        b.back.alpha = if (web?.canGoBack() == true) 1f else 0.35f
        b.forward.alpha = if (web?.canGoForward() == true) 1f else 0.35f
    }

    private fun focusUrlBar() {
        b.url.setText("")
        b.url.requestFocus()
    }

    private fun go(input: String) {
        val text = input.trim()
        if (text.isEmpty()) return
        val url = when {
            Regex("^(https?|about|data|blob):", RegexOption.IGNORE_CASE).containsMatchIn(text) -> text
            !text.contains(' ') && (text.contains('.') || text.startsWith("localhost")) -> "https://$text".also { httpsGuess = it }
            else -> searchUrl(text)
        }
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(b.url.windowToken, 0)
        b.url.clearFocus()
        web?.let { it.loadUrl(url); it.requestFocus() }
    }

    /** Dirección escrita sin esquema que probamos con https; si el sitio no lo admite, se reintenta con http. */
    private var httpsGuess: String? = null

    private fun searchUrl(q: String): String {
        val e = URLEncoder.encode(q, "UTF-8")
        return when (VaultManager.searchEngine) {
            "google" -> "https://www.google.com/search?q=$e"
            "bing" -> "https://www.bing.com/search?q=$e"
            else -> "https://duckduckgo.com/?q=$e"
        }
    }

    // ---- Menú ----
    private fun showMenu() {
        val m = PopupMenu(this, b.menu)
        val items = listOf<Pair<String, () -> Unit>>(
            "Nueva pestaña" to { newTab(null) },
            "Bóveda" to { startActivity(Intent(this, VaultActivity::class.java)) },
            "Descargas" to { startActivity(Intent(this, DownloadsActivity::class.java)) },
            "Descargar video de esta página" to { findMedia() },
            "Marcadores" to { showBookmarks() },
            "Añadir a marcadores" to { addBookmark() },
            "Ajustes" to { startActivity(Intent(this, SettingsActivity::class.java)) },
            "Bloquear ahora" to { VaultManager.lockNow(); recreateLock() },
        )
        items.forEachIndexed { i, p -> m.menu.add(0, i, i, p.first) }
        m.setOnMenuItemClickListener { items[it.itemId].second(); true }
        m.show()
    }

    private fun recreateLock() {
        startActivity(Intent(this, com.privateexplorer.app.ui.LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun addBookmark() {
        val w = web ?: return
        val url = w.url?.takeIf { it.startsWith("http") } ?: return toast("No hay ninguna página abierta")
        textDialog("Añadir a marcadores", initial = w.title ?: url, hint = "Nombre") { name ->
            io({ Bookmarks.add(Bookmark(name.ifBlank { url }, url)) }) { toast("Marcador guardado") }
        }
    }

    private fun showBookmarks() {
        io({ Bookmarks.load() }) { list ->
            if (list.isEmpty()) return@io toast("Aún no tienes marcadores")
            MaterialAlertDialogBuilder(this).setTitle("Marcadores")
                .setItems(list.map { it.title }.toTypedArray()) { _, i -> web?.loadUrl(list[i].url) }
                .setNeutralButton("Eliminar…") { _, _ ->
                    MaterialAlertDialogBuilder(this).setTitle("Eliminar marcador")
                        .setItems(list.map { it.title }.toTypedArray()) { _, i -> io({ Bookmarks.remove(list[i]) }) { toast("Marcador eliminado") } }
                        .setNegativeButton("Cancelar", null).show()
                }
                .setNegativeButton("Cerrar", null).show()
        }
    }

    // ---- Descargas ----
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    /** Script común: describe un elemento de video/audio (dirección, tamaño, duración). */
    private val mediaInfoJs = """
        function pxInfo(el){var u=el.currentSrc||el.src||'';
        if(!u){var s=el.querySelectorAll('source');for(var j=0;j<s.length;j++){if(s[j].src){u=s[j].src;break}}}
        var r=el.getBoundingClientRect();
        return {u:u,w:el.videoWidth||0,h:el.videoHeight||0,d:isFinite(el.duration)?el.duration:0,
        a:Math.max(0,r.width)*Math.max(0,r.height),p:!el.paused,v:el.tagName=='VIDEO'}}
    """.trimIndent()

    private class MediaInfo(val url: String, val width: Int, val height: Int, val duration: Double, val area: Double, val playing: Boolean, val video: Boolean) {
        val direct get() = url.startsWith("http") && !url.substringBefore('?').endsWith(".m3u8", true) && !url.substringBefore('?').endsWith(".mpd", true)
        fun label(): String {
            val parts = ArrayList<String>()
            if (duration > 0) { val t = duration.toInt(); parts += if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60) }
            if (width > 0 && height > 0) parts += "${width}×${height}"
            if (playing) parts += "reproduciendo"
            val name = if (url.startsWith("http")) FileNames.guess(url, null, null) else if (video) "video" else "audio"
            return if (parts.isEmpty()) name else "$name  (${parts.joinToString(" · ")})"
        }
    }

    private fun parseMedia(result: String?): List<MediaInfo> = runCatching {
        val arr = JSONArray(org.json.JSONTokener(result).nextValue() as String)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            MediaInfo(o.optString("u"), o.optInt("w"), o.optInt("h"), o.optDouble("d", 0.0), o.optDouble("a", 0.0), o.optBoolean("p"), o.optBoolean("v", true))
        }
    }.getOrDefault(emptyList())

    /** Pulsación larga sobre un video: busca el elemento que hay bajo el dedo (aunque lo tape el reproductor). */
    private fun longPressMedia(w: WebView) {
        if (w.width == 0) return
        val fx = lastTouchX / w.width
        val fy = lastTouchY / w.height
        val js = """
            (function(){$mediaInfoJs
            var vv=window.visualViewport,x,y;
            if(vv){x=vv.offsetLeft+$fx*vv.width;y=vv.offsetTop+$fy*vv.height}else{x=$fx*window.innerWidth;y=$fy*window.innerHeight}
            var els=document.elementsFromPoint?document.elementsFromPoint(x,y):[document.elementFromPoint(x,y)];
            var found=null,frame=false;
            for(var i=0;i<els.length&&!found;i++){var e=els[i];if(!e)continue;
              if(e.tagName=='VIDEO')found=e;else if(e.tagName=='IFRAME')frame=true}
            if(!found){var all=document.querySelectorAll('video');
              for(var k=0;k<all.length;k++){var r=all[k].getBoundingClientRect();
                if(x>=r.left&&x<=r.right&&y>=r.top&&y<=r.bottom){found=all[k];break}}}
            if(found)return JSON.stringify([pxInfo(found)]);
            return JSON.stringify(frame?'frame':'none')})()
        """.trimIndent()
        w.evaluateJavascript(js) { result ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val m = parseMedia(result).firstOrNull()
            when {
                m == null -> if (result?.contains("frame") == true) toast("Este video está incrustado desde otro sitio. Prueba a abrirlo en pantalla completa o usa el menú «Descargar video de esta página».")
                !m.direct -> toast("Este video se emite en streaming y no se puede descargar")
                else -> MaterialAlertDialogBuilder(this).setTitle(m.label())
                    .setItems(arrayOf("Descargar este video a la bóveda", "Abrir video en pestaña nueva", "Copiar enlace del video")) { _, i ->
                        when (i) {
                            0 -> onDownloadRequested(m.url, null, null, w.settings.userAgentString, w.url)
                            1 -> newTab(m.url)
                            else -> copy(m.url)
                        }
                    }.show()
            }
        }
    }

    private fun onLongPress(w: WebView): Boolean {
        val hit = w.hitTestResult
        val extra = hit.extra
        if (extra == null || hit.type == WebView.HitTestResult.UNKNOWN_TYPE) { longPressMedia(w); return false }
        val options = ArrayList<Pair<String, () -> Unit>>()
        when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                options += "Abrir en pestaña nueva" to { newTab(extra); Unit }
                options += "Descargar enlace a la bóveda" to { onDownloadRequested(extra, null, null, w.settings.userAgentString, w.url) }
                options += "Copiar enlace" to { copy(extra) }
            }
            WebView.HitTestResult.IMAGE_TYPE -> {
                options += "Descargar imagen a la bóveda" to { onDownloadRequested(extra, null, null, w.settings.userAgentString, w.url) }
                options += "Abrir imagen en pestaña nueva" to { newTab(extra); Unit }
            }
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                options += "Descargar imagen a la bóveda" to { onDownloadRequested(extra, null, null, w.settings.userAgentString, w.url) }
                // El enlace que envuelve la imagen se pide aparte.
                val handler = android.os.Handler(android.os.Looper.getMainLooper()) { m ->
                    m.data.getString("url")?.let { link ->
                        MaterialAlertDialogBuilder(this).setItems(arrayOf("Abrir enlace en pestaña nueva", "Descargar enlace a la bóveda", "Copiar enlace")) { _, i ->
                            when (i) {
                                0 -> newTab(link)
                                1 -> onDownloadRequested(link, null, null, w.settings.userAgentString, w.url)
                                else -> copy(link)
                            }
                        }.show()
                    }
                    true
                }
                options += "Opciones del enlace…" to { w.requestFocusNodeHref(handler.obtainMessage()) }
            }
            else -> { longPressMedia(w); return false }
        }
        MaterialAlertDialogBuilder(this).setTitle(extra.take(120))
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }.show()
        return true
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("enlace", text))
        toast("Enlace copiado")
    }

    private fun targetLabel(): String =
        if (VaultManager.downloadToSd && VaultManager.vault(Location.SD) != null) "la tarjeta SD" else "la memoria interna"

    private fun onDownloadRequested(url: String, contentDisposition: String?, mime: String?, userAgent: String?, referer: String?) {
        if (isFinishing || isDestroyed) return
        val isHttp = url.startsWith("http://", true) || url.startsWith("https://", true)
        val isData = url.startsWith("data:", true)
        val isBlob = url.startsWith("blob:", true)
        if (!isHttp && !isData && !isBlob) return toast("Este tipo de enlace no se puede descargar")
        val suggested = when {
            isData -> FileNames.guess(null, null, url.substring(5).substringBefore(',').substringBefore(';'))
            isBlob -> FileNames.guess(null, contentDisposition, mime)
            else -> FileNames.guess(url, contentDisposition, mime)
        }
        var note = ""
        if (VaultManager.downloadToSd) {
            VaultManager.refreshSd()
            if (VaultManager.vault(Location.SD) == null) note = "\n\nLa tarjeta SD no está disponible: se usará la memoria interna."
        }
        textDialog("Descargar a la bóveda", "Se guardará cifrado en ${targetLabel()}.$note", initial = suggested, hint = "Nombre del archivo", ok = "Descargar") { typed ->
            val name = FileNames.sanitize(typed.ifBlank { suggested })
            when {
                isHttp -> {
                    askNotificationPermission()
                    Downloader.enqueue(this, url, name, mime, referer, userAgent, CookieManager.getInstance().getCookie(url))
                    toast("Descarga iniciada")
                }
                isData -> io({
                    val header = url.substring(5).substringBefore(',')
                    val payload = url.substringAfter(',')
                    val bytes = if (header.endsWith(";base64", true)) Base64.decode(payload, Base64.DEFAULT)
                    else URLDecoder.decode(payload, "UTF-8").toByteArray()
                    Downloader.saveBytes(name, header.substringBefore(';').ifBlank { null }, bytes, null)
                }) { toast("Guardado en la bóveda") }
                else -> fetchBlob(url, name, mime)
            }
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !VaultManager.prefs.getBoolean("askedNotif", false)) {
            VaultManager.prefs.edit().putBoolean("askedNotif", true).apply()
            VaultManager.expectPicker()
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Los enlaces blob: solo existen dentro de la página, así que la propia página nos entrega los datos. */
    private fun fetchBlob(url: String, name: String, mime: String?) {
        val w = web ?: return
        val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        blobTokens[token] = name
        val js = """
            (function(){fetch(${org.json.JSONObject.quote(url)}).then(function(r){return r.blob()}).then(function(bl){
            var fr=new FileReader();fr.onload=function(){PXBridge.blob('$token',fr.result)};
            fr.onerror=function(){PXBridge.blob('$token','')};fr.readAsDataURL(bl)})
            .catch(function(){PXBridge.blob('$token','')})})()
        """.trimIndent()
        w.evaluateJavascript(js, null)
        toast("Preparando descarga…")
        if (mime != null) blobMimes[token] = mime
    }
    private val blobMimes = HashMap<String, String>()

    private inner class Bridge {
        @JavascriptInterface
        fun blob(token: String, dataUrl: String) {
            runOnUiThread {
                val name = blobTokens.remove(token) ?: return@runOnUiThread
                val mimeHint = blobMimes.remove(token)
                if (!dataUrl.startsWith("data:") || !dataUrl.contains(",")) return@runOnUiThread toast("No se pudo descargar este archivo")
                io({
                    val header = dataUrl.substring(5).substringBefore(',')
                    val bytes = Base64.decode(dataUrl.substringAfter(','), Base64.DEFAULT)
                    Downloader.saveBytes(name, header.substringBefore(';').ifBlank { mimeHint }, bytes, null)
                }) { toast("Guardado en la bóveda") }
            }
        }
    }

    private fun findMedia() {
        val w = web ?: return
        val js = """
            (function(){$mediaInfoJs
            var out=[],els=document.querySelectorAll('video,audio');
            for(var i=0;i<els.length;i++)out.push(pxInfo(els[i]));
            return JSON.stringify(out)})()
        """.trimIndent()
        w.evaluateJavascript(js) { result ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val all = parseMedia(result).filter { it.url.isNotEmpty() }
            // El más grande en pantalla primero: los anuncios suelen ser más pequeños.
            val direct = all.filter { it.direct }.distinctBy { it.url }.sortedByDescending { it.area }
            when {
                all.isEmpty() -> toast("No se encontró ningún video en esta página")
                direct.isEmpty() -> toast("El video de esta página se emite en streaming y no se puede descargar")
                direct.size == 1 -> onDownloadRequested(direct[0].url, null, null, w.settings.userAgentString, w.url)
                else -> MaterialAlertDialogBuilder(this).setTitle("¿Qué video quieres descargar?")
                    .setItems(direct.map { it.label() }.toTypedArray()) { _, i ->
                        onDownloadRequested(direct[i].url, null, null, w.settings.userAgentString, w.url)
                    }
                    .setNegativeButton("Cancelar", null).show()
            }
        }
    }

    // ---- Pantalla completa ----
    private fun hideCustomView() {
        val v = customView ?: return
        b.fullscreen.removeView(v)
        b.fullscreen.visibility = View.GONE
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        WindowInsetsControllerCompat(window, b.root).show(WindowInsetsCompat.Type.systemBars())
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val scheme = request.url.scheme?.lowercase() ?: return true
            if (scheme in setOf("http", "https", "about", "data", "blob", "javascript")) return false
            if (request.isForMainFrame && request.hasGesture()) toast("Enlace a otra aplicación bloqueado")
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            val guess = httpsGuess ?: return
            if (request.isForMainFrame && request.url.toString().trimEnd('/') == guess.trimEnd('/')) {
                httpsGuess = null
                view.loadUrl("http://" + guess.removePrefix("https://"))
            }
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (view === web) { showUrl(); updateNav() }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (url != null && httpsGuess?.let { url.startsWith(it) } == true) httpsGuess = null
            if (view === web) { showUrl(); updateNav() }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            if (view === web) { showUrl(); updateNav() }
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (view !== web) return
            b.progress.progress = newProgress
            b.progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            b.reload.setImageResource(if (newProgress in 1..99) R.drawable.ic_close else R.drawable.ic_refresh)
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            if (!isUserGesture) return false // sin ventanas emergentes no pedidas
            val w = newTab(null)
            b.url.clearFocus()
            (resultMsg.obj as WebView.WebViewTransport).webView = w
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) {
            val i = tabs.indexOf(window)
            if (i >= 0) closeTab(i)
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) { callback.onCustomViewHidden(); return }
            customView = view
            customViewCallback = callback
            b.fullscreen.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            b.fullscreen.visibility = View.VISIBLE
            WindowInsetsControllerCompat(window, b.root).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }

        override fun onHideCustomView() = hideCustomView()

        override fun onShowFileChooser(webView: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = callback
            return try {
                VaultManager.expectPicker()
                filePicker.launch(params.createIntent())
                true
            } catch (e: Exception) {
                fileCallback = null
                false
            }
        }

        // Cámara, micrófono y ubicación: denegados siempre.
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)
    }
}
