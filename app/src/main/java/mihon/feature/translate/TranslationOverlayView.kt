package mihon.feature.translate

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.feature.translate.debug.TextFitReport
import mihon.feature.translate.debug.TraceOverlayPainter
import mihon.feature.translate.debug.TranslationTrace
import tachiyomi.core.common.util.system.logcat
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.hypot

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
        val text = selectedBlock?.let(::textOf) ?: return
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

    private var imageWidth = 0
    private var imageHeight = 0
    private val blocks = mutableListOf<TranslatedBlock>()

    // Dev builds' recognition debug view: drawn instead of the blocks, and
    // with no blocks drawn every touch falls through to the page
    private var trace: TranslationTrace? = null
    private val tracePainter by lazy { TraceOverlayPainter(density) }

    private var selectedBlock: TranslatedBlock? = null

    /** The page's blocks where they go and what is written in them; null until it is worked out. */
    private var plan: Plan? = null

    /** Works out the next [plan], off the main thread; one at a time. */
    private var planning: Job? = null
    private val scope = MainScope()

    // The plan's page on screen in the last pass: where its corner is, and how much larger
    private var pageLeft = 0f
    private var pageTop = 0f
    private var pageZoom = 1f

    /** The blocks drawn in the last pass, the topmost last. */
    private val drawn = mutableListOf<Shown>()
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

    /**
     * The view the page is drawn in, behind this one. A touch that begins on a block and turns out to be a drag or a
     * pinch is handed to it whole; without one (a strip, which pans and zooms as a list) it goes nowhere, as before.
     */
    var viewBehind: (() -> View?)? = null

    /** The start of a touch on a block, kept until it is known whose it is. */
    private var downEvent: MotionEvent? = null

    /** The rest of this touch belongs to [viewBehind]. */
    private var isHandedOver = false

    /** When the last tap that a block or a button of it took went down. */
    private var takenTapDownTime = -1L

    private val density = context.resources.displayMetrics.density
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    // Opaque: the original's letters must not show through (DEF-15's first step)

    private val patchPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** For a bubble that is not white, and for painting letters out on plain ground. */
    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** Takes away what was painted: the drawings in a bubble. */
    private val leavingPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }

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

    // Subpixel and linear: laid out at one size and drawn at another when the page is zoomed
    private val textPaint = Paint(TEXT_FLAGS)

    private val fonts = TranslationFonts(context)
    private val fontPreference = context.translationGraph.translationPreferences.translationFont
    private var font = fontPreference.get()

    /** Follows the setting while the view is on screen: the page behind the settings sheet changes at once. */
    private var watchingFont: Job? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        watchingFont = scope.launch {
            fontPreference.changes().collect {
                font = it
                invalidate()
            }
        }
    }

    override fun onDetachedFromWindow() {
        watchingFont?.cancel()
        super.onDetachedFromWindow()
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
        if (translation == null) {
            plan = null
            planning?.cancel()
            planning = null
        }
        selectedBlock = null
        clearPhrase(notify = false)
        trace = translation?.debug
        if (translation != null) {
            imageWidth = translation.imageWidth
            imageHeight = translation.imageHeight
            blocks += translation.blocks
            fillParent()
        }
        invalidate()
    }

    /**
     * Takes the parent's size at once. The host adds this view to a page already
     * on screen, and the Compose holder the reader sits in sometimes drops the
     * layout pass that asks for: the view stayed 0×0, and the translation did not
     * show until a touch.
     */
    private fun fillParent() {
        val parent = parent as? View ?: return
        if (parent.width == 0 || parent.height == 0 || (width == parent.width && height == parent.height)) return
        measure(
            MeasureSpec.makeMeasureSpec(parent.width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(parent.height, MeasureSpec.EXACTLY),
        )
        layout(0, 0, parent.width, parent.height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawn.clear()
        closeButtonVisible = false
        translateButtonVisible = false
        trace?.let { trace ->
            coordinates?.invoke()?.let { tracePainter.draw(canvas, trace, it) }
            return
        }
        // Not to be drawn with the next ones, until their own is ready
        if (blocks.isEmpty()) plan = null
        if (blocks.isEmpty() || imageWidth <= 0 || imageHeight <= 0) return
        val page = coordinates?.invoke() ?: return

        val topLeft = page.sourceToView(0f, 0f) ?: return
        val right = page.sourceToView(page.sourceWidth.toFloat(), 0f) ?: return
        if (width <= 0 || right.x <= topLeft.x) return
        pageLeft = topLeft.x
        pageTop = topLeft.y
        pageZoom = (right.x - topLeft.x) / width

        val plan = currentPlan() ?: return
        borderPaint.strokeWidth = density / pageZoom
        uncertainBorderPaint.strokeWidth = 2 * density / pageZoom
        canvas.withSave {
            translate(pageLeft, pageTop)
            scale(pageZoom, pageZoom)
            val onScreen = plan.inOrder.filter(::isOnScreen)
            // First of all: paint over a letter must not reach what another block shows
            onScreen.forEach { paintLettersOut(this, it) }
            onScreen.forEach { shown ->
                drawBlock(this, shown)
                drawn += shown
            }
        }
        if (fitReport != null) {
            removeCallbacks(logFit)
            postDelayed(logFit, FIT_REPORT_DELAY_MS)
        }

        drawn.firstOrNull { it.block === selectedBlock }?.let { shown ->
            fun corner(position: Int) = shown.place.frame.cornerAt(position)
                .let { (x, y) -> pageLeft + x * pageZoom to pageTop + y * pageZoom }
            corner(1).let { (x, y) ->
                closeButtonCenterX = x
                closeButtonCenterY = y
            }
            corner(0).let { (x, y) ->
                translateButtonCenterX = x
                translateButtonCenterY = y
            }
            corner(3).let { (x, y) ->
                editButtonCenterX = x
                editButtonCenterY = y
            }
            corner(2).let { (x, y) ->
                retryButtonCenterX = x
                retryButtonCenterY = y
            }
            closeButtonVisible = true
            // The + (translate-in-place) button only applies to blocks
            // that are still untranslated (original-first mode)
            translateButtonVisible = shown.block.translatedText.isBlank()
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

    /**
     * A block in the [Plan], [scale] times larger there than on the page: its
     * [place], and the texts laid out for it, its translation and, once
     * selected, the original.
     */
    private class Shown(
        val block: TranslatedBlock,
        val place: PlannedBlock,
        val cutBy: List<TranslatedBlock>,
        val scale: Float,
    ) {
        /** By the text, and whether it may stand on plain or smooth ground. */
        private val written = ConcurrentHashMap<Pair<String, Boolean>, WrittenText>()

        /** Set on the main thread when there it would meet another block. */
        var needsBox = false

        /** [text] laid out here; [onGround]: on the plain or smooth ground the block stands on, if it does. */
        fun write(text: String, onGround: Boolean, writers: Writers): WrittenText {
            val plain = block.plain?.takeIf { onGround }
            val room = block.patch?.room?.takeIf { onGround }
            return written.getOrPut(text to (plain != null || room != null)) {
                writers.of(block.style, text).write(text, place, block.lettering, plain, room)
            }
        }

        /** What the block fills, on the page. */
        val outline: Path = pathOf(place.frame.border)

        /** What is drawn in the bubble, and the original's letters on plain ground. */
        val drawings: PlacedMask? = block.bubble?.drawings?.let { PlacedMask(it, scale) }
        val letters: PlacedMask? = block.plain?.letters?.let { PlacedMask(it, scale) }

        /** The page's ground where the original's letters are, when they alone are painted out. */
        val patch: PlacedPatch? = block.patch?.let { PlacedPatch(it, scale) }
        val outside: PlacedPatch? = block.outside?.let { PlacedPatch(it, scale) }

        /** The bubbles over it with their drawn outlines, which are not painted over. */
        val shapesOver: List<Path> = place.cutBy.filter { it.distance > 0 }.map { cut ->
            val shape = pathOf(cut.border)
            val band = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeJoin = Paint.Join.ROUND
                strokeWidth = 2 * cut.distance
            }
            Path().also {
                band.getFillPath(shape, it)
                it.op(shape, Path.Op.UNION)
            }
        }

        private fun pathOf(points: FloatArray) = Path().apply {
            moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
            close()
        }
    }

    /** Some of the page's pixels as a [bitmap] to paint through, and [where] they go in the plan. */
    private class PlacedMask(mask: PixelMask, scale: Float) {
        val where = with(mask.box) { RectF(left * scale, top * scale, right * scale, bottom * scale) }
        val bitmap: Bitmap = createBitmap(mask.box.width, mask.box.height, Bitmap.Config.ALPHA_8).apply {
            copyPixelsFromBuffer(ByteBuffer.wrap(mask.toAlpha(rowBytes)))
        }
    }

    /** The page's ground made up under letters, as a [bitmap] of its colours, and [where] it goes in the plan. */
    private class PlacedPatch(patch: GroundPatch, scale: Float) {
        val where = with(patch.box) { RectF(left * scale, top * scale, right * scale, bottom * scale) }
        val bitmap: Bitmap =
            Bitmap.createBitmap(patch.pixels, patch.box.width, patch.box.height, Bitmap.Config.ARGB_8888)
    }

    /** Lays texts out in the typeface each is drawn in, on a plan [scale] times as large as its page. For one thread. */
    private inner class Writers(private val font: TranslationFont, private val scale: Float) {
        private val writers = HashMap<Typeface, BlockWriter>()

        fun of(style: LetterStyle, text: String): BlockWriter {
            val typeface = fonts.of(font, style, text)
            return writers.getOrPut(typeface) {
                val paint = Paint(TEXT_FLAGS).apply {
                    textSize = MEASURED_SIZE
                    this.typeface = typeface
                }
                BlockWriter(density, scale, TextFitter(density) { paint.measureText(it) / MEASURED_SIZE })
            }
        }
    }

    /**
     * All [blocks] on a page [pageWidth] pixels wide, in the order they are
     * drawn, in one [font]; those [needingBox] would meet another without one.
     */
    private class Plan(
        val blocks: List<TranslatedBlock>,
        val pageWidth: Int,
        val font: TranslationFont,
        val inOrder: List<Shown>,
        val needingBox: Set<Shown>,
    )

    /**
     * The plan for [blocks] with the page as wide as this view, or the one
     * before it until that is ready: it takes up to 0.3 s, which would hold up a
     * page turn. Zooming only draws it larger, so it neither fits a text again
     * nor breaks a line anew.
     */
    private fun currentPlan(): Plan? {
        val old = plan?.takeIf { it.pageWidth == width }
        if (planning == null && (old?.blocks != blocks || old.font != font)) {
            val wanted = blocks.toList()
            val pageWidth = width
            val font = font
            val scale = width.toFloat() / imageWidth
            planning = scope.launch {
                val started = System.nanoTime()
                val next = withContext(Dispatchers.Default) { planOf(wanted, pageWidth, scale, font, old) }
                fitReport?.took(System.nanoTime() - started)
                next.inOrder.forEach { it.needsBox = it in next.needingBox }
                plan = next
                planning = null
                // Draws it, and sees whether more blocks have come since
                invalidate()
                withContext(Dispatchers.Default) { layOutOriginals(next) }
            }
        }
        return old
    }

    /**
     * Lays [blocks] out on a page [scale] times as large as its image, none of
     * them selected. They arrive one by one: those whose place is the same as in
     * the [old] plan keep what was laid out. Several at once: a long text in a
     * narrow bubble takes 0.1 s by itself. Not on [SideBySide]'s threads, where
     * it would wait for the next page's lines to be read.
     */
    private suspend fun planOf(
        blocks: List<TranslatedBlock>,
        pageWidth: Int,
        scale: Float,
        font: TranslationFont,
        old: Plan?,
    ): Plan = coroutineScope {
        val layout = OverlayPlan.of(
            blocks.map { block ->
                BlockPlace(
                    text = with(block.bounds) { TextBox(left, top, right, bottom) },
                    margin = block.margin,
                    outline = block.bubble?.outline?.takeIf { it.size >= 6 },
                    turned = block.turned,
                    drawings = block.bubble?.drawings,
                    isAnchored = block.bubble != null && block.patch != null,
                    art = block.patch?.art,
                )
            },
            scale = scale,
            page = TextBox(0, 0, imageWidth, imageHeight),
        )
        fun Shown.write(onGround: Boolean) = write(block.shownText, onGround, Writers(font, scale))
        val shown = layout.order.map { index ->
            async {
                val block = blocks[index]
                val place = layout.blocks[index]
                val cutBy = place.cutBy.map { blocks[it.index] }
                val kept = old?.inOrder?.firstOrNull { old.font == font && it.block == block && it.cutBy == cutBy }
                (kept ?: Shown(block, place, cutBy, scale)).also { it.write(onGround = true) }
            }
        }.awaitAll()
        val written = shown.map { it.write(onGround = true) }
        // Any writer can tell
        val needing = Writers(font, scale).of(LetterStyle.REGULAR, text = "")
            .needingBoxes(written, shown.map { it.place }).map(shown::get)
        needing.map { async { it.write(onGround = false) } }.awaitAll()
        val hidden = shown.count { it.write(onGround = it !in needing).isHidden }
        if (hidden >
            0
        ) {
            logcat(LogPriority.DEBUG) { "Overlay: no room of their own for $hidden of ${shown.size} blocks" }
        }
        Plan(blocks, pageWidth, font, shown, needing.toSet())
    }

    /** Has the original of each block ready for a tap on it: a long one takes 0.1 s. */
    private fun layOutOriginals(plan: Plan) {
        val writers = Writers(plan.font, plan.inOrder.firstOrNull()?.scale ?: return)
        plan.inOrder.forEach { it.write(it.block.sourceText, onGround = false, writers) }
    }

    private fun isOnScreen(shown: Shown): Boolean {
        val written = shown.writtenText()
        val bounds = RectF().also { shown.outline.computeBounds(it, true) }
        if (written.onGround) {
            val corners = written.frame.corners
            for (i in corners.indices step 2) bounds.union(corners[i], corners[i + 1])
        }
        return bounds.right * pageZoom + pageLeft >= 0 && bounds.bottom * pageZoom + pageTop >= 0 &&
            bounds.left * pageZoom + pageLeft <= width && bounds.top * pageZoom + pageTop <= height
    }

    /**
     * What stands in [block]: a selected one reveals the original instead of the
     * translation; an untranslated one (original-first mode) always shows it.
     */
    private fun textOf(block: TranslatedBlock): String =
        if (block === selectedBlock) block.sourceText else block.shownText

    private val TranslatedBlock.shownText get() = translatedText.ifBlank { sourceText }

    /** What stands in the block now, laid out. A selected one has its box, whatever it stands on. */
    private fun Shown.writtenText(): WrittenText {
        val onGround = !needsBox && block !== selectedBlock
        return write(textOf(block), onGround, Writers(plan?.font ?: font, scale))
    }

    /** What [shown]'s text is drawn in: what it was laid out in, not what was chosen since. */
    private fun typefaceOf(shown: Shown): Typeface =
        fonts.of(plan?.font ?: font, shown.block.style, textOf(shown.block))

    private fun isDark(colour: Int): Boolean = Luma.of(colour) < DARK_GROUND

    /** Outside a bubble with only its letters painted out. A selected one has its box. */
    private val Shown.isOnSmoothGround get() = !place.inBubble && patch != null && block !== selectedBlock

    /** Paints the original's letters over in their ground's colours, when the translation goes without a box. */
    private fun paintLettersOut(canvas: Canvas, shown: Shown) {
        if (shown.isOnSmoothGround) shown.patch?.let { canvas.drawBitmap(it.bitmap, null, it.where, patchPaint) }
        val plain = shown.block.plain?.takeIf { shown.writtenText().onGround } ?: return
        val letters = shown.letters ?: return
        canvas.drawBitmap(letters.bitmap, null, letters.where, groundPaint.apply { color = plain.colour })
    }

    /**
     * Draws one translation, opaque, on a canvas in the plan's pixels: in a
     * bubble its inside painted in its own colour, the drawn outline and what is
     * drawn in it left showing; outside one a box, turned along a text that
     * leans, or on plain and on smooth ground nothing, its letters being painted out already
     * ([paintLettersOut]). The box keeps clear of the bubbles over it.
     */
    private fun drawBlock(canvas: Canvas, shown: Shown) {
        val block = shown.block
        val frame = shown.place.frame
        val isSelected = block === selectedBlock
        val ground = block.ground?.takeIf { !isSelected }
        val fill = when {
            isSelected -> selectedBoxPaint
            ground != null -> groundPaint.apply { color = ground }
            else -> boxPaint
        }
        val written = shown.writtenText()
        val fitted = written.fitted
        val plain = block.plain?.takeIf { written.onGround }
        // Not inside withSave: there `density` is the canvas's own, 0
        val radius = 3 * density / pageZoom
        val gap = 2 * density
        canvas.withSave {
            shown.shapesOver.forEach { clipOutPath(it) }
            if (shown.place.inBubble) {
                shown.outside?.let { drawBitmap(it.bitmap, null, it.where, patchPaint) }
                fillBubble(this, shown, written, fill)
                // The bubble's own outline frames it; only a guess gets a border
                if (!block.confident) drawPath(shown.outline, uncertainBorderPaint)
            }
            with(written.frame) {
                rotate(angle, centreX, centreY)
                translate(centreX - width / 2, centreY - height / 2)
            }
            if (written.onGround) {
                if (!block.confident) {
                    // Round the box it would have, and the text wherever that reaches past it
                    val x = (written.frame.width - frame.width) / 2
                    val y = (written.frame.height - frame.height) / 2
                    val around = RectF(x, y, x + frame.width, y + frame.height)
                    written.textBounds?.let { (left, top, right, bottom) ->
                        around.union(left - gap, top - gap, right + gap, bottom + gap)
                    }
                    drawRoundRect(around, radius, radius, uncertainBorderPaint)
                }
            } else if (shown.isOnSmoothGround) {
                if (!block.confident) {
                    drawRoundRect(0f, 0f, frame.width, frame.height, radius, radius, uncertainBorderPaint)
                }
            } else if (!shown.place.inBubble) {
                drawRoundRect(0f, 0f, frame.width, frame.height, radius, radius, fill)
                val border = if (block.confident) borderPaint else uncertainBorderPaint
                drawRoundRect(0f, 0f, frame.width, frame.height, radius, radius, border)
            }
            if (fitted == null) return@withSave
            textPaint.typeface = typefaceOf(shown)
            textPaint.textSize = fitted.size
            textPaint.textScaleX = fitted.narrow
            textPaint.color = when {
                plain != null -> if (plain.isDark) Color.WHITE else TEXT_COLOUR
                shown.isOnSmoothGround -> if (block.patch?.isTextLight == true) Color.WHITE else TEXT_COLOUR
                ground != null && isDark(ground) -> Color.WHITE
                else -> TEXT_COLOUR
            }
            if (isSelected) drawPhraseHighlight(this, fitted)
            val middle = (textPaint.ascent() + textPaint.descent()) / 2
            for (line in fitted.lines) {
                drawText(line.text, line.centre - line.width / 2, line.top + fitted.lineHeight / 2 - middle, textPaint)
            }
        }
    }

    /**
     * Paints a bubble's inside with [fill], all but what is drawn in it and not under its lines. Where the inside is
     * not one colour only the letters are painted out.
     */
    private fun fillBubble(canvas: Canvas, shown: Shown, written: WrittenText, fill: Paint) {
        if (shown.patch != null && shown.block !== selectedBlock) {
            canvas.drawBitmap(shown.patch.bitmap, null, shown.patch.where, patchPaint)
            return
        }
        val drawings = shown.drawings
        if (drawings == null) {
            canvas.drawPath(shown.outline, fill)
            return
        }
        // On a layer of its own, so that taking the drawings out of the paint leaves the page under them
        val bounds = RectF().also { shown.outline.computeBounds(it, true) }
        val layer = canvas.saveLayer(bounds, null)
        canvas.drawPath(shown.outline, fill)
        canvas.drawBitmap(drawings.bitmap, null, drawings.where, leavingPaint)
        canvas.restoreToCount(layer)
        if (!written.overDrawings || written.fitted == null) return
        val gap = 2 * density
        val left = shown.place.frame.run { centreX - width / 2 }
        val top = shown.place.frame.run { centreY - height / 2 }
        canvas.withSave {
            clipPath(shown.outline)
            for (line in written.fitted.lines) {
                val from = left + line.centre - line.width / 2 - gap
                val row = top + line.top
                drawRect(from, row, from + line.width + 2 * gap, row + written.fitted.lineHeight, fill)
            }
        }
    }

    /** Marks the picked words. [textPaint] has [fitted]'s size and typeface. */
    private fun drawPhraseHighlight(canvas: Canvas, fitted: FittedText) {
        if (phraseStart < 0 || phraseEnd <= phraseStart) return
        for (line in fitted.lines) {
            val from = maxOf(phraseStart, line.start) - line.start
            val to = minOf(phraseEnd, line.end) - line.start
            if (from >= to) continue
            val left = line.centre - line.width / 2
            val radius = 2 * density / pageZoom
            canvas.drawRoundRect(
                left + textPaint.measureText(line.text, 0, from),
                line.top,
                left + textPaint.measureText(line.text, 0, to),
                line.top + fitted.lineHeight,
                radius,
                radius,
                phrasePaint,
            )
        }
    }

    private val fitReport = if (isDebugBuildType) TextFitReport() else null
    private val logFit = Runnable {
        fitReport?.log(
            drawn.map { shown ->
                TextFitReport.Block(
                    text = textOf(shown.block),
                    place = shown.place,
                    written = shown.writtenText(),
                    lettering = shown.block.lettering * shown.scale,
                    mayWrite = { x, y ->
                        val free = shown.block.plain?.free ?: shown.block.patch?.room
                        free?.at((x / shown.scale).toInt(), (y / shown.scale).toInt()) == true
                    },
                )
            },
            density,
        )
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
        val pageX = (x - pageLeft) / pageZoom
        val pageY = (y - pageTop) / pageZoom
        return drawn.lastOrNull { shown ->
            val (inX, inY) = shown.place.frame.toFrame(pageX, pageY)
            val isInPlace = inX in 0f..shown.place.frame.width && inY in 0f..shown.place.frame.height
            // On plain or smooth ground the text may reach past the block's own box
            isInPlace || shown.writtenText().let { written ->
                val (left, top, right, bottom) = written.textBounds ?: return@let false
                val (textX, textY) = written.frame.toFrame(pageX, pageY)
                textX in left..right && textY in top..bottom
            }
        }?.let { TouchTarget.Block(it.block) }
    }

    /**
     * The word of the selected block's text at a touch; null when the touch
     * misses the text (padding, gaps between lines).
     */
    private fun wordRangeAt(viewX: Float, viewY: Float): IntRange? {
        val shown = drawn.firstOrNull { it.block === selectedBlock } ?: return null
        val text = textOf(shown.block)
        val written = shown.writtenText()
        val fitted = written.fitted ?: return null
        val (x, y) = written.frame.toFrame((viewX - pageLeft) / pageZoom, (viewY - pageTop) / pageZoom)
        val line = fitted.lines.firstOrNull { y >= it.top && y < it.top + fitted.lineHeight } ?: return null
        textPaint.typeface = typefaceOf(shown)
        textPaint.textSize = fitted.size
        textPaint.textScaleX = fitted.narrow
        val within = x - (line.centre - line.width / 2)
        val before = (1..line.end - line.start).count { textPaint.measureText(line.text, 0, it) <= within }
        var offset = line.start + before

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

    /** Whether the tap that [event] is of was taken here, so that it does nothing else on the page. */
    fun hasTakenTap(event: MotionEvent): Boolean = event.downTime == takenTapDownTime

    /** Gives the touch to the page from its start on, [event] being the one that showed it is no tap. */
    private fun handOver(event: MotionEvent) {
        val down = downEvent ?: return
        downTarget = null
        isHandedOver = true
        // From here on the page's view says itself whether the pager may take the touch
        if (viewBehind != null) parent?.requestDisallowInterceptTouchEvent(false)
        passBehind(down)
        passBehind(event)
    }

    private fun passBehind(event: MotionEvent) {
        val view = viewBehind?.invoke() ?: return
        val moved = MotionEvent.obtain(event)
        moved.offsetLocation((left - view.left).toFloat(), (top - view.top).toFloat())
        view.dispatchTouchEvent(moved)
        moved.recycle()
    }

    private fun forgetTouch() {
        downTarget = null
        downEvent?.recycle()
        downEvent = null
        isHandedOver = false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isHandedOver && event.actionMasked != MotionEvent.ACTION_DOWN) {
            passBehind(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                forgetTouch()
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                forgetTouch()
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
                downEvent = MotionEvent.obtain(event)
                downX = event.x
                downY = event.y
                // As the page's view does on a touch of its own: a quick drag would be the pager's before this view
                // has seen it move, and turn a zoomed page
                if (viewBehind != null) parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (downTarget != null && hypot(event.x - downX, event.y - downY) > touchSlop) handOver(event)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                handOver(event)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val target = downTarget ?: return false
                forgetTouch()
                if (hypot(event.x - downX, event.y - downY) > touchSlop) return true
                takenTapDownTime = event.downTime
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
                forgetTouch()
                return false
            }
        }
        return downTarget != null
    }

    companion object {
        private val TEXT_COLOUR = 0xFF1A1A1A.toInt()
        private const val TEXT_FLAGS = Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG

        /** Texts are measured at this size and scaled: a font's widths are linear. */
        private const val MEASURED_SIZE = 100f
        private const val CLOSE_RADIUS_DP = 12f

        private const val FIT_REPORT_DELAY_MS = 700L

        /** Grey level under which a bubble's text is white. */
        private const val DARK_GROUND = 128

        private const val ICON_SCALE = 0.62f
        private const val SPIN_PERIOD_MS = 1000L
        private const val SPIN_SWEEP_DEGREES = 100f
    }
}
