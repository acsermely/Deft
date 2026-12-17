package app.barebone.bridge

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * A notification picture is app-supplied input: a small compressed PNG can claim tens of thousands of pixels a side
 * and decode to gigabytes. Every decode here reads the header first ([BitmapFactory.Options.inJustDecodeBounds]),
 * refuses absurd sizes, and samples down so the bitmap in memory stays near [MAX_PX] a side. Same approach as the
 * website icons in `registry/SiteIcon` (that module is not a dependency of this one, so the logic is repeated here).
 */
object NotificationImage {
    /** The largest side a notification picture is decoded to, in pixels. */
    const val MAX_PX = 1024

    /** Sides and pixel count above these are refused without decoding. */
    const val MAX_SIDE = 16_384
    const val MAX_PIXELS = 8192L * 8192

    /** True when a header of [width] x [height] may be decoded at all. */
    fun acceptable(width: Int, height: Int): Boolean =
        width in 1..MAX_SIDE && height in 1..MAX_SIDE && width.toLong() * height <= MAX_PIXELS

    /** The largest power of two that keeps the longer side at or below [max] (BitmapFactory's inSampleSize). */
    fun sampleSize(width: Int, height: Int, max: Int = MAX_PX): Int {
        var sample = 1
        while (width / sample > max || height / sample > max) sample *= 2
        return sample
    }

    /** Decodes [bytes] bounded as above, or null when they are no image or too large. */
    fun decode(bytes: ByteArray): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (!acceptable(bounds.outWidth, bounds.outHeight)) return@runCatching null
        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) },
        )
    }.getOrNull()
}
