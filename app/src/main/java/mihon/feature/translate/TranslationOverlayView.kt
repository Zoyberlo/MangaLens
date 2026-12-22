package mihon.feature.translate

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.withSave
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import mihon.feature.translate.debug.TextFitReport
import mihon.feature.translate.debug.TraceOverlayPainter
import mihon.feature.translate.debug.TranslationTrace
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/** How wide a frame is free, left to right, all the way between two heights; null for not at all. */
private typealias Rows = (top: Float, bottom: Float) -> ClosedFloatingPointRange<Float>?

/**
 * Draws translated text blocks over a manga page. Must be a sibling of the
 * page's image view (same parent, same size) so that view coordinates line
 * up; block positions are mapped through [PageCoordinates] so they stay
 * pinned to the image through pan/zoom. The hosting view invalidates this
 * overlay whenever the image scale or center changes.
 *
 * Tapping a block selects it and shows a close button; tapping the close
 * button removes that block. Touches outside any block fall through to the
 * page view underneath.
 */
class TranslationOverlayView(context: Context) : View(context) {

    /** How the page view maps to its image right now; set by the host. */
    var coordinates: (() -> PageCoordinates?)? = null

    /**
     * Called when the user taps the + button of a selected but still
     * untranslated block (original-first mode) to translate it in place.
     */
    var onTranslateBlock: ((TranslatedBlock) -> Unit)? = null

    /**
     * Called when the user taps the pencil button of a selected block to fix
     * its recognized text in the bottom panel.
     */
    var onEditBlock: ((TranslatedBlock) -> Unit)? = null

    /**
     * Called when the user taps the retry button of a selected block to read
     * it again with the paid cloud recognizer.
     */
    var onCloudRetryBlock: ((TranslatedBlock) -> Unit)? = null

    /** Whether the cloud-retry button is offered; false without an API key. */
    var cloudRetryAvailable = false

    /**
     * The block currently being re-read in the cloud. Its retry button becomes
     * a spinner: these calls take seconds, and without it the page just sits
     * there looking like nothing happened.
     */
    private var busyBlock: TranslatedBlock? = null

    fun setBusyBlock(block: TranslatedBlock?) {
        busyBlock = block
        invalidate()
    }

    // Real icons rather than hand-drawn strokes, which read as a scribble and a
    // letter C at 24dp
    private val editIcon = androidx.appcompat.content.res.AppCompatResources
        .getDrawable(context, eu.kanade.tachiyomi.R.drawable.ic_edit_24dp)
        ?.mutate()
        ?.apply { setTint(0xFFFFFFFF.toInt()) }

    private val retryIcon = androidx.appcompat.content.res.AppCompatResources
        .getDrawable(context, eu.kanade.tachiyomi.R.drawable.ic_refresh_24dp)
        ?.mutate()
        ?.apply { setTint(0xFFFFFFFF.toInt()) }

    /**
     * Called with the currently picked word/phrase (taps on further words
     * extend the range), or null when the pick is cleared.
     */
    var onPhraseSelected: ((String?) -> Unit)? = null

    // Character range of the picked phrase inside the selected block's text
    private var phraseStart = -1
    private var phraseEnd = -1

