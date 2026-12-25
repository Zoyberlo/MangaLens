package mihon.feature.translate

/**
 * Runs one of our models on the phone's graphics chip ([ChipModels]): [size] is
 * which of its input sizes; the input, made only when it is wanted, has its channels
 * last. Null when the chip can't: no such phone, not loaded yet, failed. The processor
 * does it then.
 */
fun interface ChipRun {
    fun run(size: String, input: () -> FloatArray): FloatArray?

    companion object {
        /** No chip: the processor does it all. */
        val NONE = ChipRun { _, _ -> null }
    }
}

/**
 * Both line recognizers on the graphics chip. Its models take fixed sizes only:
 * a line goes in at the size the reader on the processor gives it ([PaddleReader],
 * [OpenOcrReader]), so both read the same. Android-free, covered by `ChipLinesTest`.
 */
internal object ChipLines {

    /** The first reader's lines at once. */
    const val TOGETHER = 4

    /** So many of [width]: four of the longest at once take the chip as long as one after the other. */
    private fun togetherOf(width: Int) = if (width > 640) 1 else TOGETHER

    /** Whether the chip has a size for [line] in the first reader. */
    fun fitsFirst(line: Pixels) =
        PaddleReader.isUsable(line) && PaddleReader.filledWidthFor(line) in PaddleReader.FILLED

    /** The same for the second reader. */
    fun fitsSecond(line: Pixels) = OpenOcrReader.isUsable(line) && fitsSecond(line.width, line.height)

    fun fitsSecond(width: Int, height: Int) = OpenOcrReader.widthFor(width, height) <= MAX_SECOND_WIDTH

    /** [lines], all of them [fitsFirst], by the first reader; null for those the chip gave nothing for. */
    fun readFirst(lines: List<Pixels>, chip: ChipRun): List<LineScores?> {
        val readings = arrayOfNulls<LineScores>(lines.size)
        val bySize = lines.indices.groupBy { PaddleReader.filledWidthFor(lines[it]) }
        for ((width, indices) in bySize) {
            val together = togetherOf(width)
            for (some in indices.chunked(together)) {
                val scores = chip.run("w$width") {
                    val each = PaddleReader.HEIGHT * width * CHANNELS
                    FloatArray(together * each).also { input ->
                        some.forEachIndexed { place, line ->
                            PaddleReader.write(lines[line], width, input, place * each)
                        }
                    }
                } ?: return readings.toList()
                val steps = scores.size / together / LineScores.CLASSES
                some.forEachIndexed { place, index ->
                    val start = place * steps * LineScores.CLASSES
                    readings[index] = LineScores.fromProbabilities(steps) { step, letter ->
                        scores[start + step * LineScores.CLASSES + letter]
                    }
                }
            }
        }
        return readings.toList()
    }

    /** [lines], all of them [fitsSecond], by the second reader; null for those the chip gave nothing for. */
    fun readSecond(lines: List<Pixels>, chip: ChipRun): List<LineScores?> {
        val readings = arrayOfNulls<LineScores>(lines.size)
        // Those of one size after another: to change it costs the chip time
        for (index in lines.indices.sortedBy { widthOf(lines[it]) }) {
            val width = widthOf(lines[index])
            val scores = chip.run("w$width") { OpenOcrReader.channelsLast(lines[index], width) } ?: break
            readings[index] = LineScores.fromLogits(scores.size / LineScores.CLASSES) { step, letter ->
                scores[step * LineScores.CLASSES + letter]
            }
        }
        return readings.toList()
    }

    private fun widthOf(line: Pixels) = OpenOcrReader.widthFor(line.width, line.height)

    const val CHANNELS = 3

    /** 6% of the lines it is asked are longer. With their sizes the chip's memory would be 540 MB, not 130. */
    private const val MAX_SECOND_WIDTH = 256
}

/**
 * [lines] read by [onChip], and those not [fits]ting it by [onProcessor] meanwhile: they are few and take long, and
 * the processor has nothing else to do. It gets those too that the chip gave nothing for. [onChip] is null
 * when there is none.
 */
internal fun onChipOr(
    lines: List<Pixels>,
    fits: (Pixels) -> Boolean,
    onChip: ((List<Pixels>) -> List<LineScores?>)?,
    onProcessor: (List<Pixels>) -> List<LineScores?>,
): List<LineScores?> {
    if (onChip == null || lines.isEmpty()) return onProcessor(lines)
    val readings = arrayOfNulls<LineScores>(lines.size)
    fun read(indices: List<Int>, by: (List<Pixels>) -> List<LineScores?>) {
        if (indices.isEmpty()) return
        by(indices.map(lines::get)).forEachIndexed { place, scores -> readings[indices[place]] = scores }
    }
    val (fitting, others) = lines.indices.partition { fits(lines[it]) }
    if (others.isEmpty()) {
        read(fitting, onChip)
    } else {
        val running = SideBySide.start { read(fitting, onChip) }
        read(others, onProcessor)
        SideBySide.wait(running)
    }
    read(fitting.filter { readings[it] == null }, onProcessor)
    return readings.toList()
}
