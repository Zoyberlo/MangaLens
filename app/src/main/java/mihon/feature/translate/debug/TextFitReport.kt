package mihon.feature.translate.debug

import logcat.LogPriority
import mihon.feature.translate.LineBreaks
import mihon.feature.translate.Masks
import mihon.feature.translate.PlannedBlock
import mihon.feature.translate.WrittenText
import tachiyomi.core.common.util.system.logcat
import kotlin.math.roundToInt

/**
 * Debug builds: how the translations on a page fit, as one log line `Text fit:`
 * once the page has settled. For each block the height of its capitals against
 * the original's (1.0: as large), the size in sp, and what is wrong with it:
 * `cut`, a word broken without a hyphen; `out`, text past its own box or bubble;
 * `covered`, another block over its text; `none`, no text at all. Not wrong:
 * `broken`, a word broken with one; `ground`, written without a box; `across`,
 * in its bubble where the original's letters were, over what is drawn there. `under`,
 * beneath the blocks that take all of its place. `processes/verify.md` says how to run it
 * over the regression set.
 */
class TextFitReport {

    /**
     * A translation as drawn, over lettering [lettering] pixels tall.
     * [mayWrite]: whether a point of the page is plain or smooth ground of its own.
     */
    class Block(
        val text: String,
        val place: PlannedBlock,
        val written: WrittenText,
        val lettering: Float,
        val mayWrite: (x: Float, y: Float) -> Boolean,
    ) {
        /** Whether it paints over the point ([x], [y]) of the page. */
        fun covers(x: Float, y: Float): Boolean {
            if (!written.onGround) return Masks.insideAt(place.frame.border, y).any { x in it }
            val (left, top, right, bottom) = written.textBounds ?: return false
            val (inX, inY) = written.frame.toFrame(x, y)
            return inX in left..right && inY in top..bottom
        }
    }

    private var nanos = 0L

    /** Adds to the time the page's layout took. */
    fun took(nanos: Long) {
        this.nanos += nanos
    }

    /** [blocks] in the order they are drawn. */
    fun log(blocks: List<Block>, density: Float) {
        if (blocks.isEmpty()) return
        val ratios = blocks.map { (it.written.fitted?.size ?: 0f) * CAPITALS / it.lettering.coerceAtLeast(1f) }
        val report = blocks.mapIndexed { index, block ->
            // What has no box is not seen under one either, and its text may hide another's
            val above = blocks.filterIndexed { other, it ->
                other > index || (other < index && (block.written.onGround || it.written.onGround))
            }
            val sp = ((block.written.fitted?.size ?: 0f) / density * 10).roundToInt() / 10f
            "${rounded(ratios[index])}|$sp|${flags(block, above).joinToString(",")}|" +
                block.text.replace('\n', ' ').take(TEXT_SHOWN)
        }
        logcat(LogPriority.DEBUG) {
            "Text fit: ${blocks.size} blocks, median ${rounded(ratios.sorted()[blocks.size / 2])}, " +
                "laid out in ${nanos / 1_000_000} ms ;; ${report.joinToString(" ;; ")}"
        }
        nanos = 0
    }

    private fun rounded(ratio: Float) = (ratio * 100).roundToInt() / 100f

    /** Checked on what is drawn, not on what the layout was told. */
    private fun flags(block: Block, above: List<Block>): List<String> {
        val fitted = block.written.fitted ?: return listOf("none")
        val breaks = LineBreaks.of(block.text)
        val letters = fitted.lines.flatMap { line ->
            val middle = line.top + fitted.lineHeight / 2
            val half = fitted.size * CAPITALS / 2
            listOf(middle - half, middle, middle + half).flatMap { y ->
                (0..STEPS).map { x ->
                    block.written.frame.toPage(line.centre + (x / STEPS.toFloat() - 0.5f) * line.width, y)
                }
            }
        }
        return listOfNotNull(
            "cut".takeIf {
                fitted.lines.dropLast(1).any { line ->
                    !line.broken && breaks.none { it >= line.end && block.text.substring(line.end, it).isBlank() }
                }
            },
            "broken".takeIf { fitted.broken > 0 },
            "narrow".takeIf { fitted.narrow < 1f },
            "ground".takeIf { block.written.onGround },
            "across".takeIf { block.written.overDrawings },
            "under".takeIf { block.written.isHidden },
            "out".takeIf {
                letters.any { (x, y) -> if (block.written.onGround) !block.mayWrite(x, y) else !block.covers(x, y) }
            },
            "covered".takeIf { letters.any { (x, y) -> above.any { it.covers(x, y) } } },
        )
    }

    private companion object {
        const val TEXT_SHOWN = 24

        /** The height of Roboto's capitals, in text sizes. */
        const val CAPITALS = 0.711f
        const val STEPS = 12
    }
}
