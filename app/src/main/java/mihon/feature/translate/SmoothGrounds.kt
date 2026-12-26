package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Text outside bubbles on ground that changes slowly, a night sky or a glowing window: only its letters go, each in the
 * colours round it ([UnevenGround.patchOf]), and the translation stands on the picture itself. A box would hide more of
 * it than the letters did. On art with lines, faces or a texture the box stays. Pure; covered by `SmoothGroundsTest`.
 */
internal object SmoothGrounds {

    /**
     * A block that would get a box: its [lines], and those of the page's [others]. [lettering]: how tall its capitals
     * are, [margin] how far its box reaches past the lines.
     */
    class Block(val lines: List<TextBox>, val others: List<TextBox>, val lettering: Int, val margin: Int)

    /**
     * What is round a block: the page without its letters, how much it changes from one place to the next, [rough], in
     * levels, and its mean [colour]. [lights]: whether a light text can be read there (true) and a dark one (false),
     * the original's first. [isClean]: only letters go, and nothing shows where they were. No [patch] is made on art.
     */
    class Ground(
        val patch: GroundPatch?,
        val box: TextBox,
        val rough: Double,
        val colour: Int,
        val lights: List<Boolean>,
        val isClean: Boolean,
    )

    /** The page under the letters of each of [blocks], null for one that keeps its box. [region]: what can be [read]. */
    fun of(blocks: List<Block>, region: TextBox, read: (TextBox) -> Pixels): List<GroundPatch?> {
        val grounds = SideBySide.map(blocks) { groundOf(it, region, read) }
        fun passes(index: Int, most: Double) =
            grounds[index]?.let { it.isClean && it.lights.isNotEmpty() && it.rough <= most } == true
        return grounds.mapIndexed { index, ground ->
            // Texts on one ground go the same way: a box beside a text without one looks like a mistake
            val group = groupOf(index, blocks, grounds).sorted()
            if (group.none { passes(it, MAX_ROUGH) } ||
                !group.all { passes(it, MAX_ROUGH_BESIDE) }
            ) {
                return@mapIndexed null
            }
            val inCommon = group.map { grounds[it]!!.lights }.reduce { all, own -> all.filter(own::contains) }
            ground?.patch?.run { GroundPatch(box, pixels, inCommon.firstOrNull() ?: ground.lights.first()) }
        }
    }

    /** The blocks near the one at [index], and near those, that stand on ground of the same colour. */
    private fun groupOf(index: Int, blocks: List<Block>, grounds: List<Ground?>): Set<Int> {
        val group = mutableSetOf(index)
        val open = ArrayDeque(group)
        while (open.isNotEmpty()) {
            val at = open.removeFirst()
            val ground = grounds[at] ?: continue
            for (other in grounds.indices) {
                val beside = grounds[other] ?: continue
                val reach = (NEAR * max(blocks[at].lettering, blocks[other].lettering)).toInt()
                val isNear = ground.box.grownBy(reach).intersects(beside.box)
                if (isNear && UnevenGround.distance(ground.colour, beside.colour) <= SAME_LEVELS && group.add(other)) {
                    open += other
                }
            }
        }
        return group
    }

