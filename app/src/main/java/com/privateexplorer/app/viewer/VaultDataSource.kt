package com.privateexplorer.app.viewer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.privateexplorer.app.vault.InterruptSafe
import com.privateexplorer.app.vault.Vault
import com.privateexplorer.app.vault.VaultEntry
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/** Fuente de ExoPlayer que descifra al vuelo, con acceso aleatorio para poder adelantar. */
@UnstableApi
class VaultDataSource(private val vault: Vault, private val entry: VaultEntry) : BaseDataSource(false) {
    private var channel: SeekableByteChannel? = null
    private var remaining = 0L
    private var uri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val size = InterruptSafe.io {
            val ch = vault.channel(entry)
            channel = ch
            val size = ch.size()
            if (dataSpec.position > size) throw IOException("Posición fuera del archivo")
            ch.position(dataSpec.position)
            size
        }
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, size - dataSpec.position) else size - dataSpec.position
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val ch = channel ?: throw IOException("Fuente cerrada")
        val n = InterruptSafe.io { ch.read(ByteBuffer.wrap(buffer, offset, minOf(length.toLong(), remaining).toInt())) }
        if (n < 0) return C.RESULT_END_OF_INPUT
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        val ch = channel
        channel = null
        uri = null
        if (ch != null) {
            try { runCatching { ch.close() } } finally { transferEnded() }
        }
    }
}
