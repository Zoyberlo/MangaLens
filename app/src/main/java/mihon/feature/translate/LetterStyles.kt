package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/** How a translation is lettered, after the original: shouting is bold there, a thought leans. */
enum class LetterStyle(val isBold: Boolean, val isItalic: Boolean) {
    REGULAR(isBold = false, isItalic = false),
    BOLD(isBold = true, isItalic = false),
    ITALIC(isBold = false, isItalic = true),
    BOLD_ITALIC(isBold = true, isItalic = true),
    ;

    companion object {
        fun of(isBold: Boolean, isItalic: Boolean) = entries.first { it.isBold == isBold && it.isItalic == isItalic }
    }
}

/** What a text's letters look like: [weight], how thick their strokes are for their height; [slant] in degrees. */
class LetterLook(val weight: Float, val slant: Float)

/**
 * The [LetterStyle] of each block, by its own letters against the page's. The
 * measures and the rule were tried on 1,620 bubbles (`decisions.md`). Pure;
 * covered by `LetterStylesTest`, and by `LetterStylesPagesTest` on pages.
 */
internal object LetterStyles {

    /**
     * A block as the rule sees it. [look]: null when its letters could not be measured. [stems]: how many of its
     * [letters] have an upright stroke; the others say nothing of a slant.
     */
    class Block(val look: LetterLook?, val letters: Int, val isInBubble: Boolean, val stems: Int = letters)

    /** For the blocks [kept] of [lines], in the order of [grounds]. */
    fun of(
        lines: List<TextItem>,
        layout: SelectionLayout,
        grounds: List<BlockGrounds.Block>,
        page: BlockGrounds.Page,
    ): List<LetterStyle> {
        // Two lines of a block tell its style as well as four; four are for a page of a few blocks
        val most = (LINES_A_PAGE / max(1, grounds.size)).coerceIn(MIN_LINES, MAX_LINES)
        return of(
            SideBySide.map(grounds) { ground ->
                val block = layout.blocks[ground.index]
                Block(
                    look = lookOf(block.members.map(lines::get), most, page),
                    letters = block.text.count(Char::isLetter),
                    isInBubble = ground.bubble != null,
                    stems = block.text.count { it in WITH_STEM },
                )
            },
        )
    }

    /**
     * The rule. What is usual on a page is what its bubbles of more than a few
     * letters have: some titles are lettered in slanted capitals all through, and
     * that is no thought.
     */
    fun of(blocks: List<Block>): List<LetterStyle> {
        val usual = blocks.filter { it.isInBubble && it.letters > FEW_LETTERS }.mapNotNull { it.look }
            .takeIf { it.size >= ENOUGH_BLOCKS }
        val weight = usual?.let { looks -> medianOf(looks.map { it.weight }) } ?: USUAL_WEIGHT
        val slant = usual?.let { looks -> medianOf(looks.map { it.slant }) } ?: 0f
        return blocks.map { block ->
            val look = block.look ?: return@map LetterStyle.REGULAR
            LetterStyle.of(
                isBold = look.weight >= BOLD * weight,
                isItalic = look.slant >= LEANING && look.slant >= slant + MORE_LEANING && block.stems >= MIN_STEMS,
            )
        }
    }

    /** The look of a block's [lines]: the middle of the looks of the [most] widest ones. */
    private fun lookOf(lines: List<TextItem>, most: Int, page: BlockGrounds.Page): LetterLook? {
        val region = with(page.luma) { TextBox(left, top, right, bottom) }
        return lookOf(
            lines.filter(::isLettering).sortedByDescending { it.box.width }.take(most)
                .mapNotNull { line -> pictureOf(line, region, page) },
        )
    }

    /** Whether [line] has a few Latin letters: the measures mean nothing on others, nor on one that runs down the page. */
    private fun isLettering(line: TextItem): Boolean =
        line.text.count { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN } >= MIN_LETTERS &&
            line.box.height >= MIN_HEIGHT && line.box.height <= MAX_UPRIGHT * line.box.width

    /** [line] cut out of the [page], laid flat when it leans: that is no slant of its letters. */
    private fun pictureOf(line: TextItem, region: TextBox, page: BlockGrounds.Page): Pixels? {
        val corners = line.corners?.takeIf { abs(line.angle) >= MIN_LEAN }
        val room = if (corners != null) line.box.height else max(MIN_ROOM, (ROOM * line.box.height).toInt())
        val around = with(line.box) { TextBox(left - room, top - room, right + room, bottom + room) }
            .within(region) ?: return null
        val picture = page.read(around)
        if (corners == null) return picture
        val inside = corners.mapIndexed { index, at -> at - if (index % 2 == 0) around.left else around.top }
        return picture.straightened(inside, side = ROOM, above = ROOM)
    }

