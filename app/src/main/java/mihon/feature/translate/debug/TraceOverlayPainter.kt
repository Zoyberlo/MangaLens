package mihon.feature.translate.debug

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import mihon.feature.translate.PageCoordinates

/**
 * The recognition debug view (dev builds): draws a [TranslationTrace] over the
 * page in place of the translation boxes.
 *
 * - the selection: a dashed cyan frame;
 * - every line recognition returned: a thin box; a line `dedupeIndices`
 *   removed is dashed grey;
 * - each kept block: its own colour, its lines labelled `block.line` in
 *   reading order;
 * - each dropped block: a red frame with the reason under it;
 * - each speech bubble `BubbleDetector` found: its outline in blue and the
 *   rectangle its text goes in dashed magenta, labelled `b1`, `b2`… in the
 *   fixture's order.
 *
 * Labels are debug text, never shown in a release build, so they are not in
 * `MR.strings`.
 */
internal class TraceOverlayPainter(private val density: Float) {

    private val selectionPaint = stroke(0xFF00ACC1.toInt(), 1.5f).apply {
        pathEffect = DashPathEffect(floatArrayOf(8 * density, 6 * density), 0f)
    }
    private val removedLinePaint = stroke(0xFF9E9E9E.toInt(), 1f).apply {
        pathEffect = DashPathEffect(floatArrayOf(4 * density, 4 * density), 0f)
    }
    private val droppedPaint = stroke(DROPPED, 2f)
    private val droppedLinePaint = stroke(DROPPED, 1f)
    private val blockPaint = stroke(0, 2f)
    private val linePaint = stroke(0, 1f)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelBackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bubblePaint = stroke(BUBBLE, 2f)
    private val innerPaint = stroke(INNER, 1.5f).apply {
        pathEffect = DashPathEffect(floatArrayOf(5 * density, 4 * density), 0f)
    }
    private val outline = Path()
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = LABEL_SP * density
    }

    fun draw(canvas: Canvas, trace: TranslationTrace, page: PageCoordinates) {
        if (trace.imageWidth <= 0 || trace.imageHeight <= 0) return
        val scaleX = page.sourceWidth.toFloat() / trace.imageWidth
        val scaleY = page.sourceHeight.toFloat() / trace.imageHeight
        fun rect(box: List<Int>): RectF? {
            val topLeft = page.sourceToView(box[0] * scaleX, box[1] * scaleY) ?: return null
            val bottomRight = page.sourceToView(box[2] * scaleX, box[3] * scaleY) ?: return null
            return RectF(topLeft.x, topLeft.y, bottomRight.x, bottomRight.y)
        }

        rect(trace.selection)?.let { canvas.drawRect(it, selectionPaint) }
        trace.bubbles.forEachIndexed { index, bubble ->
            outline.rewind()
            val mapped = bubble.outline.chunked(2).all { (x, y) ->
                val point = page.sourceToView(x * scaleX, y * scaleY) ?: return@all false
                if (outline.isEmpty) outline.moveTo(point.x, point.y) else outline.lineTo(point.x, point.y)
                true
            }
            if (!mapped) return@forEachIndexed
            outline.close()
            canvas.drawPath(outline, bubblePaint)
            val inner = rect(bubble.inner) ?: return@forEachIndexed
            canvas.drawRect(inner, innerPaint)
            label(canvas, "b${index + 1}", inner.left, inner.bottom, INNER)
        }
        val kept = trace.deduped.toSet()
        trace.lines.forEachIndexed { index, line ->
            if (index !in kept) rect(line.area)?.let { canvas.drawRect(it, removedLinePaint) }
        }

        var order = 0
        for (cluster in trace.clusters) {
            val box = rect(cluster.box) ?: continue
            val dropped = cluster.dropped
            if (dropped != null) {
                cluster.lines.forEach { line ->
                    rect(trace.lines[line].area)?.let { canvas.drawRect(it, droppedLinePaint) }
                }
                canvas.drawRect(box, droppedPaint)
                label(canvas, "✕ $dropped", box.left, box.bottom + labelHeight(), DROPPED)
                continue
            }
            order++
            val color = PALETTE[(order - 1) % PALETTE.size]
            fillPaint.color = color and 0x00FFFFFF or FILL_ALPHA
            blockPaint.color = color
            linePaint.color = color
            canvas.drawRect(box, fillPaint)
            canvas.drawRect(box, blockPaint)
            cluster.lines.forEachIndexed { position, line ->
                val lineBox = rect(trace.lines[line].area) ?: return@forEachIndexed
                canvas.drawRect(lineBox, linePaint)
                label(canvas, "$order.${position + 1}", lineBox.left, lineBox.top, color)
            }
        }
    }

    private fun labelHeight() = labelTextPaint.textSize + 2 * PADDING_DP * density

    /**
     * [text] on a [color] tag whose bottom-left corner is at ([x], [bottom]),
     * moved left as far as it takes to stay on screen: a drop's reason under a
     * block at the page's right edge was cut off mid-word.
     */
    private fun label(canvas: Canvas, text: String, x: Float, bottom: Float, color: Int) {
        val padding = PADDING_DP * density
        val width = labelTextPaint.measureText(text) + 2 * padding
        val left = x.coerceAtMost(canvas.width - width).coerceAtLeast(0f)
        labelBackPaint.color = color
        canvas.drawRect(left, bottom - labelHeight(), left + width, bottom, labelBackPaint)
        canvas.drawText(text, left + padding, bottom - padding - labelTextPaint.descent(), labelTextPaint)
    }

    private fun stroke(color: Int, widthDp: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = widthDp * density
    }

    private companion object {
        const val LABEL_SP = 10f
        const val PADDING_DP = 1.5f
        const val FILL_ALPHA = 0x33000000
        const val DROPPED = 0xFFD32F2F.toInt()
        const val BUBBLE = 0xFF0D47A1.toInt()
        const val INNER = 0xFFC2185B.toInt()

        // Distinct on a black-and-white page, and none of them the dropped red
        val PALETTE = intArrayOf(
            0xFF1E88E5.toInt(),
            0xFF43A047.toInt(),
            0xFF8E24AA.toInt(),
            0xFFFB8C00.toInt(),
            0xFF00897B.toInt(),
            0xFF6D4C41.toInt(),
            0xFFC0CA33.toInt(),
            0xFF3949AB.toInt(),
        )
    }
}