    private val phrasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x5942A5F5
        style = Paint.Style.FILL
    }

    private fun clearPhrase(notify: Boolean) {
        phraseStart = -1
        phraseEnd = -1
        if (notify) onPhraseSelected?.invoke(null)
    }

    /**
     * Updates the pick for a tapped word spanning [start, end): a tap on the
     * current pick clears it, a tap on a word directly next to it extends the
     * phrase, and anything else starts a fresh single-word pick. Never selects
     * words the user did not tap through.
     */
    private fun applyWordPick(start: Int, end: Int) {
        val text = selectedLayoutText
        when {
            phraseStart < 0 -> {
                phraseStart = start
                phraseEnd = end
            }
            start >= phraseStart && end <= phraseEnd -> {
                clearPhrase(notify = true)
                return
            }
            end <= phraseStart && text.isWordless(end, phraseStart) -> phraseStart = start
            start >= phraseEnd && text.isWordless(phraseEnd, start) -> phraseEnd = end
            else -> {
                phraseStart = start
                phraseEnd = end
            }
        }
        val phrase = text.substring(phraseStart, phraseEnd.coerceAtMost(text.length)).trim('\'', '’', '-', ' ')
        if (phrase.isNotBlank()) onPhraseSelected?.invoke(phrase)
    }

    /** True when the range holds only separators, i.e. the words are neighbours. */
    private fun String.isWordless(from: Int, to: Int): Boolean {
        if (from >= to) return true
        return (from until to.coerceAtMost(length)).none { this[it].isLetterOrDigit() }
    }

    /** Called after the user removes a block, with the remaining blocks. */
    var onBlocksChanged: ((List<TranslatedBlock>) -> Unit)? = null

    // Layout of the currently selected block, kept for word hit-testing: its
    // origin, and the turn it was drawn with around the pivot (a vertical
    // column), which a touch is turned back by
    private var selectedLayout: StaticLayout? = null
    private var selectedLayoutLeft = 0f
    private var selectedLayoutTop = 0f
    private var selectedTurn = 0f
    private var selectedPivotX = 0f
    private var selectedPivotY = 0f
    private var selectedLayoutText: String = ""

    private var imageWidth = 0
    private var imageHeight = 0
    private val blocks = mutableListOf<TranslatedBlock>()

    // Dev builds' recognition debug view: drawn instead of the blocks, and
    // with no blocks drawn every touch falls through to the page
    private var trace: TranslationTrace? = null
    private val tracePainter by lazy { TraceOverlayPainter(density) }

    private var selectedBlock: TranslatedBlock? = null

    /** Screen rects of the blocks drawn in the last pass, newest layout. */
    private val hitRects = mutableListOf<Pair<RectF, TranslatedBlock>>()
    private var closeButtonCenterX = 0f
    private var closeButtonCenterY = 0f
    private var translateButtonCenterX = 0f
    private var translateButtonCenterY = 0f
    private var editButtonCenterX = 0f
    private var editButtonCenterY = 0f
    private var retryButtonCenterX = 0f
    private var retryButtonCenterY = 0f
    private var closeButtonVisible = false
    private var translateButtonVisible = false

    private var downTarget: TouchTarget? = null

    private val density = context.resources.displayMetrics.density
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    // Opaque: the original's letters must not show through (DEF-15's first step)

    /** For a bubble that is not white. */
    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }

    // Warm tint marks a selected block, which shows the original text
    private val selectedBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFF3D8.toInt()
        style = Paint.Style.FILL
    }

    /** Widens a bubble's shape by its drawn outline ([withDrawnOutline]). */
    private val outlineBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    /** A bubble's outline in view pixels, rebuilt for each block drawn. */
    private val bubblePath = Path()

    private val translateCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2E7D32.toInt()
        style = Paint.Style.FILL
    }

    private val editCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1565C0.toInt()
        style = Paint.Style.FILL
    }

    private val retryCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6A1B9A.toInt()
        style = Paint.Style.FILL
    }

    // Amber on a block whose reading is a guess: this is where re-reading in
    // the cloud is actually worth a request
    private val retryUrgedCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEF6C00.toInt()
        style = Paint.Style.FILL
    }

    // Marks a block the two recognition passes disagreed about, so a guess
    // does not sit on the page looking like a fact
    private val uncertainBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF9A825.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33000000
        style = Paint.Style.STROKE
        strokeWidth = density
    }

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A1A1A.toInt()
    }

    private val closeCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF424242.toInt()
        style = Paint.Style.FILL
    }

    private val closeCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
    }

    fun setTranslation(translation: PageTranslation?) {
        blocks.clear()
        // A page's blocks arrive one by one, each time as a new set: those
        // already shown keep their fitted texts
        if (translation == null) clearFitted()
        selectedBlock = null
        clearPhrase(notify = false)
        trace = translation?.debug
        if (translation != null) {
            imageWidth = translation.imageWidth
            imageHeight = translation.imageHeight
            blocks += translation.blocks
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        hitRects.clear()
        fitReport?.clear()
        closeButtonVisible = false
        translateButtonVisible = false
        selectedLayout = null
        trace?.let { trace ->
            coordinates?.invoke()?.let { tracePainter.draw(canvas, trace, it) }
            return
        }
        if (blocks.isEmpty() || imageWidth <= 0 || imageHeight <= 0) return
        val page = coordinates?.invoke() ?: return

        val scaleX = page.sourceWidth.toFloat() / imageWidth
        val scaleY = page.sourceHeight.toFloat() / imageHeight
        val cornerRadius = 3 * density

        fun toView(left: Int, top: Int, right: Int, bottom: Int): RectF? {
            val topLeft = page.sourceToView(left * scaleX, top * scaleY) ?: return null
            val bottomRight = page.sourceToView(right * scaleX, bottom * scaleY) ?: return null
            return RectF(topLeft.x, topLeft.y, bottomRight.x, bottomRight.y)
        }

        val shapes = blocks.map { block -> block.bubble?.let { bubblePoints(it, page, scaleX, scaleY) } }
        // Bubbles over boxes: a bubble's shape is known to the pixel, a box is
        // the text's bounds and may reach into the bubble beside it
        for ((index, block) in blocks.withIndex().sortedBy { shapes[it.index] != null }) {
            // In a bubble: its shape, the text laid out to it row by row. Outside
            // one: the text's box, a fifth of a line bigger
            val bubble = block.bubble
            val shape = shapes[index]
            val outline = shape?.let(::bubbleOutline)
            val rect: RectF
            val textRect: RectF
            if (bubble != null && outline != null) {
                rect = RectF().also { outline.computeBounds(it, true) }
                textRect =
                    toView(bubble.inner.left, bubble.inner.top, bubble.inner.right, bubble.inner.bottom) ?: continue
            } else {
                val margin = block.margin
                rect = toView(
                    block.bounds.left - margin,
                    block.bounds.top - margin,
                    block.bounds.right + margin,
                    block.bounds.bottom + margin,
                ) ?: continue
                textRect = rect
            }
            if (rect.width() < 8 * density || rect.height() < 8 * density) continue
            if (rect.right < 0 || rect.bottom < 0 || rect.left > width || rect.top > height) continue

            val isSelected = block === selectedBlock
            // A selected block reveals the original text instead of the
            // translation; untranslated blocks (original-first mode) always
            // show the original
            val text = if (isSelected || block.translatedText.isBlank()) block.sourceText else block.translatedText
            val drawnRect = drawBlock(
                canvas,
                block,
                text,
                rect,
                textRect,
                shape?.takeIf { outline != null },
                obstacles = if (shape != null) emptyList() else obstaclesIn(rect, shapes),
                sourcePixel =
                rect.width() / (bubble?.box?.width ?: (block.bounds.width() + 2 * block.margin)).coerceAtLeast(1),
                vertical = block.vertical && outline == null,
                cornerRadius = cornerRadius,
                isSelected = isSelected,
            )
            hitRects += drawnRect to block

            if (isSelected) {
                closeButtonCenterX = drawnRect.right
                closeButtonCenterY = drawnRect.top
                translateButtonCenterX = drawnRect.left
                translateButtonCenterY = drawnRect.top
                editButtonCenterX = drawnRect.left
                editButtonCenterY = drawnRect.bottom
                retryButtonCenterX = drawnRect.right
                retryButtonCenterY = drawnRect.bottom
                closeButtonVisible = true
                // The + (translate-in-place) button only applies to blocks
                // that are still untranslated (original-first mode)
                translateButtonVisible = block.translatedText.isBlank()
            }
        }

        if (closeButtonVisible) {
            val radius = CLOSE_RADIUS_DP * density
            val arm = radius * 0.45f

            canvas.drawCircle(closeButtonCenterX, closeButtonCenterY, radius, closeCirclePaint)
            canvas.drawLine(
                closeButtonCenterX - arm,
                closeButtonCenterY - arm,
                closeButtonCenterX + arm,
                closeButtonCenterY + arm,
                closeCrossPaint,
            )
            canvas.drawLine(
                closeButtonCenterX - arm,
                closeButtonCenterY + arm,
                closeButtonCenterX + arm,
                closeButtonCenterY - arm,
                closeCrossPaint,
            )

            if (translateButtonVisible) {
                // Translate-in-place button: green circle with a plus
                canvas.drawCircle(translateButtonCenterX, translateButtonCenterY, radius, translateCirclePaint)
                canvas.drawLine(
                    translateButtonCenterX - arm,
                    translateButtonCenterY,
                    translateButtonCenterX + arm,
                    translateButtonCenterY,
                    closeCrossPaint,
                )
                canvas.drawLine(
                    translateButtonCenterX,
                    translateButtonCenterY - arm,
                    translateButtonCenterX,
                    translateButtonCenterY + arm,
                    closeCrossPaint,
                )
            }

            drawEditButton(canvas, radius)
            if (cloudRetryAvailable || isBusy) drawRetryButton(canvas, radius)
        }
    }

    /** True while this overlay's selected block is waiting on a cloud read. */
    private val isBusy: Boolean
        get() = busyBlock != null && busyBlock === selectedBlock

    /** Edit button on the selected block's bottom-left corner. */
    private fun drawEditButton(canvas: Canvas, radius: Float) {
        canvas.drawCircle(editButtonCenterX, editButtonCenterY, radius, editCirclePaint)
        editIcon.drawCentered(canvas, editButtonCenterX, editButtonCenterY, radius)
    }

    /**
     * Cloud re-recognition on the selected block's bottom-right corner, or the
     * spinner that replaces it while that request is in flight.
     */
    private fun drawRetryButton(canvas: Canvas, radius: Float) {
        val circle = if (selectedBlock?.confident == false) retryUrgedCirclePaint else retryCirclePaint
        canvas.drawCircle(retryButtonCenterX, retryButtonCenterY, radius, circle)
        if (isBusy) {
            val arm = radius * 0.55f
            val sweepStart = (android.os.SystemClock.uptimeMillis() % SPIN_PERIOD_MS) * 360f / SPIN_PERIOD_MS
            canvas.drawArc(
                RectF(
                    retryButtonCenterX - arm,
                    retryButtonCenterY - arm,
                    retryButtonCenterX + arm,
                    retryButtonCenterY + arm,
                ),
                sweepStart,
                SPIN_SWEEP_DEGREES,
                false,
                closeCrossPaint,
            )
            postInvalidateOnAnimation()
        } else {
            retryIcon.drawCentered(canvas, retryButtonCenterX, retryButtonCenterY, radius)
        }
    }

    private fun android.graphics.drawable.Drawable?.drawCentered(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        radius: Float,
    ) {
        val icon = this ?: return
        val half = (radius * ICON_SCALE).toInt()
        icon.setBounds(
            (centerX - half).toInt(),
            (centerY - half).toInt(),
            (centerX + half).toInt(),
            (centerY + half).toInt(),
        )
        icon.draw(canvas)
    }

    /** [bubble]'s outline in view pixels, as x, y pairs; null when a point does not map (the page view is not laid out). */
    private fun bubblePoints(bubble: BubbleShape, page: PageCoordinates, scaleX: Float, scaleY: Float): FloatArray? {
        val points = bubble.outline
        if (points.size < 6) return null
        val view = FloatArray(points.size)
        for (i in points.indices step 2) {
            val point = page.sourceToView(points[i] * scaleX, points[i + 1] * scaleY) ?: return null
            view[i] = point.x
            view[i + 1] = point.y
        }
        return view
    }

    /** The bubbles among [blocks], drawn as [shapes], whose bounds reach into [rect]. */
    private fun obstaclesIn(rect: RectF, shapes: List<FloatArray?>): List<Obstacle> =
        blocks.mapIndexedNotNull { index, block ->
            val points = shapes[index]?.takeIf { it.reaches(rect) }
            block.bubble?.let { bubble -> points?.let { Obstacle(bubble, it) } }
        }

    /** These x, y pairs from [rect]'s top-left corner. */
    private fun FloatArray.relativeTo(rect: RectF) =
        FloatArray(size) { i -> this[i] - if (i % 2 == 0) rect.left else rect.top }

    /** Whether the bounds of these x, y pairs overlap [rect]. */
    private fun FloatArray.reaches(rect: RectF): Boolean {
        val bounds = RectF(this[0], this[1], this[0], this[1])
        for (i in 2 until size step 2) bounds.union(this[i], this[i + 1])
        return RectF.intersects(bounds, rect)
    }

    /**
     * The bubble [points] together with its drawn outline, which lies outside
     * them, as a path to keep a neighbouring box out of.
     */
    private fun withDrawnOutline(points: FloatArray, sourcePixel: Float): Path {
        val shape = Path(bubbleOutline(points))
        val wider = Path()
        outlineBandPaint.strokeWidth = 2 * DRAWN_OUTLINE_PX * sourcePixel
        outlineBandPaint.getFillPath(shape, wider)
        wider.op(shape, Path.Op.UNION)
        return wider
    }

    private fun isDark(colour: Int): Boolean = Luma.of(colour) < DARK_GROUND

    /** [points] as a closed path, in [bubblePath]. */
    private fun bubbleOutline(points: FloatArray): Path {
        bubblePath.rewind()
        bubblePath.moveTo(points[0], points[1])
        for (i in 2 until points.size step 2) bubblePath.lineTo(points[i], points[i + 1])
        bubblePath.close()
        return bubblePath
    }

    /**
     * A fitted text: its layout at [textSize], and where the layout's top-left
     * corner goes in the frame it was fitted to (the drawn rect, or for a
     * vertical column that rect turned on its side).
     *
     * A layout draws and measures with the paint it was built with, so each
     * fitted text has a paint of its own: with a shared one, a cached layout
     * would come out in the size of whichever text was fitted last.
     */
    private class Placed(val layout: StaticLayout, val textSize: Float, val left: Float, val top: Float)

    private data class PlacedKey(
        val block: TranslatedBlock,
        val text: String,
        val width: Int,
        val height: Int,
        val obstacles: List<BubbleShape>,
    )

    /** A bubble reaching into a box beside it, and its outline in view pixels. */
    private class Obstacle(val bubble: BubbleShape, val points: FloatArray)

    /**
     * Fitted texts by block, text and frame size. The overlay is redrawn on
     * every pan and zoom frame; a pan keeps the size, so only a zoom fits again.
     */
    private val placedCache = HashMap<PlacedKey, Placed?>()

    private fun clearFitted() {
        piecesCache.clear()
        breaksCache.clear()
        placedCache.clear()
    }

    /**
     * Draws one translation and returns the rect it occupies, for touches and
     * the corner buttons: [rect]. Opaque either way.
     *
     * In a bubble ([shape], its outline in view pixels, the bubble's white
     * inside painted with its outline left showing) the text is laid out to the
     * shape row by row: each line as wide as the bubble is at that line's
     * height, so an oval's middle rows are used whole. When no size fits that
     * way it goes in [textRect], the shape's largest inner rectangle. Outside a
     * bubble the box is [rect], its fill and text kept clear of the
     * [obstacles], the bubbles reaching into it ([sourcePixel]: a page pixel on
     * screen); a [vertical] column's text is turned to run along it.
     *
     * The text takes the largest size, up to [MAX_TEXT_SP], at which its lines
     * fit and no word is cut mid-letter, down to a technical floor
     * ([MIN_TEXT_SP]). All in view coordinates, so zooming in refits the text
     * larger.
     */
    private fun drawBlock(
        canvas: Canvas,
        block: TranslatedBlock,
        text: String,
        rect: RectF,
        textRect: RectF,
        shape: FloatArray?,
        obstacles: List<Obstacle>,
        sourcePixel: Float,
        vertical: Boolean,
        cornerRadius: Float,
        isSelected: Boolean,
    ): RectF {
        val padding = 3 * density
        val ground = block.ground?.takeIf { !isSelected && shape != null }
        val fill = when {
            isSelected -> selectedBoxPaint
            ground != null -> groundPaint.apply { color = ground }
            else -> boxPaint
        }
        val outline = shape?.let(::bubbleOutline)
        if (outline != null) {
            // The bubble's own outline frames it; only a guess gets a border
            canvas.drawPath(outline, fill)
            if (!block.confident) canvas.drawPath(outline, uncertainBorderPaint)
        } else {
            canvas.withSave {
                obstacles.forEach { clipOutPath(withDrawnOutline(it.points, sourcePixel)) }
                drawRoundRect(rect, cornerRadius, cornerRadius, fill)
                drawRoundRect(
                    rect,
                    cornerRadius,
                    cornerRadius,
                    if (block.confident) borderPaint else uncertainBorderPaint,
                )
            }
        }

        // The frame the text is fitted to: a vertical column's is turned on its side
        val frameWidth = if (vertical) rect.height() else rect.width()
        val frameHeight = if (vertical) rect.width() else rect.height()
        if (placedCache.size > PLACED_CACHE_SIZE) clearFitted()
        val key = PlacedKey(
            block,
            text,
            frameWidth.roundToInt(),
            frameHeight.roundToInt(),
            obstacles.map { it.bubble },
        )
        val placed = placedCache.getOrPut(key) {
            if (shape != null) {
                val polygon = shape.relativeTo(rect)
                val body = PointF(textRect.centerX() - rect.left, textRect.centerY() - rect.top)
                placeInRows(text, rect.width(), rect.height(), body, padding) { top, bottom ->
                    OverlayTextFit.bandSpan(polygon, top, bottom)
                } ?: placeInBox(text, textRect.width(), textRect.height(), padding)?.let {
                    Placed(
                        it.layout,
                        it.textSize,
                        it.left + textRect.left - rect.left,
                        it.top + textRect.top - rect.top,
                    )
                }
            } else if (obstacles.isNotEmpty() && !vertical) {
                val bubbles = obstacles.map { it.points.relativeTo(rect) }
                val body = PointF(rect.width() / 2, rect.height() / 2)
                placeInRows(text, rect.width(), rect.height(), body, padding) { top, bottom ->
                    OverlayTextFit.freeSpan(0f..rect.width(), bubbles, top, bottom)
                } ?: placeInBox(text, frameWidth, frameHeight, padding)
            } else {
                placeInBox(text, frameWidth, frameHeight, padding)
            }
        } ?: return rect

        val turn = if (vertical) VERTICAL_TURN else 0f
        val frameLeft = rect.centerX() - frameWidth / 2
        val frameTop = rect.centerY() - frameHeight / 2
        if (isSelected) {
            selectedLayout = placed.layout
            selectedLayoutLeft = frameLeft + placed.left
            selectedLayoutTop = frameTop + placed.top
            selectedLayoutText = text
            selectedTurn = turn
            selectedPivotX = rect.centerX()
            selectedPivotY = rect.centerY()
        }
        fitReport?.let { report ->
            val toView = Matrix().apply {
                setTranslate(frameLeft + placed.left, frameTop + placed.top)
                postRotate(turn, rect.centerX(), rect.centerY())
            }
            val filled = Path()
            if (outline != null) filled.set(outline) else filled.addRect(rect, Path.Direction.CW)
            obstacles.forEach { filled.op(withDrawnOutline(it.points, sourcePixel), Path.Op.DIFFERENCE) }
            report.add(text, placed.layout, toView, filled, block.lettering * sourcePixel)
            removeCallbacks(logFit)
            postDelayed(logFit, FIT_REPORT_DELAY_MS)
        }
        canvas.withSave {
            if (outline != null) clipPath(outline) else clipRect(rect)
            if (turn != 0f) rotate(turn, rect.centerX(), rect.centerY())
            translate(frameLeft + placed.left, frameTop + placed.top)
            if (isSelected) {
                drawPhraseHighlight(this, placed.layout)
            }
            placed.layout.paint.color = if (ground != null && isDark(ground)) Color.WHITE else textPaint.color
            placed.layout.draw(this)
        }
        return rect
    }

    /**
     * [text] in a [width] × [height] box: the largest size at which its lines
     * fit the height and its widest word a line, so no word is cut mid-letter.
     */
    private fun placeInBox(text: String, width: Float, height: Float, padding: Float): Placed? {
        val minTextPx = MIN_TEXT_SP * density
        val pieces = piecesCache.getOrPut(text) { OverlayTextFit.unbreakablePieces(text) }
        val availableWidth = (width - 2 * padding).toInt()
        val availableHeight = height - 2 * padding
        if (availableWidth <= 0) return null

        val paint = TextPaint(textPaint)
        var layout = buildLayout(text, minTextPx, availableWidth, paint)
        var low = minTextPx
        var high = minOf(MAX_TEXT_SP * density, availableHeight)
        repeat(FIT_SEARCH_STEPS) {
            if (high - low < 0.5f) return@repeat
            val mid = (low + high) / 2
            if (!OverlayTextFit.fitsLine(widestPiece(pieces, mid), availableWidth)) {
                high = mid
                return@repeat
            }
            val candidate = buildLayout(text, mid, availableWidth, paint)
            if (candidate.height <= availableHeight) {
                low = mid
                layout = candidate
            } else {
                high = mid
            }
        }
        paint.textSize = low
        return Placed(layout, low, padding, ((height - layout.height) / 2).coerceAtLeast(padding))
    }

    /**
     * [text] laid out row by row in a [width] × [height] frame, each line as wide
     * as [rows] says the frame is free between two heights, at the largest size
     * that fits; null when even the floor does not, and the caller falls back to
     * a rectangle.
     *
     * The lines are centred on [body]: for a bubble the middle of its inner
     * rectangle, since its bounding box is pulled aside by a tail. Every row
     * there is at least as wide as the rectangle, so the text never comes out
     * smaller than in it. In an uneven shape the frame's middle row may still
     * hold a larger text, so that is tried too.
     */
    private fun placeInRows(
        text: String,
        width: Float,
        height: Float,
        body: PointF,
        padding: Float,
        rows: Rows,
    ): Placed? {
        val onBody = fitToRows(text, width, height, body.y, padding, MIN_TEXT_SP * density, rows)
        val from = onBody?.let { it.textSize + LARGER_TEXT_SP * density } ?: (MIN_TEXT_SP * density)
        val placed = if (abs(body.y - height / 2) < height * SAME_CENTRE || from > MAX_TEXT_SP * density) {
            onBody
        } else {
            fitToRows(text, width, height, height / 2, padding, from, rows) ?: onBody
        }
        return placed?.let { alignLines(it, text, width, padding, body.x, rows) }
    }

    /**
     * [placed] with each line moved towards column [axis], as far as its row
     * allows ([OverlayTextFit.alignedSpan]). Same size, same line ends.
     */
    private fun alignLines(
        placed: Placed,
        text: String,
        width: Float,
        padding: Float,
        axis: Float,
        rows: Rows,
    ): Placed {
        val layout = placed.layout
        val spans = (0 until layout.lineCount).map { line ->
            val span = rows(placed.top + layout.getLineTop(line), placed.top + layout.getLineBottom(line))
                ?: return placed
            val room = (span.start + padding)..(span.endInclusive - padding)
            // A pixel or two over the text, or rounding the indents would push its last word down
            val aligned = OverlayTextFit.alignedSpan(room, ceil(layout.getLineMax(line)) + 2, axis)
            (aligned.start - padding)..(aligned.endInclusive + padding)
        }
        val moved = indentedLayout(text, spans, (width - 2 * padding).toInt(), padding, layout.paint) ?: return placed
        val sameLines = moved.lineCount == layout.lineCount &&
            (0 until layout.lineCount).all { moved.getLineEnd(it) == layout.getLineEnd(it) }
        return if (sameLines) Placed(moved, placed.textSize, placed.left, placed.top) else placed
    }

    /**
     * [text] in [width] pixels from the frame's [padding] on, line `i` centred
     * in the `i`-th of [spans] (in the frame's pixels) with a [padding] kept
     * on each side; null when a line has no room at all.
     */
    private fun indentedLayout(
        text: String,
        spans: List<ClosedFloatingPointRange<Float>>,
        width: Int,
        padding: Float,
        paint: TextPaint,
    ): StaticLayout? {
        val left = IntArray(spans.size) { ceil(spans[it].start).toInt().coerceAtLeast(0) }
        val right = IntArray(spans.size) {
            ceil(width + 2 * padding - spans[it].endInclusive).toInt().coerceAtLeast(0)
        }
        if (spans.indices.any { width - left[it] - right[it] < 1 }) return null
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setIndents(left, right)
            .build()
    }

    /** The largest size, [from] up, at which [text] fits [rows] centred on height [centre]; null when [from] does not. */
    private fun fitToRows(
        text: String,
        width: Float,
        height: Float,
        centre: Float,
        padding: Float,
        from: Float,
        rows: Rows,
    ): Placed? {
        val paint = TextPaint(textPaint)
        var best = rowsAt(text, from, width, height, centre, padding, paint, rows) ?: return null
        var low = from
        var high = MAX_TEXT_SP * density
        repeat(FIT_SEARCH_STEPS) {
            if (high - low < 0.5f) return@repeat
            val mid = (low + high) / 2
            val candidate = rowsAt(text, mid, width, height, centre, padding, paint, rows)
            if (candidate != null) {
                low = mid
                best = candidate
            } else {
                high = mid
            }
        }
        paint.textSize = best.textSize
        return best
    }

    /**
     * [text] at [textSize], its lines centred on height [centre] and each
     * indented to the width [rows] gives it; null when a line has none, falls
     * outside the frame, or a word is cut mid-letter.
     * How many lines there are depends on the widths, and the widths on how
     * many lines are centred, so it lays out again until the lines fit the rows
     * they were given.
     */
    private fun rowsAt(
        text: String,
        textSize: Float,
        width: Float,
        height: Float,
        centre: Float,
        padding: Float,
        paint: TextPaint,
        rows: Rows,
    ): Placed? {
        paint.textSize = textSize
        val metrics = paint.fontMetricsInt
        val lineHeight = (metrics.descent - metrics.ascent).toFloat()
        val layoutWidth = (width - 2 * padding).toInt()
        if (layoutWidth <= 0 || lineHeight <= 0f) return null
        val breaks = breaksCache.getOrPut(text) { OverlayTextFit.lineBreaks(text) }
        var lines = 1
        repeat(SHAPE_PASSES) {
            val top = centre - lines * lineHeight / 2
            if (top < padding || top + lines * lineHeight > height - padding) return null
            val spans = (0 until lines).map { line ->
                rows(top + line * lineHeight, top + (line + 1) * lineHeight) ?: return null
            }
            val layout = indentedLayout(text, spans, layoutWidth, padding, paint) ?: return null
            // Fewer lines than rows still sit in rows measured for them
            if (layout.lineCount <= lines) {
                val cut = (0 until layout.lineCount - 1).any { layout.getLineEnd(it) !in breaks }
                return if (cut) null else Placed(layout, textSize, padding, top)
            }
            lines = layout.lineCount
        }
        return null
    }

    private fun drawPhraseHighlight(canvas: Canvas, layout: StaticLayout) {
        if (phraseStart < 0 || phraseEnd <= phraseStart) return
        val end = phraseEnd.coerceAtMost(layout.text.length)
        val startLine = layout.getLineForOffset(phraseStart)
        val endLine = layout.getLineForOffset(end - 1)
        for (line in startLine..endLine) {
            // From the characters, not getLineLeft / getLineRight: those leave
            // out the indents a line laid out to a bubble has
            val lineLeft = layout.getPrimaryHorizontal(layout.getLineStart(line))
            val left = if (line == startLine) layout.getPrimaryHorizontal(phraseStart) else lineLeft
            val right = if (line == endLine) layout.getPrimaryHorizontal(end) else lineLeft + layout.getLineMax(line)
            canvas.drawRoundRect(
                RectF(
                    minOf(left, right),
                    layout.getLineTop(line).toFloat(),
                    maxOf(left, right),
                    layout.getLineBottom(line).toFloat(),
                ),
                2 * density,
                2 * density,
                phrasePaint,
            )
        }
    }

    /**
     * Each drawn text's unbreakable pieces. The boxes are redrawn on every
     * pan and zoom frame, and the pieces only change with the text.
     */
    private val fitReport = if (isDebugBuildType) TextFitReport() else null
    private val logFit = Runnable { fitReport?.log() }

    private val piecesCache = HashMap<String, List<String>>()

    /** Each drawn text's allowed line ends ([OverlayTextFit.lineBreaks]). */
    private val breaksCache = HashMap<String, Set<Int>>()

    /** Width of the widest piece a line keeps whole, at [textSize]. */
    private fun widestPiece(pieces: List<String>, textSize: Float): Float {
        textPaint.textSize = textSize
        return pieces.maxOfOrNull { textPaint.measureText(it) } ?: 0f
    }

    private fun buildLayout(text: String, textSize: Float, width: Int, paint: TextPaint): StaticLayout {
        paint.textSize = textSize
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
    }

    private sealed interface TouchTarget {
        data object CloseButton : TouchTarget
        data object TranslateButton : TouchTarget
        data object EditButton : TouchTarget
        data object RetryButton : TouchTarget
        data class Block(val block: TranslatedBlock) : TouchTarget
    }

    private fun hitTest(x: Float, y: Float): TouchTarget? {
        if (closeButtonVisible) {
            val touchRadius = (CLOSE_RADIUS_DP + 8) * density
            if (hypot(x - closeButtonCenterX, y - closeButtonCenterY) <= touchRadius) {
                return TouchTarget.CloseButton
            }
            if (translateButtonVisible &&
                hypot(x - translateButtonCenterX, y - translateButtonCenterY) <= touchRadius
            ) {
                return TouchTarget.TranslateButton
            }
            if (hypot(x - editButtonCenterX, y - editButtonCenterY) <= touchRadius) {
                return TouchTarget.EditButton
            }
            // Swallow taps while a request is in flight rather than firing a
            // second billed one
            if (cloudRetryAvailable &&
                !isBusy &&
                hypot(x - retryButtonCenterX, y - retryButtonCenterY) <= touchRadius
            ) {
                return TouchTarget.RetryButton
            }
        }
        return hitRects.lastOrNull { (rect, _) -> rect.contains(x, y) }
            ?.let { (_, block) -> TouchTarget.Block(block) }
    }

    /**
     * Finds the word at a touch position inside the selected block's rendered
     * text via layout hit-testing. Returns null when the touch misses the
     * text (padding, gaps between lines).
     */
    private fun wordRangeAt(viewX: Float, viewY: Float): IntRange? {
        val layout = selectedLayout ?: return null
        val text = selectedLayoutText
        // A turned column was drawn rotated about its centre: turn the touch back
        var x = viewX
        var y = viewY
        if (selectedTurn != 0f) {
            val angle = Math.toRadians(selectedTurn.toDouble())
            val dx = viewX - selectedPivotX
            val dy = viewY - selectedPivotY
            x = selectedPivotX + (dx * kotlin.math.cos(angle) + dy * kotlin.math.sin(angle)).toFloat()
            y = selectedPivotY + (-dx * kotlin.math.sin(angle) + dy * kotlin.math.cos(angle)).toFloat()
        }
        val localY = (y - selectedLayoutTop).toInt()
        if (localY < 0 || localY > layout.height) return null
        val line = layout.getLineForVertical(localY)
        var offset = layout.getOffsetForHorizontal(line, x - selectedLayoutLeft).coerceIn(0, text.length)

        fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '\'' || c == '’' || c == '-'

        // The offset is a cursor position; it may sit just after the tapped word
        if ((offset >= text.length || !isWordChar(text[offset])) &&
            offset > 0 &&
            isWordChar(text[offset - 1])
        ) {
            offset--
        }
        if (offset >= text.length || !isWordChar(text[offset])) return null

        var start = offset
        var end = offset
        while (start > 0 && isWordChar(text[start - 1])) start--
        while (end < text.length && isWordChar(text[end])) end++
        return if (end > start) start until end else null
    }

    private var downX = 0f
    private var downY = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val target = hitTest(event.x, event.y)
                if (target == null) {
                    // Deselect and let the page handle this touch
                    if (selectedBlock != null) {
                        selectedBlock = null
                        clearPhrase(notify = true)
                        invalidate()
                    }
                    return false
                }
                downTarget = target
                downX = event.x
                downY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                val target = downTarget ?: return false
                downTarget = null
                if (hypot(event.x - downX, event.y - downY) > touchSlop) return true
                if (hitTest(event.x, event.y) != target) return true
                when (target) {
                    is TouchTarget.CloseButton -> {
                        blocks.remove(selectedBlock)
                        selectedBlock = null
                        clearPhrase(notify = true)
                        onBlocksChanged?.invoke(blocks.toList())
                    }
                    is TouchTarget.TranslateButton -> {
                        selectedBlock?.let { onTranslateBlock?.invoke(it) }
                    }
                    is TouchTarget.EditButton -> {
                        selectedBlock?.let { onEditBlock?.invoke(it) }
                    }
                    is TouchTarget.RetryButton -> {
                        selectedBlock?.let { onCloudRetryBlock?.invoke(it) }
                    }
                    is TouchTarget.Block -> {
                        if (target.block === selectedBlock) {
                            // A tap picks that one word; tapping a word next to
                            // the pick extends it into a phrase; tapping the
                            // pick again clears it. A miss deselects the block.
                            val range = wordRangeAt(event.x, event.y)
                            if (range != null) {
                                applyWordPick(range.first, range.last + 1)
                            } else {
                                selectedBlock = null
                                clearPhrase(notify = true)
                            }
                        } else {
                            selectedBlock = target.block
                            clearPhrase(notify = true)
                        }
                    }
                }
                invalidate()
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                downTarget = null
                return false
            }
        }
        return downTarget != null
    }

    companion object {
        // Only so the size is never zero: the owner zooms in to read small text
        private const val MIN_TEXT_SP = 1f
        private const val MAX_TEXT_SP = 40f
        private const val CLOSE_RADIUS_DP = 12f

        private const val FIT_REPORT_DELAY_MS = 700L

        /** Grey level under which a bubble's text is white. */
        private const val DARK_GROUND = 128

        // From 1 to 40 sp in under half a pixel at any density
        private const val FIT_SEARCH_STEPS = 9

        // Lay-outs of one size before its lines fit the rows measured for them
        private const val SHAPE_PASSES = 6

        // How far out a bubble's drawn outline reaches from its shape, in page
        // pixels: the 2 the shape is pulled in, and a line about 4 thick
        private const val DRAWN_OUTLINE_PX = 6

        // Closer than this share of the height, a bubble's two centres are one
        private const val SAME_CENTRE = 0.02f

        // The bounding box's middle has to win by this much to be worth a second fit
        private const val LARGER_TEXT_SP = 0.5f

        private const val PLACED_CACHE_SIZE = 256

        // A vertical column's translation runs bottom to top, its letters
        // turned counter-clockwise, as the originals in the set are lettered
        // (page 6). One direction for every column: the recognizer's line
        // angle is not carried this far. The owner's call, 2026-12-22
        private const val VERTICAL_TURN = -90f
        private const val ICON_SCALE = 0.62f
        private const val SPIN_PERIOD_MS = 1000L
        private const val SPIN_SWEEP_DEGREES = 100f
    }
}
