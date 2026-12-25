package mihon.feature.translate

/**
 * The order a page's blocks are read in, from their boxes alone: for a
 * translator that reads the page as a whole. The page is cut through the
 * widest gap no box lies in, across into rows first and else down into
 * columns, and each part likewise. Android-free; covered by `ReadingOrderTest`.
 */
object ReadingOrder {

    /** Indices into [boxes]. [rightToLeft]: as in manga, and not in a strip or a western comic. */
    fun of(boxes: List<TextBox>, rightToLeft: Boolean): List<Int> = ordered(boxes, boxes.indices.toList(), rightToLeft)

    private fun ordered(boxes: List<TextBox>, some: List<Int>, rightToLeft: Boolean): List<Int> {
        if (some.size <= 1) return some
        cut(some, { boxes[it].top }, { boxes[it].bottom })?.let { (above, below) ->
            return ordered(boxes, above, rightToLeft) + ordered(boxes, below, rightToLeft)
        }
        cut(some, { boxes[it].left }, { boxes[it].right })?.let { (left, right) ->
            val (first, second) = if (rightToLeft) right to left else left to right
            return ordered(boxes, first, rightToLeft) + ordered(boxes, second, rightToLeft)
        }
        // No gap either way: from the corner the page begins at
        return some.sortedBy { index ->
            val box = boxes[index]
            box.top + box.bottom + if (rightToLeft) -(box.left + box.right) else box.left + box.right
        }
    }

    /** [some] on both sides of the widest gap between their extents, null when there is none. */
    private fun cut(some: List<Int>, start: (Int) -> Int, end: (Int) -> Int): Pair<List<Int>, List<Int>>? {
        val sorted = some.sortedBy(start)
        var reached = end(sorted.first())
        var widest = 0
        var at = 0
        for (index in 1 until sorted.size) {
            val gap = start(sorted[index]) - reached
            if (gap > widest) {
                widest = gap
                at = index
            }
            reached = maxOf(reached, end(sorted[index]))
        }
        return if (at == 0) null else sorted.take(at) to sorted.drop(at)
    }
}
