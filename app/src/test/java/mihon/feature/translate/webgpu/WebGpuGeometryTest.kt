package mihon.feature.translate.webgpu

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * The WebGPU reader draws every page into one surface, so the only record of
 * where a page is is this arithmetic. A wrong term here reads the wrong part of
 * the page, and nothing on screen shows it: the panel just has the wrong text.
 * The expected numbers are worked by hand from the formulas in
 * `.agent/specs/webgpu-translation.md` → "Coordinates".
 */
@Execution(ExecutionMode.CONCURRENT)
class WebGpuGeometryTest {

    private val anywhere = SurfaceBox(-1e6f, -1e6f, 1e6f, 1e6f)

    @Nested
    inner class Single {

        @Test
        fun `a page that fills the surface at scale 1 maps one to one`() {
            val page = WebGpuGeometry.single(1000, 2000, 1f, 0f, 0f, ShownImage(1000, 2000))
            page.bounds shouldBe SurfaceBox(0f, 0f, 1000f, 2000f)
            page.toImageX(250f) shouldBe 250f
            page.toImageY(1500f) shouldBe 1500f
        }

        @Test
        fun `a page at half scale sits centred`() {
            val page = WebGpuGeometry.single(1000, 2000, 0.5f, 0f, 0f, ShownImage(1000, 2000))
            page.bounds shouldBe SurfaceBox(250f, 500f, 750f, 1500f)
            page.toImageX(250f) shouldBe 0f
            page.toImageY(1500f) shouldBe 2000f
        }

        @Test
        fun `panning moves the page by a share of the surface, times the scale`() {
            // x = 0.1 of the surface width, at scale 2: 2 * 100 px further right
            val page = WebGpuGeometry.single(1000, 2000, 2f, 0.1f, 0f, ShownImage(1000, 2000))
            page.left shouldBe 500f + 2f * (100f - 500f)
            page.toImageX(500f) shouldBe 400f
        }

        @Test
        fun `a cropped page keeps image pixels, offset by the crop`() {
            val page = WebGpuGeometry.single(1000, 2000, 1f, 0f, 0f, ShownImage(800, 1800, 100, 100))
            page.bounds shouldBe SurfaceBox(100f, 100f, 900f, 1900f)
            page.toImageX(100f) shouldBe 100f
            page.imageRegion(anywhere, 0f) shouldBe ImageBox(100, 100, 900, 1900)
        }

        @Test
        fun `the renderer offsets add to the page position`() {
            val plain = WebGpuGeometry.single(1000, 2000, 1f, 0.05f, 0f, ShownImage(1000, 2000))
            val offset = WebGpuGeometry.single(1000, 2000, 1f, 0f, 0f, ShownImage(1000, 2000), rendererOffsetX = 0.05f)
            offset shouldBe plain
        }
    }

    @Nested
    inner class Spread {

        // A 2000 x 1000 surface at scale 0.5: the left side is 1000 x 2000, the
        // right one 1000 x 1000 and so scaled up to the left side's height
        private fun side(shown: ShownImage, isLeft: Boolean) =
            WebGpuGeometry.spreadSide(2000, 1000, 0.5f, 0f, 0f, shown, isLeft, tallestHeight = 2000)

        private val left = side(ShownImage(1000, 2000), isLeft = true)
        private val right = side(ShownImage(1000, 1000), isLeft = false)

        @Test
        fun `the sides meet at the seam`() {
            left.bounds shouldBe SurfaceBox(500f, 0f, 1000f, 1000f)
            right.bounds shouldBe SurfaceBox(1000f, 0f, 2000f, 1000f)
        }

        @Test
        fun `the shorter side is scaled up to the taller one`() {
            left.scale shouldBe 0.5f
            right.scale shouldBe 1f
        }

        @Test
        fun `a selection across the seam reaches both sides`() {
            val selection = SurfaceBox(900f, 100f, 1100f, 200f)
            left.imageRegion(selection, 0f) shouldBe ImageBox(800, 200, 1000, 400)
            right.imageRegion(selection, 0f) shouldBe ImageBox(0, 100, 100, 200)
        }

        @Test
        fun `panning moves the seam`() {
            val panned = WebGpuGeometry.spreadSide(2000, 1000, 1f, 0.1f, 0f, ShownImage(1000, 1000), false, 1000)
            panned.left shouldBe 1000f + 200f
        }
    }

