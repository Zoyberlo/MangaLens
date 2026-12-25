package mihon.feature.translate

import mihon.feature.translate.debug.ExpectedBlock
import mihon.feature.translate.debug.TranslationTrace
import mihon.feature.translate.debug.toTextBox

/**
 * Replays the pure part of an area translation on a captured fixture, and
 * scores it against the blocks written down by hand.
 * Spec: `.agent/specs/translation-regression-set.md`.
 *
 * Recognition and translation are not replayed: the fixture holds their
 * output. What runs again is [OcrLayout.layOut] (dedupe, merge, the selection
 * and letters filters, the block cap), the dictionary repair, and the echo
 * filter, which uses the translation captured for the same text, or the one
 * [replay]'s `translationOf` gives.
 */
object FixtureReplay {

    /** A block the replay built: its lines in reading order, its text, and why it was dropped. */
    data class Block(val lines: List<Int>, val text: String, val dropped: String?)

    fun replay(
        trace: TranslationTrace,
        isWord: ((String) -> Boolean)?,
        translationOf: ((String) -> String?)? = null,
    ): List<Block> {
        check(trace.readingsVersion == LineScores.READINGS_VERSION) {
            "${trace.title}: readings of version ${trace.readingsVersion}, the recognizers are version " +
                "${LineScores.READINGS_VERSION}. Read the page images again: .agent/processes/verify.md"
        }
        // The bubble data is a cache of the detector: grouping by another
        // version's output would score a detector that no longer exists
        check(trace.bubbleVersion == BubbleDetector.VERSION) {
            "${trace.title}: bubble data from detector version ${trace.bubbleVersion}, the detector is " +
                "version ${BubbleDetector.VERSION}. Rewrite it from the page images: .agent/processes/verify.md"
        }
        val language = TranslationSourceLanguage.valueOf(trace.language)
        val layout = OcrLayout.layOut(
            trace.lines.map {
                TextItem(
                    it.text,
                    it.area.toTextBox(),
                    it.corners,
                    isDoubtful = it.doubtful == true,
                    cutFrom = it.cutFrom?.toTextBox(),
                    isByRegion = it.detector == true,
                )
            },
            language,
            trace.selection.toTextBox(),
            trace.ink(),
            isStrip = RegionReader.stripWidth(trace.imageWidth, trace.imageHeight) != null,
            sounds = RegressionSet.costs.sounds,
            isWord = RegressionSet.words::contains,
            isFramed = { box -> trace.clusters.any { it.framed == true && it.box.toTextBox() == box } },
        )
        val captured = trace.clusters.associateBy { it.repaired ?: it.text }
        val translation = translationOf ?: { text: String -> captured[text]?.translation }
        val check = isWord.takeIf { trace.repair }
        return layout.blocks.mapIndexed { index, block ->
            layout.skipped[index]?.let { return@mapIndexed Block(block.members, block.text, it) }
            val text = check
                ?.let { OcrText.repairLetterConfusions(OcrText.repairDigitConfusions(block.text, it), it) }
                ?: block.text
            val confident = isWord == null || OcrText.unknownWordRatio(text, isWord) <= OcrText.MAX_UNKNOWN_WORDS
            val dropped = translation(text)?.let { OcrText.echoDropReason(text, it, confident) }
            Block(block.members, text, dropped)
        }
    }

    /** One expected block's outcome. */
    data class BlockScore(val index: Int, val expected: ExpectedBlock, val grouped: Boolean, val textMatch: Double)

    data class PageScore(
        val name: String,
        val title: String,
        val blocks: List<BlockScore>,
        /** Kept blocks made only of lines no expected block names: noise a reader would see. */
        val extra: List<Block>,
        /** Whether the replay rebuilt exactly the blocks the device made. */
        val matchesCapture: Boolean,
    ) {
        val grouped get() = blocks.count { it.grouped }
        val textMatch get() = blocks.map { it.textMatch }.average().takeUnless { it.isNaN() } ?: 1.0

        /** Blocks failing with no defect to explain them: these fail the build. */
        val unexpected get() = blocks.filter { !it.grouped && it.expected.knownFailure == null }

        /** Known failures that pass now: their marker can go. */
        val nowPassing get() = blocks.filter { it.grouped && it.expected.knownFailure != null }
    }

