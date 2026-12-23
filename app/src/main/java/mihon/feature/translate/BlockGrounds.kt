package mihon.feature.translate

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
     * ([CutLetters]).
     */
    class Block(
        val index: Int,
        val box: TextBox,
        val lettering: Int,
        val bubble: BubbleShape?,
        val turned: TurnedBox?,
        val plain: PlainGround?,
        val boxColour: Int? = null,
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

        // A sentence that goes on outside its shape has none: the shape covers a part of it only
        fun bubbleOf(block: Int) = layout.blocks[block].members.map(ink::bubble).distinct().singleOrNull()

        // Several utterances in one shape: a part of it for each
        val bubbles = SideBySide.map(
            layout.blocks.indices.groupBy(::bubbleOf).filterValues { held -> held.any(layout.kept::contains) }.toList(),
        ) { (bubble, held) ->
            val shape = bubble?.let(ink.bubbles::getOrNull) ?: return@map emptyList()
            val boxes = held.map { layout.blocks[it].box }
            val drawings = page?.let {
                val lettering = held.map { OcrLayout.lettering(linesOf(it), turned = null) }.sorted()[held.size / 2]
                Drawings.of(it.luma, shape.outline, texts.filterNotNull(), boxes, lettering)
            }
            held.zip(BubbleParts.split(shape.copy(drawings = drawings), boxes))
        }.flatten().toMap()
        val blocks = layout.kept.map { index ->
            val bubble = bubbles[index]
            val turned = if (bubble == null) OcrLayout.turnedBox(linesOf(index)) else null
            Block(
                index,
                layout.blocks[index].box,
                OcrLayout.lettering(linesOf(index), turned),
                bubble,
                turned,
                plain = null,
            )
        }
        if (page == null) return blocks

        val outside = blocks.filter { it.bubble == null }
        val grounds = PlainGrounds.of(
            blocks = outside.map { block ->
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
            },
            lines = texts,
            shapes = layout.blocks.indices.mapNotNull(::bubbleOf).distinct().map { ink.bubbles[it].outline },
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
            val whole = if (plain == null && block.turned == null &&
                !OcrLayout.isVerticalLettering(own.map(lines::get))
            ) {
                // Not over another text for it
                CutLetters.takeIn(boxes, block.lettering, region, page::read)
                    .takeIf { wider -> others.none { it.overlaps(wider) && !it.overlaps(block.box) } }
            } else {
                null
            }
            block to Block(block.index, whole ?: block.box, block.lettering, null, block.turned, plain, colour)
        }.toMap()
        return blocks.map { coloured[it] ?: it }
    }

    private fun TextBox.overlaps(other: TextBox) =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom
}
