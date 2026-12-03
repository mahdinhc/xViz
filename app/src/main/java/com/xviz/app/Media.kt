package com.xviz.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import kotlin.math.max

object Media {
    fun loadBitmap(ctx: Context, uri: Uri, maxDim: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (max(o.outWidth, o.outHeight) / s > maxDim) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        return ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
    }

    /** White text on transparent; colour is applied by the shader. */
    fun renderText(text: String): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); textSize = 110f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val lines = text.ifBlank { " " }.split("\n")
        val fm = paint.fontMetrics
        val lh = fm.descent - fm.ascent
        val pad = 24
        val w = (lines.maxOf { paint.measureText(it) } + pad * 2).toInt().coerceAtLeast(8)
        val h = (lh * lines.size + pad * 2).toInt().coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        lines.forEachIndexed { i, l ->
            val x = (w - paint.measureText(l)) / 2f
            c.drawText(l, x, pad - fm.ascent + i * lh, paint)
        }
        return bmp
    }

    /** Copies the finished MP4 into the public Movies folder. Returns a human readable location. */
    fun publishVideo(ctx: Context, file: File, name: String): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/xViz")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)!!
            ctx.contentResolver.openOutputStream(uri)!!.use { os -> file.inputStream().use { it.copyTo(os) } }
            file.delete()
            return "Movies/xViz/$name.mp4"
        }
        val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "xViz").apply { mkdirs() }
        val dst = File(dir, "$name.mp4")
        file.copyTo(dst, overwrite = true); file.delete()
        return dst.absolutePath
    }
}