    /** What [block] stands on; null when none of its letters can be told from it. */
    fun groundOf(block: Block, region: TextBox, read: (TextBox) -> Pixels): Ground? {
        val text = block.lines.reduceOrNull(TextBox::union) ?: return null
        // Half a letter round it: a large one's whole height reaches the frame of its window
        val box = text.grownBy(max(block.lettering / 2, block.margin + 1)).within(region) ?: return null
        val rim = max(1, block.lettering / 5)
        val own = block.lines.map { it.grownBy(rim) }
        val near = block.others.map { it.grownBy(rim) }.filter(box::intersects)
        val pixels = read(box).pixels
        val apart = max(2, block.lettering / 2)
        val isAway = BooleanArray(pixels.size) { index ->
            val x = box.left + index % box.width
            val y = box.top + index / box.width
            own.none { it.has(x, y) } && near.none { it.has(x, y) }
        }
        val round = roughnessOf(pixels, isAway, box.width, box.height, apart)
        if (round != null && round > SURELY_ROUGH) {
            return Ground(null, text, round, meanOf(pixels, isAway), emptyList(), isClean = false)
        }
        val outline = with(box) { listOf(left, top, right, top, right, bottom, left, bottom) }
        val whole = UnevenGround.patchOf(outline, block.lines, region, near, read = read) ?: return null
        val isOther = BooleanArray(pixels.size) { index ->
            val x = box.left + index % box.width
            val y = box.top + index / box.width
            near.any { it.has(x, y) } && own.none { it.has(x, y) }
        }
        fun indexOf(index: Int, of: TextBox): Int {
            val x = of.left + index % of.width - box.left
            val y = of.top + index / of.width - box.top
            return if (x in 0 until box.width && y in 0 until box.height) y * box.width + x else -1
        }
        // Another text's letters stay, however near
        val patch = GroundPatch(
            whole.box,
            IntArray(whole.pixels.size) { index ->
                val at = indexOf(index, whole.box)
                if (at < 0 || isOther[at]) 0 else whole.pixels[index]
            },
        )
        val without = pixels.copyOf()
        val isLeft = BooleanArray(pixels.size) { !isOther[it] }
        var lighter = 0
        for ((index, filled) in patch.pixels.withIndex()) {
            if (filled == 0) continue
            val at = indexOf(index, patch.box)
            val more = Luma.of(pixels[at]) - Luma.of(filled)
            if (abs(more) > LETTER_LEVELS) lighter += if (more > 0) 1 else -1
            without[at] = filled
            isLeft[at] = false
        }
        val rough = roughnessOf(pixels, isLeft, box.width, box.height, apart) ?: return null
        val under = text.grownBy(block.margin).within(box) ?: return null
        return Ground(
            patch = patch,
            box = text,
            rough = rough,
            colour = meanOf(pixels, isLeft),
            lights = lightsOn(without, box, under, wasLight = lighter > 0),
            isClean = takenBeside(patch, under, box, pixels) <= MAX_TAKEN * block.lettering * block.lettering &&
                stepsIn(patch, apart) <= MAX_STEPS,
        )
    }

    /**
     * How much the [patch] takes away beside the box that would be there, [under], but for soft rims: letters end where
     * the box does, and what goes further is a panel's edge, a bubble's outline or a stroke of the art.
     */
    private fun takenBeside(patch: GroundPatch, under: TextBox, box: TextBox, pixels: IntArray): Int {
        var taken = 0
        for ((index, filled) in patch.pixels.withIndex()) {
            val x = patch.box.left + index % patch.box.width
            val y = patch.box.top + index / patch.box.width
            if (filled == 0 || under.has(x, y)) continue
            val was = pixels[(y - box.top) * box.width + x - box.left]
            if (UnevenGround.distance(filled, was) > LETTER_LEVELS) taken++
        }
        return taken
    }

    /** The share of places in the [patch] that a clear step parts from those [apart]: smears of what is not ground. */
    private fun stepsIn(patch: GroundPatch, apart: Int): Double {
        val (width, height) = patch.box.width to patch.box.height
        var steps = 0
        var count = 0
        for (y in 0 until height step 2) {
            for (x in 0 until width step 2) {
                val here = patch.pixels[y * width + x]
                if (here == 0) continue
                val right = if (x + apart < width) patch.pixels[y * width + x + apart] else 0
                val below = if (y + apart < height) patch.pixels[(y + apart) * width + x] else 0
                for (there in listOf(right, below)) {
                    if (there == 0) continue
                    count++
                    if (UnevenGround.distance(here, there) > STEP_LEVELS) steps++
                }
            }
        }
        return steps.toDouble() / max(1, count)
    }

