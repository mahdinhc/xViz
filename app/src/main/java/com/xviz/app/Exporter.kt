package com.xviz.app

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import java.io.File
import kotlin.math.ceil
import kotlin.math.min

/**
 * Offline export: every frame is rendered by the native engine straight into a MediaCodec
 * input surface (hardware H.264), audio is re-encoded to AAC, both muxed into an MP4.
 */
object Exporter {
    private class Sample(val data: ByteArray, val flags: Int, val pts: Long)

    fun export(
        audio: AudioData, params: FloatArray, w: Int, h: Int, fps: Int, bitrate: Int,
        out: File, onProgress: (Float) -> Unit, cancelled: () -> Boolean
    ): Boolean {
        val ch = audio.channels.coerceIn(1, 2)
        val aSamples = ArrayList<Sample>()
        var aFmt: MediaFormat? = null

        // ---------------- 1. audio -> AAC (kept in memory)
        run {
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, audio.sampleRate, ch)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            f.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
            val ac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            ac.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            ac.start()
            val frameBytes = 2 * audio.channels
            // If source has >2 channels we cannot feed it directly; limit to what the codec was configured for.
            val total = audio.frames * frameBytes
            var pos = 0L
            var inDone = false
            var outDone = false
            val info = MediaCodec.BufferInfo()
            try {
                while (!outDone) {
                    if (cancelled()) { ac.stop(); ac.release(); return false }
                    if (!inDone) {
                        val i = ac.dequeueInputBuffer(5_000)
                        if (i >= 0) {
                            val ib = ac.getInputBuffer(i)!!
                            ib.clear()
                            var n = min(ib.remaining().toLong(), total - pos).toInt()
                            n = (n / frameBytes) * frameBytes
                            if (n <= 0) {
                                ac.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inDone = true
                            } else {
                                val s = audio.pcm.duplicate()
                                s.position(pos.toInt()); s.limit(pos.toInt() + n)
                                ib.put(s)
                                val pts = (pos / frameBytes) * 1_000_000L / audio.sampleRate
                                ac.queueInputBuffer(i, 0, n, pts, 0)
                                pos += n
                                onProgress(0.1f * (pos.toFloat() / total))
                            }
                        }
                    }
                    val o = ac.dequeueOutputBuffer(info, 5_000)
                    if (o >= 0) {
                        val ob = ac.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                            val b = ByteArray(info.size)
                            ob.position(info.offset); ob.limit(info.offset + info.size); ob.get(b)
                            aSamples.add(Sample(b, info.flags, info.presentationTimeUs))
                        }
                        ac.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        aFmt = ac.outputFormat
                    }
                }
            } finally {
                try { ac.stop() } catch (_: Exception) {}
                ac.release()
            }
        }

        // ---------------- 2. video encoder + EGL on its input surface
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
        vf.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        vf.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        vf.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        vf.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        val vc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        vc.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = vc.createInputSurface()
        vc.start()

        var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
        var surf: EGLSurface = EGL14.EGL_NO_SURFACE
        var muxer: MediaMuxer? = null
        var muxStarted = false
        var vTrack = -1
        var engine = 0L
        var ok = false
        val info = MediaCodec.BufferInfo()

        fun startMux(vFmt: MediaFormat) {
            val m = muxer!!
            vTrack = m.addTrack(vFmt)
            val aTrack = m.addTrack(aFmt!!)
            m.start(); muxStarted = true
            val bi = MediaCodec.BufferInfo()
            for (s in aSamples) {
                bi.set(0, s.data.size, s.pts, s.flags)
                m.writeSampleData(aTrack, java.nio.ByteBuffer.wrap(s.data), bi)
            }
        }
        fun drain(eos: Boolean) {
            if (eos) vc.signalEndOfInputStream()
            while (true) {
                val o = vc.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) { if (!eos) break }
                else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) startMux(vc.outputFormat)
                else if (o >= 0) {
                    val ob = vc.getOutputBuffer(o)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxStarted) {
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        muxer!!.writeSampleData(vTrack, ob, info)
                    }
                    vc.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }

        try {
            if (out.exists()) out.delete()
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val ver = IntArray(2)
            EGL14.eglInitialize(dpy, ver, 0, ver, 1)
            val cfgAttr = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE
            )
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            EGL14.eglChooseConfig(dpy, cfgAttr, 0, cfgs, 0, 1, num, 0)
            ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            surf = EGL14.eglCreateWindowSurface(dpy, cfgs[0], inputSurface, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(dpy, surf, surf, ctx)

            engine = Native.create()
            Native.initGL(engine)
            Native.resize(engine, w, h)
            Native.setPcm(engine, audio.pcm, audio.frames, audio.channels, audio.sampleRate)
            Native.setParams(engine, params)
            val tex = TextureSync()
            tex.sync(engine)

            val totalFrames = ceil(audio.durationSec * fps).toInt().coerceAtLeast(1)
            for (i in 0 until totalFrames) {
                if (cancelled()) return false
                val t = i.toDouble() / fps
                Native.render(engine, t, i == 0)
                EGLExt.eglPresentationTimeANDROID(dpy, surf, (t * 1e9).toLong())
                EGL14.eglSwapBuffers(dpy, surf)
                drain(false)
                if (i % 5 == 0) onProgress(0.1f + 0.9f * i / totalFrames)
            }
            drain(true)
            onProgress(1f)
            ok = true
        } finally {
            try { vc.stop() } catch (_: Exception) {}
            vc.release()
            inputSurface.release()
            try { if (muxStarted) muxer?.stop() } catch (_: Exception) { ok = false }
            try { muxer?.release() } catch (_: Exception) {}
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
                EGL14.eglTerminate(dpy)
            }
            if (engine != 0L) Native.destroy(engine)
            if (!ok) out.delete()
        }
        return ok
    }
}
