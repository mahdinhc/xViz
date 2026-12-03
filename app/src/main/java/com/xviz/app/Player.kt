package com.xviz.app

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class Player {
    private var mp: MediaPlayer? = null
    var playing by mutableStateOf(false)
    var durationMs by mutableStateOf(0)
    @Volatile private var lastPos = 0
    @Volatile private var lastWall = 0L

    fun load(ctx: Context, uri: Uri) {
        release()
        val m = MediaPlayer()
        m.setDataSource(ctx, uri)
        m.prepare()
        m.setOnCompletionListener { playing = false; m.seekTo(0); Store.seekFlag.set(true) }
        mp = m
        durationMs = m.duration
        lastPos = 0
    }
    fun toggle() {
        val m = mp ?: return
        if (m.isPlaying) { m.pause(); playing = false } else { m.start(); playing = true }
    }
    fun seekTo(ms: Int) {
        mp?.seekTo(ms); lastPos = ms; lastWall = System.nanoTime(); Store.seekFlag.set(true)
    }
    fun release() { try { mp?.release() } catch (_: Exception) {}; mp = null; playing = false }

    /** Smoothed playback clock in seconds, safe to call from any thread. */
    fun time(): Double {
        val m = mp ?: return 0.0
        return try {
            val now = System.nanoTime()
            val p = m.currentPosition
            if (!m.isPlaying) { lastPos = p; lastWall = now; p / 1000.0 }
            else {
                if (p != lastPos) { lastPos = p; lastWall = now }
                val extra = minOf((now - lastWall) / 1e6, 100.0)
                (lastPos + extra) / 1000.0
            }
        } catch (e: Exception) { lastPos / 1000.0 }
    }
}
