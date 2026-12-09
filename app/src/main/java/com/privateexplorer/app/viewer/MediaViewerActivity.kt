package com.privateexplorer.app.viewer

import android.net.Uri
import android.os.Bundle
import android.view.MenuItem
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.privateexplorer.app.databinding.ActivityMediaBinding
import com.privateexplorer.app.ui.toast
import com.privateexplorer.app.vault.VaultEntry
import com.privateexplorer.app.vault.VaultManager

@OptIn(UnstableApi::class)
class MediaViewerActivity : ViewerBase() {
    private var player: ExoPlayer? = null
    private lateinit var b: ActivityMediaBinding
    private var items: List<VaultEntry> = emptyList()
    private lateinit var autoItem: MenuItem
    private lateinit var shuffleItem: MenuItem
    private lateinit var repeatItem: MenuItem
    private val prefs get() = VaultManager.prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!resolveEntry()) return
        b = ActivityMediaBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.toolbar.setNavigationOnClickListener { finish() }
        b.player.setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener { v -> b.toolbar.visibility = v })

        // Lista de reproducción: los videos y audios tal como estaban ordenados en la bóveda.
        val list = playlist.filter { VaultManager.vault(it.location) != null }
        items = if (list.any { it.id == entry.id && it.location == entry.location }) list else listOf(entry)
        val start = items.indexOfFirst { it.id == entry.id && it.location == entry.location }.coerceAtLeast(0)

        val p = ExoPlayer.Builder(this).build()
        player = p
        b.player.player = p
        b.player.setShowShuffleButton(true)
        b.player.setRepeatToggleModes(androidx.media3.common.util.RepeatModeUtil.REPEAT_TOGGLE_MODE_ONE or androidx.media3.common.util.RepeatModeUtil.REPEAT_TOGGLE_MODE_ALL)
        b.player.setShowNextButton(items.size > 1)
        b.player.setShowPreviousButton(items.size > 1)

        p.shuffleModeEnabled = prefs.getBoolean("playShuffle", false)
        p.repeatMode = prefs.getInt("playRepeat", Player.REPEAT_MODE_OFF)
        p.pauseAtEndOfMediaItems = !prefs.getBoolean("playAuto", true)

        b.toolbar.menu.apply {
            autoItem = add("Reproducción automática").setCheckable(true).setOnMenuItemClickListener {
                val on = !prefs.getBoolean("playAuto", true)
                prefs.edit().putBoolean("playAuto", on).apply()
                p.pauseAtEndOfMediaItems = !on
                updateMenu(); true
            }
            shuffleItem = add("Aleatorio").setCheckable(true).setOnMenuItemClickListener {
                p.shuffleModeEnabled = !p.shuffleModeEnabled; true
            }
            repeatItem = add("Repetir").setOnMenuItemClickListener {
                MaterialAlertDialogBuilder(this@MediaViewerActivity).setTitle("Repetir")
                    .setSingleChoiceItems(arrayOf("No repetir", "Repetir este", "Repetir todos"), repeatIndex(p.repeatMode)) { d, i ->
                        p.repeatMode = when (i) { 1 -> Player.REPEAT_MODE_ONE; 2 -> Player.REPEAT_MODE_ALL; else -> Player.REPEAT_MODE_OFF }
                        d.dismiss()
                    }.show()
                true
            }
        }

        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val name = items.getOrNull(p.currentMediaItemIndex)?.name ?: ""
                toast("No se pudo reproducir «$name»: formato no compatible o archivo dañado")
                // Con varios archivos, uno defectuoso no debe detener la lista.
                if (items.size > 1 && p.hasNextMediaItem() && prefs.getBoolean("playAuto", true)) {
                    p.seekToNextMediaItem(); p.prepare()
                }
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = updateTitle()
            override fun onShuffleModeEnabledChanged(enabled: Boolean) {
                prefs.edit().putBoolean("playShuffle", enabled).apply(); updateMenu()
            }
            override fun onRepeatModeChanged(repeatMode: Int) {
                prefs.edit().putInt("playRepeat", repeatMode).apply(); updateMenu()
            }
        })
        p.setMediaSources(items.map { source(it) }, start, 0L)
        p.prepare()
        p.playWhenReady = true
        updateTitle()
        updateMenu()
    }

    private fun source(e: VaultEntry): MediaSource {
        val factory = DataSource.Factory {
            VaultDataSource(VaultManager.vault(e.location) ?: vault, e)
        }
        return ProgressiveMediaSource.Factory(factory).createMediaSource(
            MediaItem.Builder().setUri(Uri.parse("vault://${e.location}/${e.id}")).setMimeType(e.mime).build())
    }

    private fun repeatIndex(mode: Int) = when (mode) { Player.REPEAT_MODE_ONE -> 1; Player.REPEAT_MODE_ALL -> 2; else -> 0 }

    private fun updateTitle() {
        val p = player ?: return
        val i = p.currentMediaItemIndex
        b.toolbar.title = items.getOrNull(i)?.name ?: entry.name
        b.toolbar.subtitle = if (items.size > 1) "${i + 1} de ${items.size}" else null
    }

    private fun updateMenu() {
        val p = player ?: return
        autoItem.isChecked = prefs.getBoolean("playAuto", true)
        autoItem.isVisible = items.size > 1
        shuffleItem.isChecked = p.shuffleModeEnabled
        shuffleItem.isVisible = items.size > 1
        repeatItem.title = "Repetir: " + arrayOf("no", "este", "todos")[repeatIndex(p.repeatMode)]
    }

    override fun onStop() {
        player?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        /** La bóveda deja aquí la lista visible justo antes de abrir el reproductor. */
        @Volatile var playlist: List<VaultEntry> = emptyList()
    }
}
