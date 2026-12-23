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
        fun holds(boxes: List<TextBox>, index: Int, by: Int): Boolean {
            val x = area.left + index % width
            val y = area.top + index / width
            return boxes.any { x >= it.left - by && x < it.right + by && y >= it.top - by && y < it.bottom + by }
        }
        val close = max(1, (CLOSE * lettering).toInt())
        val round = levels.indices.filter {
            holds(lines, it, reach) && !holds(lines, it, close) && !holds(others, it, close)
        }
        if (round.size < MIN_ROUND) return null
        val ground = round.map { levels[it] }.sorted()[round.size / 2]
        if (ground >= DARK) return null

        val isLight = BooleanArray(levels.size) { levels[it] - ground >= CONTRAST }
        val inLines = levels.indices.filter { holds(lines, it, 0) }
        val light = inLines.count { isLight[it] }
        // Dark letters with a light rim: as much dark is shut in by the light as there is light
        val filled = Masks.filled(isLight, width, height)
        val shutIn = inLines.count { filled[it] && !isLight[it] }
        val share = light.toDouble() / inLines.size
        val rimmed = if (light == 0) 0.0 else shutIn.toDouble() / light
        if (share !in MIN_LIGHT..MAX_LIGHT || rimmed > MAX_SHUT_IN) return null

        // The middle colour round the text, no lighter than white text needs
        val near = round.filter { levels[it] < DARK }
        val channels = SHIFTS.map { shift -> near.map { pixels[it] shr shift and 0xFF }.sorted()[near.size / 2] }
        val level = Luma.of((channels[0] shl 16) or (channels[1] shl 8) or channels[2])
        val dim = if (level > MAX_LEVEL) MAX_LEVEL.toDouble() / level else 1.0
        return channels.zip(SHIFTS).fold(0xFF shl 24) { colour, (channel, shift) ->
            colour or ((channel * dim).toInt() shl shift)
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
