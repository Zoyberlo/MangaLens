package mihon.feature.translate.webgpu

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/*
 * Where the WebGPU reader draws a page on its surface, in plain numbers so it is
 * JVM-tested. The formulas and where each one comes from are in
 * `.agent/specs/webgpu-translation.md` → "Coordinates"; a webgpuviewer upgrade
 * re-checks them there before anything here changes.
 */

/** A rectangle in surface pixels. */
internal data class SurfaceBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {

    val width: Float get() = right - left
    val height: Float get() = bottom - top

    /** The overlap with [other], or null when they do not overlap. */
    fun intersect(other: SurfaceBox): SurfaceBox? {
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        return if (l < r && t < b) SurfaceBox(l, t, r, b) else null
    }

    fun offset(dx: Float, dy: Float) = SurfaceBox(left + dx, top + dy, right + dx, bottom + dy)

    override fun toString() = "[%.0f,%.0f][%.0f,%.0f]".format(left, top, right, bottom)
}

/** A rectangle in image pixels, right and bottom exclusive, like `android.graphics.Rect`. */
internal data class ImageBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    override fun toString() = "[$left,$top][$right,$bottom]"
}

/**
 * The part of an image a page shows, in image pixels: its crop, or the whole
 * image when nothing is cropped ([cropLeft] and [cropTop] are then 0).
 */
internal data class ShownImage(val width: Int, val height: Int, val cropLeft: Int = 0, val cropTop: Int = 0)

/**
 * How one page's image maps onto the surface: [shown]'s top-left corner lands
 * at ([left], [top]), at [scale] surface pixels per image pixel.
 */
internal data class PageMapping(val left: Float, val top: Float, val scale: Float, val shown: ShownImage) {

    /** The page on the surface. */
    val bounds: SurfaceBox
        get() = SurfaceBox(left, top, left + scale * shown.width, top + scale * shown.height)

    fun toSurfaceX(imageX: Float) = left + scale * (imageX - shown.cropLeft)
    fun toSurfaceY(imageY: Float) = top + scale * (imageY - shown.cropTop)
    fun toImageX(surfaceX: Float) = shown.cropLeft + (surfaceX - left) / scale
    fun toImageY(surfaceY: Float) = shown.cropTop + (surfaceY - top) / scale

    /**
     * The part of [selection] on this page, in image pixels, or null when that
     * part is under [minSize] surface pixels in either direction: a sliver of a
     * neighbouring page is not something the user meant to translate.
     */
    fun imageRegion(selection: SurfaceBox, minSize: Float): ImageBox? {
        val onPage = selection.intersect(bounds) ?: return null
        if (onPage.width < minSize || onPage.height < minSize) return null
        val right = shown.cropLeft + shown.width
        val bottom = shown.cropTop + shown.height
        return ImageBox(
            floor(toImageX(onPage.left)).toInt().coerceIn(shown.cropLeft, right),
            floor(toImageY(onPage.top)).toInt().coerceIn(shown.cropTop, bottom),
            ceil(toImageX(onPage.right)).toInt().coerceIn(shown.cropLeft, right),
            ceil(toImageY(onPage.bottom)).toInt().coerceIn(shown.cropTop, bottom),
        )
    }
}

/** One page of the continuous strip, from page 0 downwards. */
internal class StripSlot<T>(
    val item: T,
    /** The library's `getPageSlotHeight`: the page plus the gap below it, in strip units. */
    val slotHeight: Float,
    /** The library's `getPageHeight`, in strip units. */
    val pageHeight: Float,
    /** Null for what is not a translatable page (transition, loading): it still takes its slot. */
    val shown: ShownImage?,
)

internal object WebGpuGeometry {

    /**
     * Paged, one page: the page's own [scale], [x] and [y] (`ImagePage`), on a
     * [surfaceWidth] × [surfaceHeight] surface. Equals the library's
     * `pagePlacement`.
     */
    fun single(
        surfaceWidth: Int,
        surfaceHeight: Int,
        scale: Float,
        x: Float,
        y: Float,
        shown: ShownImage,
        rendererOffsetX: Float = 0f,
        rendererOffsetY: Float = 0f,
    ): PageMapping {
        val left = surfaceWidth / 2f + scale * (surfaceWidth * (x + rendererOffsetX) - shown.width / 2f)
        val top = surfaceHeight / 2f + scale * (surfaceHeight * (y + rendererOffsetY) - shown.height / 2f)
        return PageMapping(left, top, scale, shown)
    }

    /**
     * One side of a two-page spread. [scale], [x] and [y] are the spread's;
     * [tallestHeight] is the taller side's height, which a shorter side is
     * scaled up to. The left side ends at the seam, the right one starts there.
     */
    fun spreadSide(
        surfaceWidth: Int,
        surfaceHeight: Int,
        scale: Float,
        x: Float,
        y: Float,
        shown: ShownImage,
        isLeft: Boolean,
        tallestHeight: Int,
        rendererOffsetX: Float = 0f,
        rendererOffsetY: Float = 0f,
    ): PageMapping {
        val sideScale = if (shown.height > 0 && tallestHeight > shown.height) {
            tallestHeight.toFloat() / shown.height
        } else {
            1f
        }
        val s = scale * sideScale
        val seamX = surfaceWidth / 2f + scale * surfaceWidth * (x + rendererOffsetX)
        val centreY = surfaceHeight / 2f + scale * surfaceHeight * (y + rendererOffsetY)
        val left = if (isLeft) seamX - s * shown.width else seamX
        return PageMapping(left, centreY - s * shown.height / 2f, s, shown)
    }

    /**
     * The continuous strip: walks [slots] from page 0 down, and stops at the
     * first page whose top is below the surface, before asking for it — the
     * caller's walk creates pages, so it must not run past what is drawn.
     * [scale], [offsetX] and [scrollY] are the continuous state's.
     *
     * A page whose height disagrees with its width-fitted image by more than a
     * pixel is left out and reported to [onMismatch]: the library has changed
     * how it lays out a page, and a mapping built on the old rule would read
     * the wrong place.
     */
    fun <T> strip(
        surfaceWidth: Int,
        surfaceHeight: Int,
        scale: Float,
        offsetX: Float,
        scrollY: Float,
        slots: Iterator<StripSlot<T>>,
        rendererOffsetX: Float = 0f,
        rendererOffsetY: Float = 0f,
        maxPages: Int = MAX_STRIP_PAGES,
        onMismatch: (T) -> Unit = {},
    ): List<Pair<T, PageMapping>> {
        val left = surfaceWidth / 2f + scale * surfaceWidth * (offsetX + rendererOffsetX) - scale * surfaceWidth / 2f
        val placed = mutableListOf<Pair<T, PageMapping>>()
        var docTop = 0f
        for (n in 0 until maxPages) {
            val top = scale * (docTop - scrollY) + scale * rendererOffsetY * surfaceHeight
            if (top >= surfaceHeight || !slots.hasNext()) break
            val slot = slots.next()
            val shown = slot.shown
            if (shown != null && shown.width > 0 && shown.height > 0) {
                val fit = surfaceWidth.toFloat() / shown.width
                if (abs(slot.pageHeight - shown.height * fit) > 1f) {
                    onMismatch(slot.item)
                } else {
                    placed += slot.item to PageMapping(left, top, scale * fit, shown)
                }
            }
            docTop += slot.slotHeight
        }
        return placed
    }

    /** As far as the strip walk goes; the reader never shows this many pages at once. */
    const val MAX_STRIP_PAGES = 24
}
