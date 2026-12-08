package com.privateexplorer.app.viewer

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.privateexplorer.app.databinding.ActivityMediaBinding
import com.privateexplorer.app.ui.toast

@OptIn(UnstableApi::class)
class MediaViewerActivity : ViewerBase() {
    private var player: ExoPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!resolveEntry()) return
        val b = ActivityMediaBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.toolbar.title = entry.name
        b.toolbar.setNavigationOnClickListener { finish() }
        b.player.setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener { v -> b.toolbar.visibility = v })
        val factory = DataSource.Factory { VaultDataSource(vault, entry) }
        val source = ProgressiveMediaSource.Factory(factory)
            .createMediaSource(MediaItem.Builder().setUri(Uri.parse("vault://${entry.id}")).setMimeType(entry.mime).build())
        player = ExoPlayer.Builder(this).build().also { p ->
            b.player.player = p
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    toast("No se pudo reproducir: formato no compatible o archivo dañado")
                }
            })
            p.setMediaSource(source)
            p.prepare()
            p.playWhenReady = true
        }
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
}
