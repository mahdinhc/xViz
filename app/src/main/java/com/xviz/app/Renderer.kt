package com.xviz.app

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Uploads Store bitmaps into the *current* GL context and tells the engine about them. */
class TextureSync {
    private val ids = IntArray(3)
    private val ver = intArrayOf(-1, -1, -1)
    fun reset() { ids.fill(0); ver.fill(-1) }
    fun sync(h: Long) {
        for (s in 0..2) {
            val slot = Store.slots[s]
            if (slot.version == ver[s]) continue
            ver[s] = slot.version
            val bmp = slot.bitmap
            if (bmp == null || bmp.isRecycled) { Native.setTexture(h, s, 0, 0, 0); continue }
            if (ids[s] == 0) { val t = IntArray(1); GLES30.glGenTextures(1, t, 0); ids[s] = t[0] }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[s])
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            Native.setTexture(h, s, ids[s], bmp.width, bmp.height)
        }
    }
}

class PreviewRenderer(private val clock: () -> Double) : GLSurfaceView.Renderer {
    private var h = 0L
    private val tex = TextureSync()
    private var audioVer = -1

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        if (h != 0L) Native.destroy(h)
        h = Native.create()
        Native.initGL(h)
        tex.reset()
        audioVer = -1
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        Native.resize(h, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (audioVer != Store.audioVersion) {
            audioVer = Store.audioVersion
            val a = Store.audio
            if (a == null) Native.setPcm(h, null, 0, 1, 44100) else Native.setPcm(h, a.pcm, a.frames, a.channels, a.sampleRate)
        }
        tex.sync(h)
        Native.setParams(h, Store.arr)
        Native.render(h, clock(), Store.seekFlag.getAndSet(false))
    }
}
