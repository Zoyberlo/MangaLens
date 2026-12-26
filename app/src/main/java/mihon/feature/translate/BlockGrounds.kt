package mihon.feature.translate

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * What each block shown stands on: its bubble with what is drawn in it, or
 * outside one the plain ground its letters can be painted out on. Joins the
 * rules that need both the blocks and the page's pixels. Pure.
 */
internal object BlockGrounds {

    /** The page's pixels: the grey [luma] of the region read, and [read] for the colours of a part of it. */
    interface Page {
        val luma: Luma
        fun read(box: TextBox): Pixels
    }

    /**
     * A block shown, [index] into the layout's. [bubble]: its part of the shape it
     * is in, [drawings][BubbleShape.drawings] known. [boxColour]: outside one, as
     * [BoxGround] has it. [box]: round its text, with the letters its lines' boxes cut
     * ([CutLetters]). [patch]: the page under its letters, which alone are painted out: in
     * a bubble whose inside is not one colour ([UnevenGround]), and outside one on smooth ground
     * ([SmoothGrounds]). [outside]: the same for those of its letters that stand outside the bubble's shape.
     */
    class Block(
        val index: Int,
        val box: TextBox,
        val lettering: Int,
        val bubble: BubbleShape?,
        val turned: TurnedBox?,
        val plain: PlainGround?,
        val boxColour: Int? = null,
        val patch: GroundPatch? = null,
        val outside: GroundPatch? = null,
    )

