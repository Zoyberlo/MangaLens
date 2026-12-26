package mihon.feature.translate

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Rect
import com.davemorrissey.labs.subscaleview.decoder.Decoder
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.Closeable
import ca.mpreg.imagedecoder.ImageDecoder as NativeImageDecoder

/**
 * The pixels OCR reads, in the space the page is shown in. [PageTranslator]
 * takes regions of it in full-image pixels; which decoder supplies them is the
 * caller's choice, because each reader decodes its pages differently and the
 * region must land on the same pixels the user saw.
 */
interface PageImage : Closeable {

    /** Full-image width in pixels; 0 or less when the image cannot be read. */
    val width: Int

    /** Full-image height in pixels; 0 or less when the image cannot be read. */
    val height: Int

    /**
     * Decodes [region], which lies inside the image, as a new ARGB_8888 bitmap
     * the caller recycles. Null when the decoder produced nothing. The classic
     * readers' may be asked by several threads at once.
     */
    fun decodeRegion(region: Rect): Bitmap?
}

/**
 * A page of the classic readers, [bytes] as its holder processed them: through the system's decoder, or, in a format
 * that one can't cut a region out of (AVIF and JPEG XL, and which of them depends on the Android version), through
 * the app's own, which is what the readers show such a page with. Throws when neither can read it.
 */
internal fun pageImageOf(bytes: ByteArray): PageImage {
    val system = BitmapRegionPageImage(bytes)
    if (system.isReadable()) return system
    system.close()
    return GpuDecoderPageImage(bytes)
}

/**
 * The classic readers' decoder: `BitmapFactory` for the size and
 * `BitmapRegionDecoder` for the pixels, both on the raw stored image.
 * One region decoder serves every band of a selection. Asked for by [pageImageOf].
 */
internal class BitmapRegionPageImage(private val bytes: ByteArray) : PageImage {

    private val bounds by lazy {
        BitmapFactory.Options().apply { inJustDecodeBounds = true }
            .also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
    }

    override val width: Int get() = bounds.outWidth
    override val height: Int get() = bounds.outHeight

    private var decoder: BitmapRegionDecoder? = null

    /** Whether the system knows this format, its size and its pixels both: some versions tell only the first. */
    fun isReadable(): Boolean = width > 0 && height > 0 && try {
        decoderForAll().width > 0
    } catch (e: Exception) {
        logcat(LogPriority.INFO) { "The system can't read regions of this page: $e" }
        false
    }

    override fun decodeRegion(region: Rect): Bitmap? = decoderForAll().decodeRegion(region, BitmapFactory.Options())

    /** One, though two threads may ask for it at once; it lets them in one after the other itself. */
    @Synchronized
    private fun decoderForAll(): BitmapRegionDecoder = decoder ?: newDecoder().also { decoder = it }

    @Suppress("DEPRECATION")
    private fun newDecoder(): BitmapRegionDecoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)

    override fun close() {
        decoder?.recycle()
        decoder = null
    }
}

/**
 * A page of the paged reader with "Crop borders" on: the decoder the reader itself shows it with, so that the
 * same borders are gone. All that is found is in the pixels of what is left, as the view's coordinates are.
 * Several threads may ask it at once: the native decoder under it lets them in one after the other.
 */
class CroppedPageImage(context: Context, bytes: ByteArray) : PageImage {

    private val decoder = Decoder(cropBorders = true)
    private val size = decoder.init(context, bytes::inputStream)

    override val width: Int get() = size.x
    override val height: Int get() = size.y

    override fun decodeRegion(region: Rect): Bitmap? = decoder.decodeRegion(region, 1).asArgb()

    override fun close() = decoder.recycle()
}

/**
 * [page] at half its size: a very large one reads as well so, at a quarter of the
 * pixels (`OcrLayout.shrinkOf`, `decisions.md`). All that is found on it is in
 * these pixels, up to the [PageTranslation], whose size says so to the overlay.
 */
internal class HalfPageImage(private val page: PageImage) : PageImage by page {

    override val width: Int get() = page.width / 2
    override val height: Int get() = page.height / 2

    /** Decoded whole and then averaged, as it was measured; not the decoder's own `inSampleSize`. */
    override fun decodeRegion(region: Rect): Bitmap? {
        val whole = page.decodeRegion(Rect(region.left * 2, region.top * 2, region.right * 2, region.bottom * 2))
            ?: return null
        return try {
            Bitmap.createScaledBitmap(whole, region.width(), region.height(), true)
        } finally {
            whole.recycle()
        }
    }
}

/**
 * The WebGPU reader's decoder (`ca.mpreg.imagedecoder`), so OCR reads exactly
 * the image that reader draws: its size, its orientation, and the formats the
 * system decoder lacks (AVIF, JPEG XL). For those the classic readers use it as
 * well ([pageImageOf]). The whole encoded image is in memory, so the decoder is
 * opened complete.
 */
class GpuDecoderPageImage(bytes: ByteArray) : PageImage {

    private val decoder = NativeImageDecoder.open(bytes.inputStream())

    override val width: Int get() = decoder.width
    override val height: Int get() = decoder.height

    /** Animated pages are not translated, as in the classic readers. */
    val isAnimated: Boolean get() = decoder.isAnimated

    override fun decodeRegion(region: Rect): Bitmap? = decoder.decodeToBitmap(region, 1).asArgb()

    override fun close() {
        decoder.close()
    }
}

/** This, or a copy in its place: an HDR page comes as RGBA_F16, and the recognizers expect 8-bit sRGB. */
private fun Bitmap.asArgb(): Bitmap {
    if (config == Bitmap.Config.ARGB_8888) return this
    return try {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
            .also { Canvas(it).drawBitmap(this, 0f, 0f, null) }
    } finally {
        recycle()
    }
}