    @Nested
    inner class Strip {

        // A 1000 x 2000 surface; a gap of 50 below each page.
        //  page 0: 1000 x 1500, uncropped
        //  page 1: 1200 x 1000, crop borders on, the crop 1000 x 1000 at (100, 0)
        //  page 2: a chapter transition, 500 tall
        //  page 3: never reached
        private fun slots() = Counting(
            listOf(
                StripSlot("p0", 1550f, 1500f, ShownImage(1000, 1500)),
                StripSlot("p1", 1050f, 1000f, ShownImage(1000, 1000, 100, 0)),
                StripSlot("transition", 500f, 500f, null),
                StripSlot("p3", 1050f, 1000f, ShownImage(1000, 1000)),
            ),
        )

        @Test
        fun `pages stack down from the scroll position, gap included`() {
            val walk = slots()
            val placed = WebGpuGeometry.strip(1000, 2000, 1f, 0f, 1000f, walk)
            placed.map { it.first } shouldBe listOf("p0", "p1")
            placed[0].second.bounds shouldBe SurfaceBox(0f, -1000f, 1000f, 500f)
            placed[1].second.bounds shouldBe SurfaceBox(0f, 550f, 1000f, 1550f)
            // The transition is walked past; page 3 would start at
            // 1550 + 1050 + 500 - 1000 = 2100, below the surface, so it is never asked for
            walk.taken shouldBe 3
        }

        @Test
        fun `a selection across the seam reaches both pages, and not the gap`() {
            val placed = WebGpuGeometry.strip(1000, 2000, 1f, 0f, 1000f, slots())
            val selection = SurfaceBox(0f, 400f, 1000f, 700f)
            placed[0].second.imageRegion(selection, 0f) shouldBe ImageBox(0, 1400, 1000, 1500)
            placed[1].second.imageRegion(selection, 0f) shouldBe ImageBox(100, 0, 1100, 150)
            val inTheGap = SurfaceBox(0f, 510f, 1000f, 540f)
            placed.map { it.second.imageRegion(inTheGap, 0f) } shouldBe listOf(null, null)
        }

        @Test
        fun `zoom scales about the scroll position and pans by offsetX`() {
            // Scale 2, panned to the left edge: offsetX = (2 - 1) / (2 * 2)
            val placed = WebGpuGeometry.strip(1000, 2000, 2f, 0.25f, 1000f, slots())
            val page0 = placed[0].second
            page0.left shouldBe 0f
            page0.top shouldBe -2000f
            page0.scale shouldBe 2f
            page0.toImageX(500f) shouldBe 250f
        }

        @Test
        fun `a page whose height disagrees with its width is left out`() {
            val mismatched = mutableListOf<String>()
            val placed = WebGpuGeometry.strip(
                1000,
                2000,
                1f,
                0f,
                0f,
                listOf(StripSlot("odd", 1300f, 1300f, ShownImage(1000, 1500))).iterator(),
                onMismatch = { mismatched += it },
            )
            placed shouldHaveSize 0
            mismatched shouldBe listOf("odd")
        }

        @Test
        fun `the walk stops at the page limit`() {
            val many = List(100) { StripSlot(it, 1f, 1f, ShownImage(1000, 1)) }
            WebGpuGeometry.strip(1000, 2000, 1f, 0f, 0f, many.iterator(), maxPages = 24) shouldHaveSize 24
        }
    }

    @Nested
    inner class Regions {

        private val page = WebGpuGeometry.single(1000, 2000, 1f, 0f, 0f, ShownImage(1000, 2000))

        @Test
        fun `a sliver under the minimum size is ignored`() {
            page.imageRegion(SurfaceBox(0f, 1990f, 1000f, 2100f), minSize = 24f) shouldBe null
            page.imageRegion(SurfaceBox(0f, 1970f, 1000f, 2100f), minSize = 24f) shouldBe ImageBox(0, 1970, 1000, 2000)
        }

        @Test
        fun `a selection off the page gives nothing`() {
            page.imageRegion(SurfaceBox(1100f, 0f, 1200f, 100f), 0f) shouldBe null
        }

        @Test
        fun `image to surface and back is the identity`() {
            val mappings = listOf(
                WebGpuGeometry.single(1080, 2340, 0.73f, 0.12f, -0.31f, ShownImage(1400, 2000, 37, 51), 0.01f, 0.02f),
                WebGpuGeometry.spreadSide(2340, 1080, 1.7f, -0.2f, 0.05f, ShownImage(900, 1300, 0, 0), true, 1500),
                WebGpuGeometry.spreadSide(2340, 1080, 1.7f, -0.2f, 0.05f, ShownImage(900, 1500, 0, 0), false, 1500),
            )
            for (mapping in mappings) {
                for ((x, y) in listOf(0f to 0f, 37f to 51f, 700.5f to 1234.25f, 1437f to 2051f)) {
                    mapping.toImageX(mapping.toSurfaceX(x)) shouldBe (x plusOrMinus 0.01f)
                    mapping.toImageY(mapping.toSurfaceY(y)) shouldBe (y plusOrMinus 0.01f)
                }
            }
        }
    }
}

/** Counts how far a walk asked, to prove it stops before what is not drawn. */
private class Counting<T>(items: List<T>) : Iterator<T> {
    private val inner = items.iterator()
    var taken = 0
    override fun hasNext() = inner.hasNext()
    override fun next(): T = inner.next().also { taken++ }
}
