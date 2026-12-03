package com.xviz.app

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class AudioData(val pcm: ByteBuffer, val frames: Long, val channels: Int, val sampleRate: Int) {
    val durationSec: Double get() = frames.toDouble() / sampleRate
}

class Slot {
    @Volatile var bitmap: Bitmap? = null
    @Volatile var version = 0
    fun set(b: Bitmap?) { bitmap = b; version++ }
}

/** Global app state shared between the Compose UI (main thread), the GL thread and the exporter. */
object Store {
    // Parameters: `ui` drives Compose, `arr` is the lock-free snapshot read by GL threads.
    val ui = mutableStateListOf<Float>().apply { addAll(PDEFS.map { it.def }) }
    @Volatile var arr: FloatArray = FloatArray(PDEFS.size) { PDEFS[it].def }

    fun set(id: Int, v: Float) {
        ui[id] = v
        val a = arr.clone(); a[id] = v; arr = a
    }
    fun get(id: Int): Float = ui[id]
    fun setAll(values: FloatArray) {
        val a = FloatArray(PDEFS.size) { PDEFS[it].def }
        for (i in 0 until minOf(values.size, a.size)) a[i] = values[i]
        for (i in a.indices) ui[i] = a[i]
        arr = a
    }
    fun snapshot(): FloatArray = arr.clone()

    val seekFlag = AtomicBoolean(false)
    val slots = arrayOf(Slot(), Slot(), Slot())   // 0 background, 1 logo, 2 text

    @Volatile var audio: AudioData? = null
    @Volatile var audioVersion = 0
    var hasAudio by mutableStateOf(false)
    var songName by mutableStateOf("No song loaded")
    var aspect by mutableFloatStateOf(16f / 9f)
    var aspectIndex by mutableStateOf(0)
    var textStr by mutableStateOf("xViz")
    var hasBg by mutableStateOf(false)
    var hasLogo by mutableStateOf(false)

    fun setAudio(a: AudioData?, name: String) {
        audio = a; audioVersion++
        hasAudio = a != null; songName = name
    }
}
