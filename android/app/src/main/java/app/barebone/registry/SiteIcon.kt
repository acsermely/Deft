package app.barebone.registry

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A website's icon is untrusted input: a 1 MB PNG or WebP can claim tens of thousands of pixels a side and decode to
 * gigabytes. Every decode here reads the header first ([BitmapFactory.Options.inJustDecodeBounds]), refuses absurd
 * sizes, and samples down so the bitmap in memory stays near [SIZE]. Icons are stored re-encoded as small PNGs.
 */
object SiteIcon {
    /** Stored and shown size, a side in pixels (the largest launcher icon is 192 px at xxxhdpi). */
    const val SIZE = 192

    /** A header claiming more pixels than this is refused without decoding. */
    const val MAX_PIXELS = 4096L * 4096

    /** True when a header of [width] x [height] may be decoded at all. */
    fun acceptable(width: Int, height: Int): Boolean =
        width in 1..16_384 && height in 1..16_384 && width.toLong() * height <= MAX_PIXELS

    /** The largest power of two that keeps both sides at or above [target] (BitmapFactory's inSampleSize). */
    fun sampleSize(width: Int, height: Int, target: Int = SIZE): Int {
        var sample = 1
        while (width / (sample * 2) >= target && height / (sample * 2) >= target) sample *= 2
        return sample
    }

    /** Decodes [bytes] bounded as above, or null when they are no image or too large. */
    fun decode(bytes: ByteArray): Bitmap? = decodeWith { opts -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }

    /** Decodes a stored icon file bounded as above (files saved by older builds were the site's raw bytes). */
    fun decode(file: File): Bitmap? =
        if (!file.isFile) null else decodeWith { opts -> BitmapFactory.decodeFile(file.path, opts) }

    /** [bytes] as a PNG at most [SIZE] px a side, or null when they are no usable image. */
    fun normalize(bytes: ByteArray): ByteArray? {
        val bitmap = decode(bytes) ?: return null
        val scaled = scaleDown(bitmap)
        return try {
            ByteArrayOutputStream().use { out ->
                if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, out)) null else out.toByteArray()
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

    private fun decodeWith(decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(bounds)
        if (!acceptable(bounds.outWidth, bounds.outHeight)) return@runCatching null
        decode(BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) })
    }.getOrNull()

    private fun scaleDown(bitmap: Bitmap): Bitmap {
        val side = maxOf(bitmap.width, bitmap.height)
        if (side <= SIZE) return bitmap
        val w = (bitmap.width.toLong() * SIZE / side).toInt().coerceAtLeast(1)
        val h = (bitmap.height.toLong() * SIZE / side).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }
}
