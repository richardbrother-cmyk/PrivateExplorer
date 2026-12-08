package com.privateexplorer.app.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.privateexplorer.app.R

/** Mantiene vivas las descargas en segundo plano. La notificación nunca muestra nombres. */
class DownloadService : Service() {
    private val listener: () -> Unit = { update() }
    private var lastShown = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Descargas", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
        })
        Downloader.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            ServiceCompat.startForeground(this, ID_PROGRESS, progressNotification(), type)
        } catch (e: Exception) {
            // Sin permiso para primer plano: las descargas siguen mientras la app esté abierta.
        }
        update()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Downloader.removeListener(listener)
        super.onDestroy()
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, DownloadsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun progressNotification(): Notification {
        val active = Downloader.items.filter { it.active }
        val known = active.isNotEmpty() && active.all { it.total > 0 }
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(if (active.size == 1) "Descargando 1 archivo" else "Descargando ${active.size} archivos")
            .setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(contentIntent())
        if (known) {
            val total = active.sumOf { it.total }
            val done = active.sumOf { it.bytes }
            b.setProgress(1000, (done * 1000 / total).toInt().coerceIn(0, 1000), false)
        } else {
            b.setProgress(0, 0, true)
        }
        return b.build()
    }

    private fun update() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Downloader.activeCount() == 0) {
            val done = Downloader.items.count { it.state == Downloader.State.DONE }
            val failed = Downloader.items.count { it.state == Downloader.State.FAILED }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            if (done + failed > 0) {
                val text = when {
                    failed == 0 -> "Descargas completadas"
                    done == 0 -> "Una descarga ha fallado"
                    else -> "Descargas terminadas, alguna con errores"
                }
                runCatching {
                    nm.notify(ID_DONE, NotificationCompat.Builder(this, CHANNEL)
                        .setSmallIcon(R.drawable.ic_download).setContentTitle(text)
                        .setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_SECRET)
                        .setContentIntent(contentIntent()).build())
                }
            }
            stopSelf()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastShown < 1000) return
        lastShown = now
        runCatching { nm.notify(ID_PROGRESS, progressNotification()) }
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID_PROGRESS = 1
        private const val ID_DONE = 2
    }
}
