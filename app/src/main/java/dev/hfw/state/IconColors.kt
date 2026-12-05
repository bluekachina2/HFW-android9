package dev.hfw.state

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/**
 * The launcher icon colours travel through the normal icon pipeline as a 3x1 PNG: pixel 0 = background, 1 = outline,
 * 2 = fill. It is a real PNG so the provider, backups and size limits treat it like any other icon.
 */
object IconColors {
    fun encode(bg: Int, outline: Int, fill: Int): ByteArray? = try {
        val bmp = Bitmap.createBitmap(intArrayOf(bg, outline, fill), 3, 1, Bitmap.Config.ARGB_8888)
        ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    } catch (_: Throwable) {
        null
    }

    /** [bg, outline, fill] as ARGB, or null when [png] is not such a triple. */
    fun decode(png: ByteArray): IntArray? = try {
        val b = BitmapFactory.decodeByteArray(png, 0, png.size)
        if (b == null) null
        else if (b.width != 3 || b.height != 1) { b.recycle(); null }
        else intArrayOf(b.getPixel(0, 0), b.getPixel(1, 0), b.getPixel(2, 0)).also { b.recycle() }
    } catch (_: Throwable) {
        null
    }
}