    /** By how many levels [pixels] that are [left] differ in the mean from those [apart] to the right and below. */
    private fun roughnessOf(pixels: IntArray, left: BooleanArray, width: Int, height: Int, apart: Int): Double? {
        var sum = 0L
        var count = 0
        for (y in 0 until height step 2) {
            for (x in 0 until width step 2) {
                val here = y * width + x
                if (!left[here]) continue
                if (x + apart < width && left[here + apart]) {
                    sum += UnevenGround.distance(pixels[here], pixels[here + apart])
                    count++
                }
                if (y + apart < height && left[here + apart * width]) {
                    sum += UnevenGround.distance(pixels[here], pixels[here + apart * width])
                    count++
                }
            }
        }
        return if (count < MIN_SEEN) null else sum.toDouble() / count
    }

    /** Which texts, light or dark, can be read [under] the box on the picture [without] the letters, the original's first. */
    private fun lightsOn(without: IntArray, box: TextBox, under: TextBox, wasLight: Boolean): List<Boolean> {
        val levels = IntArray(256)
        for (y in under.top until under.bottom) {
            for (x in under.left until under.right) {
                levels[Luma.of(without[(y - box.top) * box.width + x - box.left])]++
            }
        }
        fun levelAt(share: Double): Double {
            var seen = 0
            val level = levels.indices.first { level ->
                seen += levels[level]
                seen > levels.sum() * share
            }
            // As bright as it is to the eye
            return (level / 255.0).pow(2.2) + FLARE
        }
        val isLightRead =
            (1 + FLARE) / levelAt(0.5) >= LIGHT_CONTRAST && (1 + FLARE) / levelAt(1 - FEW) >= LEAST_CONTRAST
        val isDarkRead = levelAt(FEW) / (DARK_TEXT + FLARE) >= DARK_CONTRAST
        return listOf(wasLight, !wasLight).filter { if (it) isLightRead else isDarkRead }
    }

    private fun meanOf(pixels: IntArray, of: BooleanArray): Int {
        val sums = LongArray(3)
        var count = 0
        for (index in pixels.indices) {
            if (!of[index]) continue
            count++
            for (channel in 0..2) sums[channel] += (pixels[index] shr (16 - 8 * channel) and 0xFF).toLong()
        }
        return sums.fold(0xFF) { colour, sum -> colour shl 8 or (sum / max(1, count)).toInt() }
    }

    private fun TextBox.grownBy(by: Int) = TextBox(left - by, top - by, right + by, bottom + by)

    private fun TextBox.has(x: Int, y: Int) = x in left until right && y in top until bottom

    private fun TextBox.within(other: TextBox): TextBox? = TextBox(
        max(left, other.left),
        max(top, other.top),
        min(right, other.right),
        min(bottom, other.bottom),
    ).takeIf { it.left < it.right && it.top < it.bottom }

    /** Levels from one place to the next, half a letter away: on smooth ground, and on the same beside such a text. */
    private const val MAX_ROUGH = 11.5
    private const val MAX_ROUGH_BESIDE = 18.0

    /** Round the lines, without the ground between their letters: no use in looking closer. */
    private const val SURELY_ROUGH = 26.0

    // One ground: so many letters' heights apart, and so many levels
    private const val NEAR = 1.5
    private const val SAME_LEVELS = 48

    // Beside the box, in squares of a letter's height, and the share of steps of so many levels in what is made up
    private const val MAX_TAKEN = 0.035
    private const val MAX_STEPS = 0.013
    private const val STEP_LEVELS = 30

    private const val MIN_SEEN = 40
    private const val LETTER_LEVELS = 48

    // Contrasts as WCAG 2 has them, but for the [FEW] lightest and darkest places. By them dark text on a middling colour
    // is as good as light, to the eye it is not: so a light one, as comics have on blue, needs less
    private const val LIGHT_CONTRAST = 3.0
    private const val LEAST_CONTRAST = 2.5
    private const val DARK_CONTRAST = 4.5
    private const val FEW = 0.05
    private const val FLARE = 0.05

    /** The overlay's dark text, 0x1A. */
    private const val DARK_TEXT = 0.0066
}