    /** For the blocks [layout] keeps of [lines], in order. Without a [page] no drawing and no plain ground is known. */
    fun of(
        lines: List<TextItem>,
        layout: SelectionLayout,
        ink: PageInk,
        page: Page?,
        debug: ((String) -> Unit)? = null,
    ): List<Block> {
        val drawn = layout.drawn
        val texts = lines.mapIndexed { index, line -> line.box.takeUnless { index in drawn } }
        fun linesOf(block: Int) = layout.blocks[block].members.map(lines::get)
        val tall = page?.let {
            val shown = layout.kept.flatMap { block -> layout.blocks[block].members }
            shown.zip(SideBySide.map(shown) { line -> LetterHeights.boxOf(lines[line], page) }).toMap()
        }.orEmpty()

        fun letteringOf(block: Int, turned: TurnedBox?): Int {
            val members = layout.blocks[block].members
            return OcrLayout.lettering(linesOf(block), turned) { line -> tall[members.first { lines[it] === line }] }
        }

        // A sentence that goes on outside its shape has none: the shape covers a part of it only
        fun bubbleOf(block: Int) = layout.blocks[block].members.map(ink::bubble).distinct().singleOrNull()

        // Several utterances in one shape: a part of it for each
        val patches = ConcurrentHashMap<Int, GroundPatch>()
        val art = ConcurrentHashMap<Int, PixelMask>()
        val cutOff = ConcurrentHashMap<Int, GroundPatch>()
        // The slow looks at one block each, for all bubbles at once: the largest has most of the work
        val looks = ConcurrentLinkedQueue<() -> Unit>()
        val bubbles = SideBySide.map(
            layout.blocks.indices.groupBy(::bubbleOf).filterValues { held -> held.any(layout.kept::contains) }.toList(),
        ) { (bubble, held) ->
            val found = bubble?.let(ink.bubbles::getOrNull) ?: return@map emptyList()
            val boxes = held.map { layout.blocks[it].box }
            if (page == null) return@map held.zip(BubbleParts.split(found, boxes))
            val lettering = held.map { letteringOf(it, turned = null) }.sorted()[held.size / 2]
            val shape = if (found.isSeeThrough) {
                // What differs from its ground there is the art behind it
                found
            } else {
                val drawings = Drawings.of(page.luma, found.outline, texts.filterNotNull(), boxes, lettering)
                found.copy(drawings = drawings)
            }
            val region = with(page.luma) { TextBox(left, top, right, bottom) }
            val read = held.map { block -> linesOf(block).map(TextItem::box) }
            // Each unread row goes with the text it is nearest to
            val rows = if (found.isSeeThrough) {
                emptyList()
            } else {
                UnevenGround.unreadRows(shape, texts.filterNotNull(), region, page::read)
            }
            val unread = rows.groupBy { row ->
                read.indices.minBy { text -> read[text].minOf { it.squaredDistance(row) } }
            }
            val lines = read.mapIndexed { text, own -> own + unread[text].orEmpty() }
            // Nor is one painted over whole: what is drawn across its outline is in the shape
            val isUneven = found.isSeeThrough ||
                UnevenGround.isUneven(shape, read.flatten(), lettering, region, rows, page::read)
            for ((position, block) in held.withIndex()) {
                val own = layout.blocks[block].members
                val others = texts.filterIndexed { index, _ -> index !in own }.filterNotNull()
                looks += {
                    UnevenGround.outsideOf(found.outline, lines[position], others, region, page::read)
                        ?.let { cutOff[block] = it }
                }
            }
            held.zip(BubbleParts.split(shape, boxes)).onEachIndexed { position, (block, part) ->
                if (!isUneven || part == null) return@onEachIndexed
                val others = lines.filterIndexed { other, _ -> other != position }.flatten()
                looks += {
                    UnevenGround.patchOf(part.outline, lines[position], region, others, shape.drawings, page::read)
                        ?.let { patches[block] = it }
                }
                // In a see-through one it is what is behind the text, wherever that goes
                if (!found.isSeeThrough) {
                    looks += {
                        UnevenGround.artIn(part.outline, lines.flatten(), region, page::read)?.let { art[block] = it }
                    }
                }
            }
        }.flatten().toMap()
        SideBySide.map(looks.toList()) { look -> look() }
        val blocks = layout.kept.map { index ->
            val bubble = bubbles[index]
            val turned = if (bubble == null) OcrLayout.turnedBox(linesOf(index)) else null
            Block(
                index,
                layout.blocks[index].box,
                // Leaning letters are not as tall as their line's box, in a bubble either
                letteringOf(index, turned ?: OcrLayout.turnedBox(linesOf(index))),
                bubble,
                turned,
                plain = null,
                patch = patches[index]?.let { GroundPatch(it.box, it.pixels, art = art[index]) },
                outside = cutOff[index].takeIf { bubble != null },
            )
        }
        if (page == null) return blocks

        val outside = blocks.filter { it.bubble == null }
        val shapes = layout.blocks.indices.mapNotNull(::bubbleOf).distinct().map { ink.bubbles[it].outline }
        val asked = outside.associateWith { block ->
            val margin = TranslatedBlock.boxMargin(block.lettering)
            val box = layout.blocks[block.index].box
            val isVertical = OcrLayout.isVerticalLettering(linesOf(block.index))
            PlainGrounds.Block(
                box = TextBox(box.left - margin, box.top - margin, box.right + margin, box.bottom + margin),
                lines = layout.blocks[block.index].members,
                lettering = block.lettering,
                isVertical = isVertical,
                leaning = if (block.turned == null ||
                    isVertical
                ) {
                    emptyList()
                } else {
                    linesOf(block.index).map(TextItem::outline)
                },
            )
        }
        val grounds = PlainGrounds.of(
            blocks = asked.values.toList(),
            lines = texts,
            shapes = shapes,
            region = with(page.luma) { TextBox(left, top, right, bottom) },
            debug = debug,
            read = page::read,
        )
        val region = with(page.luma) { TextBox(left, top, right, bottom) }
        val coloured = SideBySide.map(outside.zip(grounds)) { (block, plain) ->
            val own = layout.blocks[block.index].members
            val boxes = own.map { lines[it].box }
            val others = texts.filterIndexed { index, _ -> index !in own }.filterNotNull()
            val colour = BoxGround.of(
                lines = boxes,
                others = others,
                lettering = block.lettering,
                region = region,
                read = page::read,
            )
            val whole = if (plain?.isRimmed != false && block.turned == null &&
                !OcrLayout.isVerticalLettering(own.map(lines::get))
            ) {
                // Not over another text for it
                val taken = CutLetters.takeIn(boxes, block.lettering, region, page::read) { line, isBefore ->
                    val text = lines[own[line]].text.trim()
                    if (isBefore) text.startsWith("..") else text.endsWith("..")
                }
                taken.takeIf { wider -> others.none { it.overlaps(wider) && !it.overlaps(block.box) } }
            } else {
                null
            }
            block to Block(block.index, whole ?: block.box, block.lettering, null, block.turned, plain, colour)
        }.toMap()
        // A rim nearly of a plain ground's colour goes with the letters, each pixel in the colours round it
        val boxed = coloured.filterValues { it.plain?.isRimmed != false }.keys.associateWith { block ->
            val own = layout.blocks[block.index].members
            SmoothGrounds.Block(
                lines = own.map { lines[it].box },
                // What stays on the drawing is lettering too
                others = lines.indices.filter { it !in own }.map { lines[it].box },
                lettering = block.lettering,
                margin = TranslatedBlock.boxMargin(block.lettering),
            )
        }
        val patched = boxed.entries.zip(SmoothGrounds.of(boxed.values.toList(), region, page::read))
        val smooth = SideBySide.map(patched) { (entry, patch) ->
            val (block, beside) = entry
            val own = asked.getValue(block)
            val others = asked.values.filter { it !== own }.map { it.box }
            fun freeRound(patch: GroundPatch): PixelMask {
                val area = PlainGrounds.areaRound(own.box, own.lettering, own.isVertical, region)
                val free = SmoothGrounds.roomOf(beside, patch, area, page::read)
                PlainGrounds.keepOff(free, area, beside.others, others, shapes)
                return PlainGrounds.nearerTo(own.box, others, PixelMask(area, free))
            }
            // What was found round a rimmed one holds
            block to patch?.let {
                GroundPatch(it.box, it.pixels, it.isTextLight, room = coloured[block]?.plain?.free ?: freeRound(it))
            }
        }.toMap()
        return blocks.map { block -> coloured[block]?.on(smooth[block]) ?: block }
    }

    private fun Block.on(patch: GroundPatch?): Block {
        val plain = plain?.takeUnless { it.isRimmed }
        return Block(index, box, lettering, bubble, turned, plain, boxColour, patch, outside)
    }

    private fun TextBox.overlaps(other: TextBox) =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom
}