    private fun TextBox.within(other: TextBox): TextBox? =
        TextBox(max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom))
            .takeIf { it.width > 0 && it.height > 0 }

    /** The look of a text of these [lines], each cut out of the page with a little room. */
    fun lookOf(lines: List<Pixels>): LetterLook? {
        val looks = lines.mapNotNull(::lookOf).ifEmpty { return null }
        return LetterLook(medianOf(looks.map { it.weight }), medianOf(looks.map { it.slant }))
    }

    private fun lookOf(line: Pixels): LetterLook? {
        val scale = max(1, (HEIGHT / max(MIN_HEIGHT, line.height)).roundToInt())
        val width = line.width * scale
        val height = line.height * scale
        val grey = enlarged(IntArray(line.pixels.size) { Luma.of(line.pixels[it]) }, line.width, line.height, scale)
        val ink = inkOf(grey, width, height)

        // Its letters: no marks, no outline, nothing the picture's ends cut
        val pieces = Masks.pieces(ink, width, height)
        val letters = pieces.boxes.map { box ->
            box.height > SHORTEST * height && box.height < TALLEST * height && box.width < WIDEST * height &&
                box.left > 0 && box.right < width
        }
        if (letters.count { it } < MIN_LETTERS) return null
        val size = medianOf(pieces.boxes.filterIndexed { index, _ -> letters[index] }.map { it.height.toFloat() })
        val isLetter = BooleanArray(ink.size) { pieces.of[it] >= 0 && letters[pieces.of[it]] }

        val stroke = strokeOf(isLetter, width, height) ?: return null
        return LetterLook(stroke / size, slantOf(isLetter, width, height))
    }

    /** How thick the strokes of [letters] are: twice the distance to the ground along their middles. */
    private fun strokeOf(letters: BooleanArray, width: Int, height: Int): Float? {
        val ground = BooleanArray(letters.size) { !letters[it] }
        val away = Masks.distances(ground, width, height, edgeCounts = false)
        val middles = IntArray(letters.size)
        var count = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val here = away[y * width + x]
                if (here <= THINNEST) continue
                if (isTop(away, x, y, width, height)) middles[count++] = here
            }
        }
        if (count < MIN_MIDDLES) return null
        middles.sort(0, count)
        return (middles[(count - 1) / 2] + middles[count / 2]).toFloat() / Masks.PIXEL
    }

    /** Whether none of the pixels round ([x], [y]) is further [away] from the ground. */
    private fun isTop(away: IntArray, x: Int, y: Int, width: Int, height: Int): Boolean {
        val here = away[y * width + x] + 1
        for (ny in max(y - 1, 0)..min(y + 1, height - 1)) {
            for (nx in max(x - 1, 0)..min(x + 1, width - 1)) {
                if (away[ny * width + nx] > here) return false
            }
        }
        return true
    }

    /** The angle to which [letters] have to be sheared back for their columns to stand out sharpest. */
    private fun slantOf(letters: BooleanArray, width: Int, height: Int): Float {
        // Where each row's runs of ink begin and end, one after the other: only there do two columns differ
        val ends = IntArray(letters.size + 2 * height)
        val rows = IntArray(height + 1)
        var count = 0
        for (y in 0 until height) {
            var isInk = false
            for (x in 0..width) {
                val now = x < width && letters[y * width + x]
                if (now != isInk) ends[count++] = x
                isInk = now
            }
            rows[y + 1] = count
        }

        var best = 0
        var most = -1.0
        val steps = DoubleArray(width + 2)
        for (angle in ANGLES) {
            steps.fill(0.0)
            val lean = tan(Math.toRadians(angle.toDouble()))
            for (y in 0 until height) {
                val shift = lean * (y - height / 2.0)
                val whole = floor(shift).toInt()
                val part = shift - whole
                var up = 1.0
                for (i in rows[y] until rows[y + 1]) {
                    val to = (ends[i] + whole).coerceIn(0, width)
                    steps[to] += up * (1 - part)
                    steps[to + 1] += up * part
                    up = -up
                }
            }
            // Not at the picture's ends, where letters are cut off
            var sharpness = 0.0
            for (x in 1 until width) sharpness += steps[x] * steps[x]
            if (sharpness > most) {
                most = sharpness
                best = angle
            }
        }
        return best.toFloat()
    }

    /** What of a line is ink: dark on light or light on dark, as its edge says, parted where the two are furthest apart. */
    private fun inkOf(grey: IntArray, width: Int, height: Int): BooleanArray {
        val level = levelBetween(grey)
        val edge = IntArray(2 * (width + height))
        var count = 0
        for (x in 0 until width) {
            edge[count++] = grey[x]
            edge[count++] = grey[(height - 1) * width + x]
        }
        for (y in 0 until height) {
            edge[count++] = grey[y * width]
            edge[count++] = grey[y * width + width - 1]
        }
        edge.sort()
        val isDark = edge[count / 2] > level
        return BooleanArray(grey.size) { if (isDark) grey[it] < level else grey[it] > level }
    }

    /** The grey level that parts [grey] into the two most different halves (Otsu). */
    private fun levelBetween(grey: IntArray): Int {
        val counts = IntArray(256)
        for (level in grey) counts[level]++
        val total = grey.size.toDouble()
        val sum = counts.indices.sumOf { it.toDouble() * counts[it] }
        var below = 0.0
        var sumBelow = 0.0
        var best = 0
        var most = -1.0
        for (level in counts.indices) {
            below += counts[level]
            if (below == 0.0) continue
            if (below == total) break
            sumBelow += level.toDouble() * counts[level]
            val apart = sumBelow / below - (sum - sumBelow) / (total - below)
            val between = below * (total - below) * apart * apart
            if (between > most) {
                most = between
                best = level
            }
        }
        return best
    }

    /** [grey] [scale] times as large each way, by OpenCV's bicubic filter, which the thresholds were measured with. */
    private fun enlarged(grey: IntArray, width: Int, height: Int, scale: Int): IntArray {
        if (scale == 1) return grey
        val shares = Array(scale) { step ->
            val part = ((step + 0.5f) / scale - 0.5f).let { if (it < 0) it + 1 else it }
            floatArrayOf(cubic(1 + part), cubic(part), cubic(1 - part), cubic(2 - part))
        }

        // Of the four pixels a new one is mixed from, the first, [size] pixels being all there are
        fun first(at: Int) = at / scale - if (at % scale + 0.5f < scale / 2f) 2 else 1
        fun fours(size: Int) = IntArray(4 * size * scale) { (first(it / 4) + it % 4).coerceIn(0, size - 1) }

        val stride = width * scale
        val across = fours(width)
        val wide = FloatArray(stride * height)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until stride) {
                val share = shares[x % scale]
                wide[y * stride + x] = share[0] * grey[row + across[4 * x]] + share[1] * grey[row + across[4 * x + 1]] +
                    share[2] * grey[row + across[4 * x + 2]] + share[3] * grey[row + across[4 * x + 3]]
            }
        }
        val down = fours(height)
        val large = IntArray(stride * height * scale)
        for (y in 0 until height * scale) {
            val (above, upper, lower, below) = shares[y % scale]
            val (first, second, third, fourth) = IntArray(4) { down[4 * y + it] * stride }
            for (x in 0 until stride) {
                val level = above * wide[first + x] + upper * wide[second + x] + lower * wide[third + x] +
                    below * wide[fourth + x]
                large[y * stride + x] = (level + 0.5f).toInt().coerceIn(0, 255)
            }
        }
        return large
    }

    private fun cubic(x: Float): Float =
        if (x <= 1) {
            ((SHARPNESS + 2) * x - (SHARPNESS + 3)) * x * x + 1
        } else {
            ((SHARPNESS * x - 5 * SHARPNESS) * x + 8 * SHARPNESS) * x - 4 * SHARPNESS
        }

    private fun medianOf(values: List<Float>): Float {
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    }

    // The rule
    private const val FEW_LETTERS = 8
    private const val ENOUGH_BLOCKS = 4
    private const val USUAL_WEIGHT = 0.157f
    private const val BOLD = 1.35f
    private const val LEANING = 12f
    private const val MORE_LEANING = 8f

    /** Of "WOW", "YES" and "MOM," in upright letters the strokes lean too. M's do in most comic fonts. */
    private const val WITH_STEM = "BDEFHIJKLNPRTUbdfhijklmnpqrtu"
    private const val MIN_STEMS = 2

    // The lines measured
    private const val LINES_A_PAGE = 48
    private const val MIN_LINES = 2
    private const val MAX_LINES = 4
    private const val MIN_LETTERS = 3
    private const val MIN_HEIGHT = 10
    private const val MAX_UPRIGHT = 1.2f
    private const val MIN_ROOM = 2
    private const val ROOM = 0.12f

    /** From so many degrees on a line is laid flat, as for its reading. */
    private const val MIN_LEAN = 3f

    /** Lines are enlarged to about so many pixels: below, a stroke is two or three of them. */
    private const val HEIGHT = 64f
    private const val SHARPNESS = -0.75f

    // A letter against its line's height
    private const val SHORTEST = 0.35f
    private const val TALLEST = 0.98f
    private const val WIDEST = 1.6f

    /** In thousandths of a pixel, as [Masks.distances] has them. */
    private const val THINNEST = 800
    private const val MIN_MIDDLES = 20

    private val ANGLES = 0..24 step 4
}
