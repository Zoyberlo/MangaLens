package mihon.feature.translate

import kotlin.math.max
import kotlin.math.min

/**
 * What of the picture round a [selection] is worth reading. The picture reaches
 * well past the selection, so that a block it touches is found whole, and most
 * lines out there belong to other blocks, which are dropped in the end: on the
 * screens of a long strip a third of all. Worth it are the [lines] the selection
 * touches, and from line to line those near enough to be of one block with them.
 * With no selection everything is.
 *
 * Pure; covered by `SelectionReachTest`.
 */
class SelectionReach(private val selection: TextBox?, private val lines: List<TextBox>) {

    private val within = BooleanArray(lines.size) { isTouched(lines[it]) }

    init {
        val waiting = ArrayDeque(lines.indices.filter { within[it] })
        while (waiting.isNotEmpty()) {
            val line = lines[waiting.removeFirst()]
            for (other in lines.indices) {
                if (within[other] || !areNear(line, lines[other])) continue
                within[other] = true
                waiting += other
            }
        }
    }

    /** Whether the line with this index is worth reading. */
    operator fun contains(line: Int): Boolean = within[line]

    /** The same of a [box] that may be a line nobody found yet. */
    fun reaches(box: TextBox): Boolean =
        isTouched(box) || lines.indices.any { within[it] && areNear(lines[it], box) }

    private fun isTouched(box: TextBox) = selection == null || selection.intersects(box)

    /** Further apart than any two lines the layout joins, whichever way they run. */
    private fun areNear(a: TextBox, b: TextBox): Boolean {
        val size = max(min(a.width, a.height), min(b.width, b.height))
        val across = max(a.left, b.left) - min(a.right, b.right)
        val down = max(a.top, b.top) - min(a.bottom, b.bottom)
        return max(across, down) <= size * REACH && min(across, down) <= size
    }

    private companion object {
        /** In the larger one's height: `OcrLayout` joins rows of one bubble 2.2 apart. */
        const val REACH = 2.5
    }
}
