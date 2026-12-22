package com.bulusky.tv.player

import android.content.Context
import android.net.Uri
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

class LibVlcPlayerAdapter(context: Context) {
    private val libVlc = LibVLC(
        context.applicationContext,
        arrayListOf("--network-caching=1500", "--rtsp-tcp", "--drop-late-frames")
    )
    val mediaPlayer = MediaPlayer(libVlc)

    fun play(url: String) {
        val media = Media(libVlc, Uri.parse(url)).apply {
            setHWDecoderEnabled(true, false)
        }
        mediaPlayer.media = media
        media.release()
        mediaPlayer.play()
    }

    fun stop() {
        mediaPlayer.stop()
    }

    fun release() {
        mediaPlayer.release()
        libVlc.release()
    }
}
