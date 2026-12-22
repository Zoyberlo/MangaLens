package mihon.feature.translate.debug

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.text.StaticLayout
import logcat.LogPriority
import mihon.feature.translate.OverlayTextFit
import tachiyomi.core.common.util.system.logcat
import kotlin.math.roundToInt

/**
 * Debug builds: how the translations on a page fit, as one log line `Text fit:`
 * once the page has settled. For each block the height of its capitals against
 * the original's (1.0: as large), and what is wrong with it: `cut`, a word
 * broken in the middle; `out`, text past its own box or bubble; `covered`,
 * another block's box over its text. `processes/verify.md` says how to run it
 * over the regression set.
 */
class TextFitReport {

    private class Fit(val text: String, val ratio: Float, val cut: Boolean, val fill: Region, val lines: List<Rect>)

    private val fits = mutableListOf<Fit>()

    fun clear() = fits.clear()

    /**
     * [layout], drawn through [toView] in the area [fill], over lettering
     * [lettering] view pixels tall. Blocks come in the order they are drawn.
     */
    fun add(text: String, layout: StaticLayout, toView: Matrix, fill: Path, lettering: Float) {
        val capitals = Rect().also { layout.paint.getTextBounds("H", 0, 1, it) }.height()
        val breaks = OverlayTextFit.lineBreaks(text)
        val bounds = RectF().also { fill.computeBounds(it, true) }
        val clip = Region(Rect().also { bounds.roundOut(it) })
        fits += Fit(
            text = text,
            ratio = capitals / lettering.coerceAtLeast(1f),
            cut = (0 until layout.lineCount - 1).any { layout.getLineEnd(it) !in breaks },
            fill = Region().apply { setPath(fill, clip) },
            lines = (0 until layout.lineCount).map { line ->
                val left = layout.getPrimaryHorizontal(layout.getLineStart(line))
                val baseline = layout.getLineBaseline(line).toFloat()
                val rect = RectF(left, baseline - capitals, left + layout.getLineMax(line), baseline)
                toView.mapRect(rect)
                Rect().also { rect.round(it) }
            },
        )
    }

    fun log() {
        if (fits.isEmpty()) return
        val report = fits.mapIndexed { index, fit ->
            val flags = listOfNotNull(
                "cut".takeIf { fit.cut },
                "out".takeIf {
                    fit.lines.any { line -> Region(line).apply { op(fit.fill, Region.Op.DIFFERENCE) }.isThick() }
                },
                "covered".takeIf {
                    fits.drop(index + 1).any { above ->
                        fit.lines.any { line -> Region(line).apply { op(above.fill, Region.Op.INTERSECT) }.isThick() }
                    }
                },
            )
            "${(fit.ratio * 100).roundToInt() / 100f}|${flags.joinToString(
                ",",
            )}|${fit.text.replace('\n', ' ').take(TEXT_SHOWN)}"
        }
        val middle = fits.map { it.ratio }.sorted()[fits.size / 2]
        logcat(LogPriority.DEBUG) {
            "Text fit: ${fits.size} blocks, median ${(middle * 100).roundToInt() / 100f} ;; ${report.joinToString(
                " ;; ",
            )}"
        }
    }

    /** More than the pixel or two rounding makes. */
    private fun Region.isThick(): Boolean = !isEmpty && minOf(bounds.width(), bounds.height()) > 2

    private companion object {
        const val TEXT_SHOWN = 24
    }
}
