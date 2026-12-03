package com.xviz.app

import java.nio.ByteBuffer

object Native {
    init { System.loadLibrary("xviz") }
    @JvmStatic external fun create(): Long
    @JvmStatic external fun destroy(h: Long)
    @JvmStatic external fun initGL(h: Long)
    @JvmStatic external fun resize(h: Long, w: Int, height: Int)
    @JvmStatic external fun setPcm(h: Long, buf: ByteBuffer?, frames: Long, channels: Int, sampleRate: Int)
    @JvmStatic external fun setParams(h: Long, params: FloatArray)
    @JvmStatic external fun setTexture(h: Long, slot: Int, texId: Int, w: Int, height: Int)
    @JvmStatic external fun render(h: Long, timeSec: Double, reset: Boolean)
}
