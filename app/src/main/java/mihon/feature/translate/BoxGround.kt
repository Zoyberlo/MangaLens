package mihon.feature.translate

import kotlin.math.max
import kotlin.math.min

/**
 * The colour of the box over a block outside bubbles: that of the ground where
 * the original is light lettering on a dark one, so that no white box shines
 * out of a night scene. Pure; covered by `BoxGroundTest`.
 */
internal object BoxGround {

    /**
     * For a block's [lines] with capitals [lettering] pixels tall: a dark colour
     * (ARGB, opaque) that white text can be read on, or null for a white box.
     * [others]: the page's other lines. [region]: what of the page [read] can give
     * the pixels of.
     */
    fun of(
        lines: List<TextBox>,
        others: List<TextBox>,
        lettering: Int,
        region: TextBox,
        read: (TextBox) -> Pixels,
    ): Int? {
        if (lines.isEmpty()) return null
        val box = lines.reduce(TextBox::union)
        val reach = max(2, (REACH * lettering).toInt())
        val area = TextBox(
            max(region.left, box.left - reach),
            max(region.top, box.top - reach),
            min(region.right, box.right + reach),
            min(region.bottom, box.bottom + reach),
        )
        if (area.width <= 0 || area.height <= 0) return null
        val width = area.width
        val height = area.height
        val pixels = read(area).pixels
        val levels = IntArray(pixels.size) { Luma.of(pixels[it]) }
        fun mark(mask: BooleanArray, boxes: List<TextBox>, by: Int, value: Boolean) {
            for (each in boxes) {
                val from = max(each.left - by, area.left) - area.left
                val to = min(each.right + by, area.right) - area.left
                if (from >= to) continue
                for (y in max(each.top - by, area.top) - area.top until min(each.bottom + by, area.bottom) - area.top) {
                    mask.fill(value, y * width + from, y * width + to)
                }
            }
        }
        val close = max(1, (CLOSE * lettering).toInt())
        val round = BooleanArray(levels.size)
        mark(round, lines, reach, true)
        mark(round, lines, close, false)
        mark(round, others, close, false)
        val counts = IntArray(256)
        for (index in round.indices) if (round[index]) counts[levels[index]]++
        if (counts.sum() < MIN_ROUND) return null
        val ground = middleOf(counts)
        if (ground >= DARK) return null

        val isLight = BooleanArray(levels.size) { levels[it] - ground >= CONTRAST }
        val inLines = BooleanArray(levels.size).also { mark(it, lines, 0, true) }
        val light = inLines.indices.count { inLines[it] && isLight[it] }
        // Dark letters with a light rim: as much dark is shut in by the light as there is light
        val filled = Masks.filled(isLight, width, height)
        val shutIn = inLines.indices.count { inLines[it] && filled[it] && !isLight[it] }
        val share = light.toDouble() / inLines.count { it }
        val rimmed = if (light == 0) 0.0 else shutIn.toDouble() / light
        if (share !in MIN_LIGHT..MAX_LIGHT || rimmed > MAX_SHUT_IN) return null

        // The middle colour round the text, no lighter than white text needs
        val channels = SHIFTS.map { shift ->
            val shades = IntArray(256)
            for (index in round.indices) {
                if (round[index] && levels[index] < DARK) shades[pixels[index] shr shift and 0xFF]++
            }
            middleOf(shades)
        }
        val level = Luma.of((channels[0] shl 16) or (channels[1] shl 8) or channels[2])
        val dim = if (level > MAX_LEVEL) MAX_LEVEL.toDouble() / level else 1.0
        return channels.zip(SHIFTS).fold(0xFF shl 24) { colour, (channel, shift) ->
            colour or ((channel * dim).toInt() shl shift)
        }
    }

    /** The middle one of the levels of which there are so many each. */
    private fun middleOf(counts: IntArray): Int {
        val half = counts.sum() / 2
        var seen = 0
        return counts.indexOfFirst { level ->
            seen += level
            seen > half
        }
    }

    private val SHIFTS = listOf(16, 8, 0)

    // In letter heights: how far from the lines their ground is looked at, and what is too close
    private const val REACH = 0.35
    private const val CLOSE = 0.1
    private const val MIN_ROUND = 24

    // Grey levels: of a dark ground, of light letters over it, and of the box at most
    private const val DARK = 115
    private const val CONTRAST = 80
    private const val MAX_LEVEL = 90

    // Of the lines' boxes, the light in them; and of that, the dark it shuts in
    private const val MIN_LIGHT = 0.08
    private const val MAX_LIGHT = 0.7
    private const val MAX_SHUT_IN = 0.5
}
