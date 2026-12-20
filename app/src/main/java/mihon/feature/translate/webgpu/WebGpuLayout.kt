package mihon.feature.translate.webgpu

import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import ca.mpreg.webgpuviewer.renderer.Image
import ca.mpreg.webgpuviewer.renderer.WebGpuRenderer
import ca.mpreg.webgpuviewer.viewer.ImagePage
import ca.mpreg.webgpuviewer.viewer.ImageViewerContinuousState
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.WebGpuViewer
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.math.abs

/** A page on screen, with where its image is drawn. */
internal class VisiblePage(
    val page: ReaderPage,
    val mapping: PageMapping,
    /** The GPU image's full size: the space [mapping] maps into. */
    val imageWidth: Int,
    val imageHeight: Int,
)

/**
 * What the WebGPU reader shows at one moment: its surface, in the content
 * frame's coordinates, and the pages on it in reading order.
 */
internal class WebGpuLayout(val mode: String, val surface: SurfaceBox, val pages: List<VisiblePage>) {

    sealed interface Capture {
        class Ready(val layout: WebGpuLayout) : Capture

        /** Not readable now (a page turn, a scroll between two reads, no surface yet): try the next frame. */
        class NotYet(val reason: String) : Capture
    }

    companion object {

        /**
         * Reads [viewer] once. Everything here is the library's or Mihon's
         * public state, read from the main thread while the render thread
         * writes it; a read can be a frame stale, which a still selection never
         * notices. See `.agent/specs/webgpu-translation.md` → "Coordinates".
         */
        fun capture(viewer: WebGpuViewer, content: View): Capture {
            val state = viewer.viewerState
            val width = state.width
            val height = state.height
            if (width <= 0 || height <= 0) return Capture.NotYet("the viewer has no size yet")
            val origin = surfaceOrigin(content, width, height)
                ?: return Capture.NotYet("no ${width}x$height surface in the window")
            val surface = SurfaceBox(origin.first, origin.second, origin.first + width, origin.second + height)
            return if (viewer.isContinuous) {
                val strip = state as? ImageViewerContinuousState
                    ?: return Capture.NotYet("a continuous viewer without a continuous state")
                strip(viewer, strip, surface)
            } else {
                paged(viewer, surface)
            }
        }

        /**
         * Where the GPU surface sits in [content]. Mihon pads the viewer by the
         * system bars and the cutout, so the selection, which is drawn over
         * the whole content frame, does not share its origin.
         */
        private fun surfaceOrigin(content: View, width: Int, height: Int): Pair<Float, Float>? {
            val surface = findSurface(content, width, height) ?: return null
            val from = IntArray(2).also(content::getLocationInWindow)
            val at = IntArray(2).also(surface::getLocationInWindow)
            return (at[0] - from[0]).toFloat() to (at[1] - from[1]).toFloat()
        }

        private fun findSurface(view: View, width: Int, height: Int): SurfaceView? {
            if (view is SurfaceView && view.isShown && view.width == width && view.height == height) return view
            if (view !is ViewGroup) return null
            for (i in 0 until view.childCount) {
                findSurface(view.getChildAt(i), width, height)?.let { return it }
            }
            return null
        }

        // region Paged

        private fun paged(viewer: WebGpuViewer, surface: SurfaceBox): Capture {
            val state = viewer.viewerState
            // Mid-turn the page's numbers describe neither page; the library's
            // own overlay hides on the same test
            if (abs(state.pageOffset) >= SETTLED) return Capture.NotYet("a page turn is running")
            val current = viewer.currentPage as? WebGpuViewer.ViewerReaderPage
                ?: return ready("page", surface, emptyList())

            val drawnAnchor = spreadAnchor(viewer, current)
            val spread = drawnAnchor?.spreadPage
            if (drawnAnchor != null && spread != null) {
                return ready("spread", surface, spreadSides(viewer, drawnAnchor, current, spread))
            }

            val drawn = readyImage(current) ?: return ready("page", surface, emptyList())
            val shown = pagedShown(drawn) ?: return ready("page", surface, emptyList())
            val mapping = WebGpuGeometry.single(
                state.width,
                state.height,
                drawn.page.scale,
                drawn.page.x,
                drawn.page.y,
                shown,
                WebGpuRenderer.offsetX,
                WebGpuRenderer.offsetY,
            )
            return ready(
                "page",
                surface,
                listOf(VisiblePage(current.page, mapping, drawn.image.width, drawn.image.height)),
            )
        }

        /**
         * The page whose spread is on screen, or null when one page is shown on
         * its own. Mihon keeps `currentPage` on a spread's anchor; a partner
         * only becomes current after a rotation into dual mode, and is drawn
         * then as its previous page's spread, which is what `prev` reaches.
         */
        private fun spreadAnchor(
            viewer: WebGpuViewer,
            current: WebGpuViewer.ViewerReaderPage,
        ): WebGpuViewer.ViewerReaderPage? {
            if (!viewer.isDualPageMode()) return null
            if (current.spreadPage.holds(current.imagePage)) return current
            val partnerSide = if (viewer.isReversed) {
                WebGpuViewer.SpreadPosition.LEFT
            } else {
                WebGpuViewer.SpreadPosition.RIGHT
            }
            if (current.spreadPosition != partnerSide) return null
            val previous = current.prev as? WebGpuViewer.ViewerReaderPage ?: return null
            return previous.takeIf { it.spreadPage.holds(current.imagePage) }
        }

        private fun ImagePage.ImageSpread?.holds(page: ImagePage) = this != null && (left === page || right === page)

        private fun spreadSides(
            viewer: WebGpuViewer,
            anchor: WebGpuViewer.ViewerReaderPage,
            current: WebGpuViewer.ViewerReaderPage,
            spread: ImagePage.ImageSpread,
        ): List<VisiblePage> {
            val state = viewer.viewerState

            // A shorter side is scaled to the taller one; a loading side counts
            // with its placeholder's height, as the library draws it
            fun drawnHeight(side: ImagePage?) = if (side == null || side is ImagePage.Compose) 0 else side.height
            val tallest = maxOf(drawnHeight(spread.left), drawnHeight(spread.right))

            // Mihon's partner is always the anchor's next page
            val known = listOf(anchor, current)
            fun owner(side: ImagePage): WebGpuViewer.ViewerReaderPage? =
                known.firstOrNull { it.imagePage === side }
                    ?: (anchor.next as? WebGpuViewer.ViewerReaderPage)?.takeIf { it.imagePage === side }

            val sides = listOf(spread.left to true, spread.right to false).mapNotNull { (side, isLeft) ->
                side ?: return@mapNotNull null
                val page = owner(side) ?: return@mapNotNull null
                val drawn = readyImage(page) ?: return@mapNotNull null
                val shown = pagedShown(drawn) ?: return@mapNotNull null
                val mapping = WebGpuGeometry.spreadSide(
                    state.width,
                    state.height,
                    spread.scale,
                    spread.x,
                    spread.y,
                    shown,
                    isLeft,
                    tallest,
                    WebGpuRenderer.offsetX,
                    WebGpuRenderer.offsetY,
                )
                VisiblePage(page.page, mapping, drawn.image.width, drawn.image.height)
            }
            // Reading order: right to left when the reader is
            return if (viewer.isReversed) sides.reversed() else sides
        }

        /**
         * The shown part of a paged image. Mihon crops only "instead of zoom",
         * and then the page is the crop. A page whose size is neither is laid
         * out by a rule this code does not know: skipped, not guessed.
         */
        private fun pagedShown(drawn: Drawn): ShownImage? {
            val page = drawn.page
            val image = drawn.image
            val crop = image.trim?.takeIf { image.crop && !it.isEmpty }
            val width = crop?.width() ?: image.width
            val height = crop?.height() ?: image.height
            if (page.width != width || page.height != height) {
                logcat(LogPriority.WARN) {
                    "WebGPU page is ${page.width}x${page.height}, expected ${width}x$height: layout rule changed?"
                }
                return null
            }
            return ShownImage(width, height, crop?.left ?: 0, crop?.top ?: 0)
        }

        // endregion

        // region Continuous

        private class Candidate(val page: ReaderPage, val drawn: Drawn)

        private fun strip(viewer: WebGpuViewer, state: ImageViewerContinuousState, surface: SurfaceBox): Capture {
            // Mihon moves currentPage under the scroll lock before the library
            // moves scrollY: the same page before and after means one position
            val first = viewer.currentPage ?: return ready("strip", surface, emptyList())
            val scrollY = state.scrollY
            if (viewer.currentPage !== first) return Capture.NotYet("the strip moved on while it was read")

            val cropBorders = state.cropBorders
            // Lazy: the next page is asked for only once the walk needs it, as
            // `next` creates pages and must not run past what is drawn
            val slots = iterator {
                var page: WebGpuViewer.ViewerPage? = first
                while (page != null) {
                    val image = page.imagePage
                    val candidate = (page as? WebGpuViewer.ViewerReaderPage)
                        ?.let { readerPage -> readyImage(readerPage)?.let { Candidate(readerPage.page, it) } }
                    yield(
                        StripSlot(
                            candidate,
                            state.getPageSlotHeight(image),
                            state.getPageHeight(image),
                            candidate?.let { stripShown(it.drawn, cropBorders) },
                        ),
                    )
                    page = page.next
                }
            }
            val placed = WebGpuGeometry.strip(
                state.width,
                state.height,
                state.scale,
                state.offsetX,
                scrollY,
                slots,
                WebGpuRenderer.offsetX,
                WebGpuRenderer.offsetY,
                onMismatch = { candidate ->
                    logcat(LogPriority.WARN) {
                        "WebGPU strip page ${candidate?.page?.index} has a height its width does not explain: " +
                            "layout rule changed? Skipped"
                    }
                },
            )
            val pages = placed.mapNotNull { (candidate, mapping) ->
                candidate?.let { VisiblePage(it.page, mapping, it.drawn.image.width, it.drawn.image.height) }
            }
            return ready("strip", surface, pages)
        }

        /**
         * The shown part of a strip image: the trim when "crop borders" is on.
         * The library ignores the trim of an image that is cropped already,
         * which Mihon never does in the strip.
         */
        private fun stripShown(drawn: Drawn, cropBorders: Boolean): ShownImage {
            val page = drawn.page
            val image = drawn.image
            val trim = image.trim?.takeUnless { it.isEmpty }
            val crop = trim?.takeIf { cropBorders && !image.crop }
            return ShownImage(
                crop?.width() ?: page.width,
                crop?.height() ?: page.height,
                crop?.left ?: 0,
                crop?.top ?: 0,
            )
        }

        // endregion

        /**
         * The page's image when it is a real, fully decoded page; null for
         * Mihon's progress, error and transition pages, a streaming preview, or
         * a placeholder. The formulas assume the image itself is not moved
         * (`Image.x` / `y`, which Mihon never sets): a page that is moved is
         * skipped rather than read in the wrong place.
         */
        private fun readyImage(page: WebGpuViewer.ViewerReaderPage): Drawn? {
            if (!page.isDecoded) return null
            val single = page.imagePage as? ImagePage.ImageSingle ?: return null
            if (single is ImagePage.ImageSpread || single is ImagePage.Compose) return null
            if (!single.isDecoded || single.isPlaceholder) return null
            val image = single.image ?: return null
            if (image.x != 0f || image.y != 0f) {
                logcat(LogPriority.WARN) { "WebGPU page ${page.page.index} has its image moved; skipped" }
                return null
            }
            return Drawn(single, image)
        }

        /** A ready page and the image it draws. */
        private class Drawn(val page: ImagePage.ImageSingle, val image: Image)

        private fun ready(mode: String, surface: SurfaceBox, pages: List<VisiblePage>) =
            Capture.Ready(WebGpuLayout(mode, surface, pages))

        /** The library's own test for "no page turn running" (`ComposePageHost`). */
        private const val SETTLED = 0.002f
    }
}