    fun score(name: String, trace: TranslationTrace, isWord: ((String) -> Boolean)?): PageScore {
        val replayed = replay(trace, isWord)
        // Skipped by the layout step means never translated; dropped as an
        // echo depends on what the provider said, so it still counts as grouped
        val laidOut = replayed.filter { it.dropped == null || it.dropped !in LAYOUT_SKIPS }
        val blocks = trace.expected.mapIndexed { index, expected ->
            // Lines ML Kit missed are not among the expected ones, written by its lines
            val grouped = laidOut.any { block ->
                block.lines.filter { trace.lines[it].mlKit != null } == expected.lines
            }
            val closest = laidOut.filter { block -> block.lines.any { it in expected.lines } }
                .maxOfOrNull { similarity(expected.text, it.text) } ?: 0.0
            BlockScore(index, expected, grouped, closest)
        }
        val named = trace.expected.flatMap { it.lines }.toSet()
        val extra = replayed.filter { it.dropped == null && it.lines.none { line -> line in named } }
        val matchesCapture = replayed.map { it.lines to it.text } ==
            trace.clusters.map { it.lines to (it.repaired ?: it.text) }
        return PageScore(name, trace.title, blocks, extra, matchesCapture)
    }

    /** 1 for the same letters and digits in the same order, falling towards 0 with each edit. */
    fun similarity(a: String, b: String): Double {
        val x = normalize(a)
        val y = normalize(b)
        if (x.isEmpty() && y.isEmpty()) return 1.0
        return 1.0 - editDistance(x, y).toDouble() / maxOf(x.length, y.length)
    }

    private fun normalize(text: String) =
        text.uppercase().filter {
            it.isLetterOrDigit() || it == ' '
        }.split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    private fun editDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            previous = current
        }
        return previous[b.length]
    }

    fun report(pages: List<PageScore>): String = buildString {
        appendLine("Translation fixtures: grouping and text against the expected blocks")
        appendLine()
        for (page in pages) {
            append("${page.name}: ${page.grouped}/${page.blocks.size} grouped, ")
            append("text ${percent(page.textMatch)}, extra ${page.extra.size}")
            if (!page.matchesCapture) append(", replay differs from capture")
            appendLine("  (${page.title})")
            page.blocks.filter { !it.grouped }.forEach { block ->
                val why = block.expected.knownFailure?.let { "known, $it" } ?: "UNEXPECTED"
                appendLine(
                    "    block ${block.index + 1} ${block.expected.lines} not grouped ($why): ${block.expected.text}",
                )
            }
            page.nowPassing.forEach { block ->
                appendLine("    block ${block.index + 1} passes now: remove its ${block.expected.knownFailure} marker")
            }
            page.extra.forEach { appendLine("    extra ${it.lines}: ${it.text}") }
        }
        val blocks = pages.flatMap { it.blocks }
        appendLine()
        appendLine(
            "Total: ${blocks.count { it.grouped }}/${blocks.size} blocks grouped " +
                "(${percent(blocks.count { it.grouped }.toDouble() / blocks.size.coerceAtLeast(1))}), " +
                "text ${percent(blocks.map { it.textMatch }.average().takeUnless { it.isNaN() } ?: 1.0)}, " +
                "extra ${pages.sumOf { it.extra.size }}, " +
                "known failures ${blocks.count { !it.grouped && it.expected.knownFailure != null }}, " +
                "unexpected ${blocks.count { !it.grouped && it.expected.knownFailure == null }}, " +
                "pages ${pages.size}",
        )
    }

    private fun percent(value: Double) = "${(value * 100).toInt()}%"

    /** Drop reasons of the layout step: such a block is never sent for translation. */
    val LAYOUT_SKIPS = setOf("outside the selection", "no letters", "over the block limit")
}
