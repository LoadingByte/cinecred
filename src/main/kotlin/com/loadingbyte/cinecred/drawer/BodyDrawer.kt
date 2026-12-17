package com.loadingbyte.cinecred.drawer

import com.loadingbyte.cinecred.common.*
import com.loadingbyte.cinecred.imaging.*
import com.loadingbyte.cinecred.imaging.Bitmap.PixelFormat.Family.GRAY
import com.loadingbyte.cinecred.imaging.Bitmap.PixelFormat.Family.YUV
import com.loadingbyte.cinecred.imaging.DeferredImage.Coat
import com.loadingbyte.cinecred.imaging.DeferredImage.Companion.GUIDES
import com.loadingbyte.cinecred.imaging.Y.Companion.plus
import com.loadingbyte.cinecred.imaging.Y.Companion.toElasticY
import com.loadingbyte.cinecred.imaging.Y.Companion.toY
import com.loadingbyte.cinecred.project.*
import com.loadingbyte.cinecred.project.BodyLayout.*
import com.loadingbyte.cinecred.project.GridColUnderoccupancy.*
import com.loadingbyte.cinecred.project.GridStructure.EQUAL_WIDTH_COLS
import com.loadingbyte.cinecred.project.GridStructure.SQUARE_CELLS
import com.loadingbyte.cinecred.project.HarmonizeExtent.ACROSS_BLOCKS
import com.loadingbyte.cinecred.project.HarmonizeExtent.WITHIN_BLOCK
import com.loadingbyte.cinecred.project.VTextFragment.*
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.util.*
import kotlin.jvm.optionals.getOrNull
import kotlin.math.max
import kotlin.math.min


/** Information on the body portion of a drawn head-body-tail block, e.g., an entire NxM grid of names. */
class DrawnBody(val defImage: DeferredImage, val rows: List<DrawnBodyRow>)

/** Information on one row of a drawn body, e.g., a single row from a grid. */
sealed class DrawnBodyRow {
    abstract val y: Y
    abstract val height: Double
    abstract val topLeftLine: DrawnBodyLine
    abstract val bottomLeftLine: DrawnBodyLine
    abstract val topRightLine: DrawnBodyLine
    abstract val bottomRightLine: DrawnBodyLine
}

/** Information on one text line inside one cell of a drawn body. Relevant when there's multiline text. */
class DrawnBodyLine(val x: Double, val y: Y, val yBaseline: Y?, val width: Double, val height: Double)


fun drawBodies(
    styling: Styling,
    blocks: List<Block>
): Map<Block, DrawnBody> {
    val drawnBodies = HashMap<Block, DrawnBody>(2 * blocks.size)

    // Draw body images for blocks with the "grid" or "flow" body layout.
    drawBodyImagesWithGridBodyLayout(
        drawnBodies, styling,
        blocks.filter { block -> block.style.bodyLayout == GRID }
    )
    drawBodyImagesWithFlowBodyLayout(
        drawnBodies, styling,
        blocks.filter { block -> block.style.bodyLayout == FLOW }
    )

    // Draw body images for blocks with the "paragraphs" body layout.
    for (block in blocks)
        if (block.style.bodyLayout == PARAGRAPHS)
            drawnBodies[block] = drawBodyImageWithParagraphsBodyLayout(styling, block)

    return drawnBodies
}


private fun drawBodyImagesWithGridBodyLayout(
    out: MutableMap<Block, DrawnBody>,
    styling: Styling,
    blocks: List<Block>
) {
    // In this function, we only concern ourselves with blocks whose bodies are laid out using the "grid" body layout.
    require(blocks.all { it.style.bodyLayout == GRID })

    // Flow each block's body elements into the grid configured for that block.
    val colsPerBlock = blocks.associateWith { block ->
        val s = block.style
        flowIntoGridCols(sort(styling, block.body, s.sort), s.gridCols, s.gridFillingOrder, s.gridFillingBalanced)
    }

    // Grid blocks are free to potentially harmonize their grid column widths and grid row height, permitting the user
    // to create neatly aligned tabular layouts that span multiple blocks. For both "extents" that can be harmonized
    // (i.e., col widths and row height), find which styles should harmonize together.
    val harmonizeColWidthsPartitionIds = styling.contentStyles
        .filter { bodyLayout == GRID && !gridForceColWidthPx.isActive && gridHarmonizeColWidths == ACROSS_BLOCKS }
        .partitionIntoTransitiveClosures(ContentStyle::gridHarmonizeColWidthsAcrossStyles)
    val harmonizeRowHeightPartitionIds = styling.contentStyles
        .filter { bodyLayout == GRID && !gridForceRowHeightPx.isActive && gridHarmonizeRowHeight == ACROSS_BLOCKS }
        .partitionIntoTransitiveClosures(ContentStyle::gridHarmonizeRowHeightAcrossStyles)

    // Determine the groups of blocks which should share the same column widths (for simplicity of implementation, this
    // also includes ungrouped blocks whose grid structure mandates square cells, and ungrouped blocks with forced
    // column width), and then find those shared widths.
    fun colWidth(col: List<BodyElement>) = col.maxOfOr(0.0) { bodyElem -> bodyElem.getWidth(styling) }
    val sharedColWidthsPerBlock: Map<Block, Array<Extent>> = harmonizeExtent(
        blocks, harmonizeColWidthsPartitionIds,
        harmonizeWithinBlock = {
            gridStructure == EQUAL_WIDTH_COLS || gridStructure == SQUARE_CELLS || gridForceColWidthPx.isActive
        },
        sharedBlockExtent = { block ->
            val force = block.style.gridForceColWidthPx
            val cols = colsPerBlock.getValue(block)
            Array(cols.size) { colIdx -> Extent(force.orElse { colWidth(cols[colIdx]) }) }
        },
        sharedGroupExtent = { group ->
            // This piece of code takes a group of blocks and produces the list of shared column widths.
            val colWidths = Array(group.maxOf { block -> colsPerBlock.getValue(block).size }) { Extent(0.0) }
            for (block in group) {
                val cols = colsPerBlock.getValue(block)
                // If the blocks in the group have differing amounts of columns, the user can decide whether he'd like
                // to harmonize each block with the leftmost or rightmost shared columns.
                val shift = if (block.style.gridHarmonizeColUnderoccupancy.alignRight) colWidths.size - cols.size else 0
                for ((colIdx, col) in cols.withIndex()) {
                    val extent = colWidths[shift + colIdx]
                    extent.value = max(extent.value, colWidth(col))
                }
            }
            colWidths
        }
    )

    // Determine the blocks which have uniform row height, optionally shared across multiple blocks, and then find
    // those shared heights.
    // Instead of calling RowGauge on the list of all cells, we call it once per row and then maximize over rows.
    // To see why this is necessary, think about the cells in one row having a font with 10 ascent and 2 descent, while
    // the font in another row has 2 ascent and 10 descent. Both rows should naturally have the same height of 12. But
    // if we'd look at all the cells in one go, the largest ascent and descent would sum to a row height of 20.

    fun maxRowHeight(block: Block): Double {
        val style = block.style
        val cols = colsPerBlock.getValue(block)
        var rowIdx = 0
        var max = 0.0
        while (true) {
            val row = cols.mapNotNull { col -> col.getOrNull(rowIdx) }
            rowIdx++
            if (row.isEmpty())
                return max
            max = max(max, RowGauge.getHeight(row, style.gridTextVJustifyFragments, style.gridTextVJustify, styling))
        }
    }

    val sharedRowHeightPerBlock: Map<Block, Extent> = harmonizeExtent(
        blocks, harmonizeRowHeightPartitionIds,
        harmonizeWithinBlock = {
            gridForceRowHeightPx.isActive || gridHarmonizeRowHeight == WITHIN_BLOCK || gridStructure == SQUARE_CELLS
        },
        sharedBlockExtent = { block -> Extent((block.style.gridForceRowHeightPx.orElse { maxRowHeight(block) })) },
        sharedGroupExtent = { group -> Extent(group.maxOf(::maxRowHeight)) }
    )

    // Harmonize the column widths of blocks configured as "equal width cols"
    // Harmonize the column widths and row height of blocks configured as "square cells".
    // For an example of the first setting, consider that the user might have chosen to share column widths in order
    // to obtain a layout like the following, where the head line (in the example 'Extras') is nice and centered:
    //                 Extras
    //     |Nathanial A.|  |   Tim C.   |
    //     | Richard B. |  |  Sarah D.  |
    for (block in blocks)
        if (block.style.gridStructure == EQUAL_WIDTH_COLS && !block.style.gridForceColWidthPx.isActive ||
            block.style.gridStructure == SQUARE_CELLS &&
            !block.style.gridForceColWidthPx.isActive && !block.style.gridForceRowHeightPx.isActive
        ) {
            val numCols = colsPerBlock.getValue(block).size
            if (numCols == 0)
                continue
            val colWidths = sharedColWidthsPerBlock.getValue(block)
            val startIdx = if (block.style.gridHarmonizeColUnderoccupancy.alignRight) colWidths.size - numCols else 0
            val endIdx = startIdx + numCols
            if (block.style.gridStructure == EQUAL_WIDTH_COLS) {
                val startColWidth = colWidths[startIdx]
                for (idx in startIdx + 1..<endIdx)
                    startColWidth.link(colWidths[idx])
            } else if (block.style.gridStructure == SQUARE_CELLS) {
                val rowHeight = sharedRowHeightPerBlock.getValue(block)
                for (idx in startIdx..<endIdx)
                    rowHeight.link(colWidths[idx])
            }
        }

    // Draw a deferred image for the body of each block.
    blocks.associateWithTo(out) { block ->
        drawBodyImageWithGridBodyLayout(
            styling, block, colsPerBlock.getValue(block), sharedColWidthsPerBlock[block], sharedRowHeightPerBlock[block]
        )
    }
}


private fun drawBodyImageWithGridBodyLayout(
    styling: Styling,
    block: Block,
    cols: List<List<BodyElement>>,
    sharedColWidths: Array<Extent>?,
    sharedRowHeight: Extent?
): DrawnBody {
    val style = block.style
    val unocc = style.gridHarmonizeColUnderoccupancy

    val numCols = cols.size
    val numRows = cols.maxOf { col -> col.size }
    val rowGauges = List(numRows) { rowIdx ->
        val row = cols.mapNotNull { col -> col.getOrNull(rowIdx) }
        RowGauge(
            row, sharedRowHeight?.value,
            style.gridCellVJustify, style.gridTextVJustifyFragments, style.gridTextVJustify, styling
        )
    }

    val bodyImage = DeferredImage(
        height = ((numRows - 1) * style.gridRowGapPx).toElasticY() + rowGauges.sumOf(RowGauge::height)
    )

    // Draw each column. If the block shares the same column widths as other blocks and the user requested to retain
    // unoccupied columns, do that by either prepending negative column indices or appending too big ones. Only empty
    // guides will be drawn for these out-of-bounds column indices.
    var x = 0.0
    val startColIdx = if (sharedColWidths != null && unocc == RIGHT_RETAIN) numCols - sharedColWidths.size else 0
    val endColIdx = if (sharedColWidths != null && unocc == LEFT_RETAIN) sharedColWidths.size else numCols
    for (colIdx in startColIdx..<endColIdx) {
        // Either get the column's shared width, or compute it now if the block's column widths are not shared.
        val colWidth = when (sharedColWidths) {
            null -> cols[colIdx].maxOfOr(0.0) { bodyElem -> bodyElem.getWidth(styling) }
            else -> sharedColWidths[colIdx + if (unocc.alignRight) sharedColWidths.size - numCols else 0].value
        }
        // Draw each row cell in the column.
        var y = 0.0.toY()
        for ((rowIdx, rowGauge) in rowGauges.withIndex()) {
            cols.getOrNull(colIdx)?.getOrNull(rowIdx)?.let { bodyElem ->
                val hJustify = style.gridCellHJustifyPerCol[colIdx]
                rowGauge.drawJustifiedBodyElem(bodyImage, bodyElem, hJustify, x, y, colWidth)
            }
            // If the column is vacant, draw a guide that shows the edges of the body cell ourselves.
                ?: bodyImage.drawRect(BODY_CELL_GUIDE_COLOR, x, y, colWidth, rowGauge.height.toY(), layer = GUIDES)
            // Advance to the next row in the current column.
            y += rowGauge.height + style.gridRowGapPx.toElasticY()
        }
        // Advance to the next column.
        x += colWidth
        if (colIdx != endColIdx - 1)
            x += style.gridColGapPx
    }

    // Set the width of the body image.
    bodyImage.width = x

    return DrawnBody(bodyImage, rowGauges)
}


private val GridColUnderoccupancy.alignRight
    get() = when (this) {
        RIGHT_OMIT, RIGHT_RETAIN -> true
        LEFT_OMIT, LEFT_RETAIN -> false
    }


private fun <E> flowIntoGridCols(
    list: List<E>,
    numCols: Int,
    order: GridFillingOrder,
    balanced: Boolean
): List<List<E>> {
    val numRows = ceilDiv(list.size, numCols)
    // First fill the columns irrespective of left-to-right / right-to-left.
    val cols = when (order) {
        GridFillingOrder.L2R_T2B, GridFillingOrder.R2L_T2B -> {
            val cols = List(numCols) { ArrayList<E>(numRows) }
            var idx = 0
            repeat(numRows) {
                val remaining = list.size - idx
                if (!balanced || remaining >= numCols)
                    for (colIdx in 0..<min(numCols, remaining))
                        cols[colIdx].add(list[idx++])
                else {
                    val skipColIdx = if (numCols % 2 == 1 && remaining % 2 == 0) numCols / 2 else -1
                    var colIdx = (numCols - remaining) / 2
                    while (idx < list.size) {
                        if (colIdx != skipColIdx)
                            cols[colIdx].add(list[idx++])
                        colIdx++
                    }
                }
            }
            cols
        }
        GridFillingOrder.T2B_L2R, GridFillingOrder.T2B_R2L -> {
            // lRow = last row
            val lRowElems = list.size % numCols
            val lRowStart = (numCols - lRowElems) / 2
            val lRowSkip = if (numCols % 2 == 1 && lRowElems % 2 == 0) numCols / 2 else -1
            val lRowStop = lRowStart + lRowElems + if (lRowSkip == -1) 0 else 1
            var idx = 0
            List(numCols) { colIdx ->
                val useLastRow = !balanced || lRowElems == 0 || colIdx in lRowStart..<lRowStop && colIdx != lRowSkip
                val take = numRows - if (useLastRow) 0 else 1
                val col = if (idx < list.size) list.subList(idx, min(idx + take, list.size)) else emptyList()
                idx += take
                col
            }
        }
    }

    // Then, when the direction is right-to-left, just reverse the column order.
    return when (order) {
        GridFillingOrder.L2R_T2B, GridFillingOrder.T2B_L2R -> cols
        GridFillingOrder.R2L_T2B, GridFillingOrder.T2B_R2L -> cols.asReversed()
    }
}


private fun drawBodyImagesWithFlowBodyLayout(
    out: MutableMap<Block, DrawnBody>,
    styling: Styling,
    blocks: List<Block>
) {
    // In this function, we only concern ourselves with blocks whose bodies are laid out using the "flow" body layout.
    require(blocks.all { it.style.bodyLayout == FLOW })

    // Flow blocks are free to potentially harmonize their cell width and height. This allows the user to create neatly
    // aligned grid-like yet dynamic layouts that can even span multiple blocks. For both "extents" that can be
    // harmonized (i.e., cell width and height), find which styles should harmonize together.
    val harmonizeCellWidthPartitionIds = styling.contentStyles
        .filter { bodyLayout == FLOW && !flowForceCellWidthPx.isActive && flowHarmonizeCellWidth == ACROSS_BLOCKS }
        .partitionIntoTransitiveClosures(ContentStyle::flowHarmonizeCellWidthAcrossStyles)
    val harmonizeCellHeightPartitionIds = styling.contentStyles
        .filter { bodyLayout == FLOW && !flowForceCellHeightPx.isActive && flowHarmonizeCellHeight == ACROSS_BLOCKS }
        .partitionIntoTransitiveClosures(ContentStyle::flowHarmonizeCellHeightAcrossStyles)

    fun ContentStyle.actuallySquareCells() =
        flowSquareCells && !flowForceCellWidthPx.isActive && !flowForceCellHeightPx.isActive

    // Determine the blocks which have uniform cell width, optionally shared across multiple blocks, and then find
    // those shared widths.
    fun maxElemWidth(block: Block) = block.body.maxOf { bodyElem -> bodyElem.getWidth(styling) }
    val sharedCellWidthPerBlock: Map<Block, Extent> = harmonizeExtent(
        blocks, harmonizeCellWidthPartitionIds,
        harmonizeWithinBlock = {
            flowForceCellWidthPx.isActive || flowHarmonizeCellWidth == WITHIN_BLOCK || actuallySquareCells()
        },
        sharedBlockExtent = { block -> Extent(block.style.flowForceCellWidthPx.orElse { maxElemWidth(block) }) },
        sharedGroupExtent = { group -> Extent(group.maxOf(::maxElemWidth)) }
    )

    // We will later use this function to flow a block's body cells into rows.
    fun flowIntoRows(block: Block): List<List<BodyElement>> {
        // Determine which body elements should lie on which row. We use the simplest possible flow algorithm for this.
        val s = block.style
        val sharedCellWidth = sharedCellWidthPerBlock[block]
        return flowIntoRows(
            sort(styling, block.body, s.sort), s.flowDirection, s.flowRowWidthPx, s.flowCellHGapPx
        ) { bodyElem ->
            sharedCellWidth?.value ?: bodyElem.getWidth(styling)
        }
    }

    // Flow the body cells of all non-square blocks into rows now. The rows will be needed for cell height
    // harmonization in the next step. For an explanation, see the row height harmonization comment in
    // drawBodyImagesWithGridBodyLayout().
    val rowsPerBlock = HashMap<Block, List<List<BodyElement>>>()
    for (block in blocks)
        if (!block.style.actuallySquareCells())
            rowsPerBlock[block] = flowIntoRows(block)

    // Determine the blocks which have uniform cell height, optionally shared across multiple blocks, and then find
    // those shared heights.
    fun maxRowHeight(block: Block): Double {
        val s = block.style
        // For blocks with square cells, consider all blocks to be in the same row for simplicity.
        val rows = if (s.actuallySquareCells()) listOf(block.body) else rowsPerBlock.getValue(block)
        return rows.maxOf { row -> RowGauge.getHeight(row, s.flowTextVJustifyFragments, s.flowTextVJustify, styling) }
    }

    val sharedCellHeightPerBlock: Map<Block, Extent> = harmonizeExtent(
        blocks, harmonizeCellHeightPartitionIds,
        harmonizeWithinBlock = {
            flowForceCellHeightPx.isActive || flowHarmonizeCellHeight == WITHIN_BLOCK || actuallySquareCells()
        },
        sharedBlockExtent = { block -> Extent(block.style.flowForceCellHeightPx.orElse { maxRowHeight(block) }) },
        sharedGroupExtent = { group -> Extent(group.maxOf(::maxRowHeight)) }
    )

    // Harmonize the cell width and height of square cells.
    for (block in blocks)
        if (block.style.actuallySquareCells())
            sharedCellWidthPerBlock.getValue(block).link(sharedCellHeightPerBlock.getValue(block))

    // Now that we also know the widths of square cells, also flow the blocks containing them into rows.
    for (block in blocks)
        if (block.style.actuallySquareCells())
            rowsPerBlock[block] = flowIntoRows(block)

    // Draw a deferred image for the body of each block.
    blocks.associateWithTo(out) { block ->
        drawBodyImageWithFlowBodyLayout(
            styling, block, rowsPerBlock.getValue(block),
            sharedCellWidthPerBlock[block], sharedCellHeightPerBlock[block]
        )
    }
}


private fun drawBodyImageWithFlowBodyLayout(
    styling: Styling,
    block: Block,
    rows: List<List<BodyElement>>,
    sharedCellWidth: Extent?,
    sharedCellHeight: Extent?
): DrawnBody {
    val style = block.style
    val horGap = style.flowCellHGapPx

    val sepLetterStyleName = style.flowSeparatorLetterStyleName.value ?: style.bodyLetterStyleName
    val sepLetterStyle = styling.letterStyles.find { it.name == sepLetterStyleName } ?: placeholderLetterStyle()
    val sepStr = style.flowSeparator
    val sepFmtStr = if (sepStr.isBlank()) null else format(sepStr, sepLetterStyle, styling)

    // The width of the body image must be at least the width of the widest body element, because otherwise,
    // that element could not even fit into one row of the body.
    val bodyImageWidth = style.flowRowWidthPx
        .coerceAtLeast(sharedCellWidth?.value ?: block.body.maxOf { bodyElem -> bodyElem.getWidth(styling) })

    val rowGauges = rows.map { row ->
        RowGauge(
            row, sharedCellHeight?.value,
            style.flowCellVJustify, style.flowTextVJustifyFragments, style.flowTextVJustify, styling
        )
    }

    // Start drawing the actual image.
    val bodyImage = DeferredImage(width = bodyImageWidth)

    var y = 0.0.toY()
    for ((rowIdx, row) in rows.withIndex()) {
        // Determine the justification of the current row.
        val curRowHJustify = style.flowRowHJustify.toHJustifyCrumbs(last = rowIdx == rows.lastIndex)

        // Determine the width of all rigid elements in the row, that is, the total width of all body elements
        // and separator strings.
        val totalRigidWidth =
            if (sharedCellWidth != null) row.size * sharedCellWidth.value
            else row.sumOf { bodyElem -> bodyElem.getWidth(styling) }

        // If the body uses full justification, we use this "glue" to adjust the horizontal gap around the separator
        // such that the row fills the whole width of the body image.
        val horGlue = if (curRowHJustify != HJustifyCrumbs.FULL) 0.0 else
            (bodyImageWidth - totalRigidWidth) / (row.size - 1) - horGap

        // Find the filled width as well as the height of the current row.
        val rowWidth = totalRigidWidth + (row.size - 1) * (horGap + horGlue)
        val rowGauge = rowGauges[rowIdx]

        // Find the x coordinate of the leftmost body element depending on the justification.
        // For left or full justification, we start at the leftmost position.
        // For center or right justification, we start such that the row is centered or right-justified.
        var x = when (curRowHJustify) {
            HJustifyCrumbs.LEFT, HJustifyCrumbs.FULL -> 0.0
            HJustifyCrumbs.CENTER -> (bodyImageWidth - rowWidth) / 2.0
            HJustifyCrumbs.RIGHT -> bodyImageWidth - rowWidth
        }

        // Actually draw the row using the measurements from above.
        for ((bodyElemIdx, bodyElem) in row.withIndex()) {
            val bodyElemWidth = bodyElem.getWidth(styling)
            val areaWidth = sharedCellWidth?.value ?: bodyElemWidth

            // Draw the current body element.
            rowGauge.drawJustifiedBodyElem(bodyImage, bodyElem, style.flowCellHJustify, x, y, areaWidth)

            if (bodyElemIdx != row.lastIndex) {
                // Advance to the separator.
                x += areaWidth
                // Draw the separator.
                if (sepFmtStr != null)
                    bodyImage.drawString(
                        sepFmtStr,
                        x + (horGap + horGlue - sepFmtStr.width) / 2.0,
                        y + rowGauge.yBaselineForSeparator(sepFmtStr, style.flowSeparatorVJustify)
                    )
                // Advance to the next element on the row.
                x += horGap + horGlue
            }
        }

        // Advance to the next row.
        y += rowGauge.height
        if (rowIdx != rows.lastIndex)
            y += style.flowRowGapPx.toElasticY()
    }

    // Set the height of the body image.
    bodyImage.height = y

    // Draw guides that show the body's left and right edges.
    bodyImage.drawLine(BODY_WIDTH_GUIDE_COLOR, 0.0, 0.0.toY(), 0.0, y, layer = GUIDES)
    bodyImage.drawLine(BODY_WIDTH_GUIDE_COLOR, bodyImageWidth, 0.0.toY(), bodyImageWidth, y, layer = GUIDES)

    return DrawnBody(bodyImage, rowGauges)
}


private inline fun <E> flowIntoRows(
    list: List<E>,
    direction: FlowDirection,
    maxWidth: Double,
    minSepWidth: Double,
    getWidth: (E) -> Double
): List<List<E>> {
    if (list.isEmpty())
        return emptyList()

    val queue: Queue<E> = ArrayDeque(list)
    val rows = mutableListOf<MutableList<E>>()
    var x: Double

    // We extracted this code from the loop below to ensure that the first row list is never an empty list,
    // even if there are floating point inaccuracies.
    val firstElem = queue.remove()
    x = getWidth(firstElem)
    rows.add(mutableListOf(firstElem))

    while (queue.isNotEmpty()) {
        val elem = queue.remove()
        val elemWidth = getWidth(elem)
        x += minSepWidth + elemWidth
        if (x <= maxWidth) {
            // Case 1: The element still fits on the current row.
            rows.last().add(elem)
        } else {
            // Case 2: The element does not fit on the current row. Start a new row.
            rows.add(mutableListOf(elem))
            x = elemWidth
        }
    }

    // When the direction is reversed, just reverse the element order in each row.
    if (direction == FlowDirection.R2L)
        for (row in rows)
            row.reverse()

    return rows
}


private fun drawBodyImageWithParagraphsBodyLayout(
    styling: Styling,
    block: Block
): DrawnBody {
    val style = block.style
    // In this function, we only concern ourselves with blocks whose bodies are laid out using the
    // "paragraphs" body layout.
    require(style.bodyLayout == PARAGRAPHS)

    val bodyImageWidth = style.paragraphsLineWidthPx

    val bodyImage = DeferredImage(width = bodyImageWidth)
    val drawnBodyRows = mutableListOf<DrawnBodyRow>()

    var y = 0.0.toY()
    for (bodyElem in block.body) {
        // Case 1: The body element is a string. Determine line breaks and draw it as a paragraph.
        if (bodyElem is BodyElement.Str) {
            val drawnBodyLines = mutableListOf<DrawnBodyLine>()
            for (str in bodyElem.lines) {
                val fmtStr = str.formatted(styling)
                val lineFmtStrs = fmtStr.breakIntoLines(bodyImageWidth)
                for ((lineIdx, lineFmtStr) in lineFmtStrs.withIndex()) {
                    var lineFmtStr = lineFmtStr

                    val isLastLine = lineIdx == lineFmtStrs.lastIndex
                    val curLineHJustify = style.paragraphsLineHJustify.toHJustifyCrumbs(isLastLine)

                    var x = 0.0
                    // Case 1a: Full justification.
                    if (curLineHJustify == HJustifyCrumbs.FULL)
                        lineFmtStr = lineFmtStr.justified(bodyImageWidth)
                    // Case 1b: Left, center, or right justification.
                    else
                        x = justify(curLineHJustify.toHJustify(), bodyImageWidth, lineFmtStr.width)
                    bodyImage.drawString(lineFmtStr, x, y + lineFmtStr.heightAboveBaseline)

                    drawnBodyLines += DrawnBodyLine(
                        x, y, y + lineFmtStr.heightAboveBaseline, lineFmtStr.width, lineFmtStr.height
                    )

                    // Advance to the next line.
                    y += lineFmtStr.height + style.paragraphsLineGapPx.toElasticY()
                }
            }
            drawnBodyRows += DrawnBodyRowRecord(
                drawnBodyLines.first().y, drawnBodyLines.sumOf { it.height },
                drawnBodyLines.first(), drawnBodyLines.last(), drawnBodyLines.first(), drawnBodyLines.last()
            )
            y -= style.paragraphsLineGapPx.toElasticY()
        }
        // Case 2: The body element is not a string. Just draw it regularly.
        else {
            val hJustify = style.paragraphsLineHJustify.toHJustifyCrumbs(last = false).toHJustify()
            val bodyElemWidth = bodyElem.getWidth(styling)
            val bodyElemHeight = bodyElem.getHeight(styling)
            val x = justify(hJustify, bodyImageWidth, bodyElemWidth)
            when (bodyElem) {
                is BodyElement.Nil -> {}
                is BodyElement.Pic -> bodyElem.sty.toEmbedded(styling)?.also { bodyImage.drawEmbeddedPicture(it, x, y) }
                is BodyElement.Tap -> bodyElem.sty.toEmbedded(styling)?.also { bodyImage.drawEmbeddedTape(it, x, y) }
                is BodyElement.Mis -> null
            } ?: bodyImage.drawMissing(x, y)
            val drawnBodyLine = DrawnBodyLine(x, y, null, bodyElemWidth, bodyElemHeight)
            drawnBodyRows += DrawnBodyRowRecord(
                y, bodyElemHeight, drawnBodyLine, drawnBodyLine, drawnBodyLine, drawnBodyLine
            )
            y += bodyElemHeight
        }

        // Advance to the next paragraph.
        y += style.paragraphsParaGapPx.toElasticY()
    }
    y -= style.paragraphsParaGapPx.toElasticY()

    // Set the height of the body image.
    bodyImage.height = y

    // Draw guides that show the body's left and right edges.
    bodyImage.drawLine(BODY_WIDTH_GUIDE_COLOR, 0.0, 0.0.toY(), 0.0, y, layer = GUIDES)
    bodyImage.drawLine(BODY_WIDTH_GUIDE_COLOR, bodyImageWidth, 0.0.toY(), bodyImageWidth, y, layer = GUIDES)

    return DrawnBody(bodyImage, drawnBodyRows)
}


private class Extent(value: Double) {

    private var group = Group(value)

    var value: Double
        get() = group.value
        set(value) {
            group.value = value
        }

    /** The [value] of both extents will initially be the max across them, and it will remain the same in the future. */
    fun link(other: Extent) {
        val group1 = this.group
        val group2 = other.group
        if (group1 === group2)
            return
        val max = max(value, other.value)
        val group1Extents = group1.extents
        val group2Extents = group2.extents
        if (group1Extents == null)
            if (group2Extents == null) {
                other.group = group1
                group1.value = max
                group1.extents = mutableListOf(this, other)
            } else {
                this.group = group2
                group2.value = max
                group2Extents.add(this)
            }
        else
            if (group2Extents == null) {
                other.group = group1
                group1.value = max
                group1Extents.add(other)
            } else if (group1Extents.size >= group2Extents.size) {
                for (extent in group2Extents)
                    extent.group = group1
                group1.value = max
                group1Extents.addAll(group2Extents)
            } else {
                for (extent in group1Extents)
                    extent.group = group2
                group2.value = max
                group2Extents.addAll(group1Extents)
            }
    }

    private class Group(var value: Double) {
        var extents: MutableList<Extent>? = null
    }

}


private inline fun <T> harmonizeExtent(
    blocks: List<Block>,
    styleHarmonizationPartitionIds: Map<ContentStyle, PartitionId>,
    harmonizeWithinBlock: ContentStyle.() -> Boolean,
    sharedBlockExtent: (Block) -> T,
    sharedGroupExtent: (List<Block>) -> T
): Map<Block, T> {
    val groupExtents = HashMap<Block, T>(2 * blocks.size)
    val grouper = HashMap<Any /* group key */, MutableList<Block>>()
    for (block in blocks) {
        val stylePartitionId = styleHarmonizationPartitionIds[block.style]
        // If the block's style is in some partition (!= null), harmonizing the specific extent across blocks is enabled
        // for that style. Hence, group the block according to both (a) the style's partition and (b) the global body
        // harmonization partition which arises from the "@Break Harmonization" column in the credits table.
        if (stylePartitionId != null)
            grouper.computeIfAbsent(Pair(stylePartitionId, block.harmonizeBodyPartitionId)) { ArrayList() }.add(block)
        // Else, if the block is at least configured to internally harmonize its extents, record the shared extent now.
        else if (harmonizeWithinBlock(block.style))
            groupExtents[block] = sharedBlockExtent(block)
    }
    // Now that the grouping is done, record the shared extent of each group.
    for (group in grouper.values) {
        val extent = sharedGroupExtent(group)
        group.associateWithTo(groupExtents) { extent }
    }
    return groupExtents
}


private fun BodyElement.getWidth(styling: Styling): Double = when (this) {
    is BodyElement.Nil -> 0.0
    is BodyElement.Str -> lines.maxOf { str -> str.formatted(styling).width }
    is BodyElement.Pic -> sty.toEmbedded(styling)?.width ?: MISSING_RECT.width
    is BodyElement.Tap -> sty.toEmbedded(styling)?.run { resolution.widthPx.toDouble() } ?: MISSING_RECT.width
    is BodyElement.Mis -> MISSING_RECT.width
}

private fun BodyElement.getHeight(styling: Styling): Double = when (this) {
    is BodyElement.Nil -> sty.heightPx
    is BodyElement.Str -> lines.sumOf { str -> str.formatted(styling).height }
    is BodyElement.Pic -> sty.toEmbedded(styling)?.height ?: MISSING_RECT.height
    is BodyElement.Tap -> sty.toEmbedded(styling)?.run { resolution.heightPx.toDouble() } ?: MISSING_RECT.height
    is BodyElement.Mis -> MISSING_RECT.height
}


private fun sort(styling: Styling, body: List<BodyElement>, sort: Sort): List<BodyElement> = when (sort) {
    Sort.OFF -> body
    Sort.ASCENDING -> sort(styling, body, true)
    Sort.DESCENDING -> sort(styling, body, false)
}

private fun sort(styling: Styling, body: List<BodyElement>, ascending: Boolean): List<BodyElement> =
    body.sortedWithCollator(caseInsensitiveCollator(styling.global.locale), ascending) { bodyElem ->
        when (bodyElem) {
            is BodyElement.Str -> buildString {
                for ((lineIdx, str) in bodyElem.lines.withIndex()) {
                    str.joinTo(this, "") { (run, _) -> run }
                    if (lineIdx != bodyElem.lines.lastIndex)
                        appendLine()
                }
            }
            is BodyElement.Nil, is BodyElement.Pic, is BodyElement.Tap, is BodyElement.Mis -> ""
        }
    }


private class DrawnBodyRowRecord(
    override val y: Y,
    override val height: Double,
    override val topLeftLine: DrawnBodyLine,
    override val bottomLeftLine: DrawnBodyLine,
    override val topRightLine: DrawnBodyLine,
    override val bottomRightLine: DrawnBodyLine
) : DrawnBodyRow()


private class RowGauge(
    private val row: List<BodyElement>,
    forcedHeight: Double?,
    cellVJustify: VJustify,
    private val textVJustifyFragments: VTextFragment,
    textVJustify: VJustifyText,
    private val styling: Styling
) : DrawnBodyRow() {

    override lateinit var y: Y; private set
    override val height: Double
    override lateinit var topLeftLine: DrawnBodyLine; private set
    override lateinit var bottomLeftLine: DrawnBodyLine; private set
    override lateinit var topRightLine: DrawnBodyLine; private set
    override lateinit var bottomRightLine: DrawnBodyLine; private set

    private val hasStrs = row.any { it is BodyElement.Str }
    // After construction, this array holds y the coordinates of all body elements.
    private val drawingYs = DoubleArray(row.size)
    // After construction, these variables hold the vertical position of the text fragment justification space.
    // Be aware: the variables are invalid if hasStrs is false!
    private var fragY: Double
    private var fragYBaseline: Double
    private var fragHeight: Double

    init {
        var strChunkHeight = 0.0
        when (textVJustifyFragments) {
            ALL_LINES -> {
                strChunkHeight = row.maxOf { be -> if (be is BodyElement.Str) be.getHeight(styling) else 0.0 }
                forEachStrBodyElem { idx, bodyElem ->
                    drawingYs[idx] = justify(textVJustify.toVJustify(), strChunkHeight, bodyElem.getHeight(styling))
                }
                fragY = 0.0
                fragYBaseline = Double.NaN
                fragHeight = strChunkHeight
            }
            FIRST_LINE, LAST_LINE -> {
                var maxFragHeight = 0.0
                var maxFragHeightAboveBaseline = 0.0
                forEachStrBodyElem { _, bodyElem ->
                    val fragFmtStr = bodyElem.lines.selectVTextFragment().formatted(styling)
                    maxFragHeight = max(maxFragHeight, fragFmtStr.height)
                    maxFragHeightAboveBaseline = max(maxFragHeightAboveBaseline, fragFmtStr.heightAboveBaseline)
                }
                var minDrawingY = 0.0
                forEachStrBodyElem { idx, bodyElem ->
                    val fragFmtStr = bodyElem.lines.selectVTextFragment().formatted(styling)
                    val elemHeightExLastLine = bodyElem.lines.subList(0, bodyElem.lines.size - 1)
                        .sumOf { it.formatted(styling).height }
                    val elemHeight = elemHeightExLastLine + bodyElem.lines.last().formatted(styling).height
                    drawingYs[idx] = when (textVJustify) {
                        VJustifyText.BASELINE -> maxFragHeightAboveBaseline - fragFmtStr.heightAboveBaseline
                        else -> justify(textVJustify.toVJustify(), maxFragHeight, fragFmtStr.height)
                    }
                    if (textVJustifyFragments == LAST_LINE) {
                        drawingYs[idx] -= elemHeightExLastLine
                        minDrawingY = min(minDrawingY, drawingYs[idx])
                    }
                    strChunkHeight = max(strChunkHeight, drawingYs[idx] + elemHeight)
                }
                if (textVJustifyFragments == FIRST_LINE)
                    fragY = 0.0
                else {
                    forEachStrBodyElem { idx, _ -> drawingYs[idx] -= minDrawingY }
                    strChunkHeight -= minDrawingY
                    fragY = strChunkHeight - maxFragHeight
                }
                fragYBaseline =
                    if (textVJustify == VJustifyText.BASELINE) fragY + maxFragHeightAboveBaseline else Double.NaN
                fragHeight = maxFragHeight
            }
        }

        height = forcedHeight
            ?: max(strChunkHeight, row.maxOf { be -> if (be !is BodyElement.Str) be.getHeight(styling) else 0.0 })
        val strChunkY = justify(cellVJustify, height, strChunkHeight)
        for ((idx, bodyElem) in row.withIndex())
            if (bodyElem is BodyElement.Str)
                drawingYs[idx] += strChunkY
            else
                drawingYs[idx] = justify(cellVJustify, height, bodyElem.getHeight(styling))
        fragY += strChunkY
        fragYBaseline += strChunkY
    }

    private inline fun forEachStrBodyElem(action: (Int, BodyElement.Str) -> Unit) {
        for ((idx, bodyElem) in row.withIndex())
            if (bodyElem is BodyElement.Str)
                action(idx, bodyElem)
    }

    private fun List<StyledString>.selectVTextFragment() =
        if (textVJustifyFragments == FIRST_LINE) first() else last()

    fun drawJustifiedBodyElem(
        defImage: DeferredImage,
        bodyElem: BodyElement,
        hJustify: HJustify,
        cellX: Double,
        cellY: Y,
        cellWidth: Double
    ) {
        this.y = cellY
        val bodyElemIdx = row.indexOf(bodyElem)
        var y = cellY + drawingYs[bodyElemIdx]
        when (bodyElem) {
            is BodyElement.Str -> {
                val isLeftmostStrBodyElem = row.subList(0, bodyElemIdx).none { it is BodyElement.Str }
                val isRightmostStrBodyElem = row.subList(bodyElemIdx + 1, row.size).none { it is BodyElement.Str }
                for ((lineIdx, str) in bodyElem.lines.withIndex()) {
                    val fmtStr = str.formatted(styling)
                    val x = cellX + justify(hJustify, cellWidth, fmtStr.width)
                    val yBaseline = y + fmtStr.heightAboveBaseline
                    defImage.drawString(fmtStr, x, yBaseline)
                    // Record the area in this row that is actually drawn to.
                    val drawnBodyLine = DrawnBodyLine(x, y, yBaseline, fmtStr.width, fmtStr.height)
                    if (isLeftmostStrBodyElem) {
                        if (lineIdx == 0) topLeftLine = drawnBodyLine
                        if (lineIdx == bodyElem.lines.lastIndex) bottomLeftLine = drawnBodyLine
                    }
                    if (isRightmostStrBodyElem) {
                        if (lineIdx == 0) topRightLine = drawnBodyLine
                        if (lineIdx == bodyElem.lines.lastIndex) bottomRightLine = drawnBodyLine
                    }
                    y += fmtStr.height
                }
            }
            is BodyElement.Nil, is BodyElement.Pic, is BodyElement.Tap, is BodyElement.Mis -> {
                val width = bodyElem.getWidth(styling)
                val x = cellX + justify(hJustify, cellWidth, width)
                when (bodyElem) {
                    is BodyElement.Nil -> {}
                    is BodyElement.Pic ->
                        bodyElem.sty.toEmbedded(styling)?.also { defImage.drawEmbeddedPicture(it, x, y) }
                    is BodyElement.Tap -> bodyElem.sty.toEmbedded(styling)?.also { defImage.drawEmbeddedTape(it, x, y) }
                    is BodyElement.Mis -> null
                } ?: defImage.drawMissing(x, y)
                // Record the area in this row that is actually drawn to.
                if (!hasStrs) {
                    val drawnBodyLine = DrawnBodyLine(x, y, null, width, bodyElem.getHeight(styling))
                    if (bodyElemIdx == 0) {
                        topLeftLine = drawnBodyLine
                        bottomLeftLine = drawnBodyLine
                    }
                    if (bodyElemIdx == row.lastIndex) {
                        topRightLine = drawnBodyLine
                        bottomRightLine = drawnBodyLine
                    }
                }
            }
        }

        // Draw a guide that shows the edges of the body cell.
        defImage.drawRect(BODY_CELL_GUIDE_COLOR, cellX, cellY, cellWidth, height.toY(), layer = GUIDES)
        // Draw additional guides that show the edges of the vertical text fragment justification space.
        if (row.size > 1 && bodyElem is BodyElement.Str) {
            if (fragY > 0.001)
                defImage.drawHGuide(cellX, cellY + fragY, cellWidth)
            if (fragY + fragHeight < height - 0.001)
                defImage.drawHGuide(cellX, cellY + fragY + fragHeight, cellWidth)
        }
    }

    private fun DeferredImage.drawHGuide(x: Double, y: Y, width: Double) {
        drawLine(BODY_CELL_GUIDE_COLOR, x, y, x + width, y, dash = true, layer = GUIDES)
    }

    fun yBaselineForSeparator(sepFmtStr: FormattedString, vJustify: VJustifyText): Double = when {
        !hasStrs -> justify(vJustify.toVJustify(), height, sepFmtStr.height) + sepFmtStr.heightAboveBaseline
        vJustify == VJustifyText.BASELINE && !fragYBaseline.isNaN() -> fragYBaseline
        else -> fragY + justify(vJustify.toVJustify(), fragHeight, sepFmtStr.height) + sepFmtStr.heightAboveBaseline
    }

    companion object {
        fun getHeight(
            row: List<BodyElement>, textVJustifyFragments: VTextFragment, textVJustify: VJustifyText, styling: Styling
        ): Double = RowGauge(row, null, VJustify.MIDDLE, textVJustifyFragments, textVJustify, styling).height
    }

}


private fun HJustifyCrumbsStack.toHJustifyCrumbs(last: Boolean): HJustifyCrumbs = when (this) {
    HJustifyCrumbsStack.LEFT -> HJustifyCrumbs.LEFT
    HJustifyCrumbsStack.CENTER -> HJustifyCrumbs.CENTER
    HJustifyCrumbsStack.RIGHT -> HJustifyCrumbs.RIGHT
    HJustifyCrumbsStack.FULL_LAST_LEFT -> if (last) HJustifyCrumbs.LEFT else HJustifyCrumbs.FULL
    HJustifyCrumbsStack.FULL_LAST_CENTER -> if (last) HJustifyCrumbs.CENTER else HJustifyCrumbs.FULL
    HJustifyCrumbsStack.FULL_LAST_RIGHT -> if (last) HJustifyCrumbs.RIGHT else HJustifyCrumbs.FULL
    HJustifyCrumbsStack.FULL_LAST_FULL -> HJustifyCrumbs.FULL
}


private val embeddedPictureCache = EmbeddedCache<PictureStyle, DeferredImage.EmbeddedPicture>()

private fun PictureStyle.toEmbedded(styling: Styling): DeferredImage.EmbeddedPicture? =
    embeddedPictureCache.get(styling, this, ::createEmbedded)

private fun PictureStyle.createEmbedded(): DeferredImage.EmbeddedPicture? =
    try {
        val picture = (picture.loader ?: return null).picture
        DeferredImage.EmbeddedPicture(
            picture, widthPx.value, heightPx.value, cropLeftPx, cropRightPx, cropTopPx, cropBottomPx, cropBlankSpace,
            hFlip, vFlip, rotationDeg,
            resamplingFilter.toImaging(),
        )
    } catch (_: Exception) {
        null
    }


private val embeddedTapeCache = EmbeddedCache<TapeStyle, DeferredImage.EmbeddedTape>()

private fun TapeStyle.toEmbedded(styling: Styling): DeferredImage.EmbeddedTape? =
    embeddedTapeCache.get(styling, this) { createEmbedded(styling) }

private fun TapeStyle.createEmbedded(styling: Styling): DeferredImage.EmbeddedTape? {
    val tap = reinterpretTape(this) ?: return null
    try {
        tap.loadMetadata()  // Make sure that if the tape's metadata fails to load, the exception is thrown here.
    } catch (_: IllegalStateException) {
        return null
    }
    val rng = tap.availableRange
    val fadeInTransition = styling.transitionStyles.find { it.name == fadeInTransitionStyleName }?.graph
        ?: Transition.LINEAR
    val fadeOutTransition = styling.transitionStyles.find { it.name == fadeOutTransitionStyleName }?.graph
        ?: Transition.LINEAR
    var inPoint = coerceTimecode(slice.inPoint, tap, styling) ?: rng.start
    var outPoint = coerceTimecode(slice.outPoint, tap, styling) ?: rng.endExclusive
    if (inPoint >= outPoint || inPoint >= rng.endExclusive || outPoint <= rng.start)
        return null
    if (inPoint < rng.start)
        inPoint = rng.start
    if (outPoint > rng.endExclusive)
        outPoint = rng.endExclusive
    return try {
        DeferredImage.EmbeddedTape(
            tap,
            widthPx.value, heightPx.value,
            cropLeftPx, cropRightPx, cropTopPx, cropBottomPx,
            hFlip, vFlip, rotationDeg,
            resamplingFilter.toImaging(),
            leftTemporalMarginFrames, rightTemporalMarginFrames,
            fadeInFrames, fadeInTransition,
            fadeOutFrames, fadeOutTransition,
            inPoint..<outPoint,
            loop,
            when (temporallyJustify) {
                HJustify.LEFT -> DeferredImage.EmbeddedTape.Align.START
                HJustify.CENTER -> DeferredImage.EmbeddedTape.Align.MIDDLE
                HJustify.RIGHT -> DeferredImage.EmbeddedTape.Align.END
            }
        )
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun reinterpretTape(style: TapeStyle): Tape? {
    val tape = style.tape.tape ?: return null
    val spec =
        try {
            tape.spec
        } catch (_: IllegalStateException) {
            return null
        }
    val rep = spec.representation

    val range =
        if (rep.pixelFormat.isFloat || style.range.value == null) rep.range else when (style.range.value) {
            Range.FULL -> Bitmap.Range.FULL
            Range.LIMITED -> Bitmap.Range.LIMITED
        }
    val primaries =
        if (rep.pixelFormat.family == GRAY || style.primaries.value == null) rep.colorSpace.primaries else try {
            ColorSpace.Primaries.of(style.primaries.value)
        } catch (_: IllegalArgumentException) {
            return null
        }
    val transfer =
        if (style.transfer.value == null) rep.colorSpace.transfer else try {
            ColorSpace.Transfer.of(style.transfer.value)
        } catch (_: IllegalArgumentException) {
            return null
        }
    val yuvCoefficients =
        if (rep.pixelFormat.family != YUV || style.yuvCoefficients.value == null) rep.yuvCoefficients else try {
            Bitmap.YUVCoefficients.of(style.yuvCoefficients.value)
        } catch (_: IllegalArgumentException) {
            return null
        }
    val alpha =
        if (!rep.pixelFormat.hasAlpha || style.alpha.value == null) rep.alpha else when (style.alpha.value) {
            Alpha.STRAIGHT -> Bitmap.Alpha.STRAIGHT
            Alpha.PREMULTIPLIED -> Bitmap.Alpha.PREMULTIPLIED
        }
    val scan = if (style.scan.value == null) spec.scan else when (style.scan.value) {
        Scan.PROGRESSIVE -> Bitmap.Scan.PROGRESSIVE
        Scan.INTERLACED_TOP_FIELD_FIRST -> Bitmap.Scan.INTERLACED_TOP_FIELD_FIRST
        Scan.INTERLACED_BOT_FIELD_FIRST -> Bitmap.Scan.INTERLACED_BOT_FIELD_FIRST
    }
    val content = if (style.scan.value == null) spec.content else when (style.scan.value) {
        Scan.PROGRESSIVE -> Bitmap.Content.PROGRESSIVE_FRAME
        Scan.INTERLACED_TOP_FIELD_FIRST, Scan.INTERLACED_BOT_FIELD_FIRST -> Bitmap.Content.INTERLEAVED_FIELDS
    }

    val colorSpace = ColorSpace.of(primaries, transfer)
    if (range == rep.range && colorSpace == rep.colorSpace && yuvCoefficients == rep.yuvCoefficients &&
        alpha == rep.alpha && scan == spec.scan && content == spec.content
    )
        return tape
    else
        try {
            return tape.dependentReinterpretedTape(range, colorSpace, yuvCoefficients, alpha, scan, content)
        } catch (_: IllegalStateException) {
            return null
        }
}

private fun coerceTimecode(tc: Timecode?, tape: Tape, styling: Styling): Timecode? = when {
    tc == null -> null
    tape.fileSeq ->
        try {
            tc.toFrames(styling.global.fps)
        } catch (_: IllegalArgumentException) {
            null
        }
    else -> when (tc) {
        // If the user used the timecode format we need, immediately return.
        is Timecode.Clock -> tc
        // If the user used a frames or a SMPTE timecode, convert it to the clock format using the fixed FPS.
        is Timecode.Frames, is Timecode.SMPTEDropFrame, is Timecode.SMPTENonDropFrame ->
            try {
                tape.fps?.let(tc::toClock)
            } catch (_: RuntimeException) {
                null
            }
        // If the user used an exact frames in second timecode, convert it to the clock format by looking up the
        // referenced frame and taking its clock timecode.
        is Timecode.ExactFramesInSecond ->
            try {
                tape.toClockTimecode(tc)
            } catch (_: Exception) {
                // If the tape has internal errors, it can't be rendered anyway, so don't bother the user.
                null
            }
    }
}


private fun ResamplingFilter.toImaging(): BitmapConverter.ResamplingFilter = when (this) {
    ResamplingFilter.NEAREST_NEIGHBOR -> BitmapConverter.ResamplingFilter.NEAREST_NEIGHBOR
    ResamplingFilter.BILINEAR -> BitmapConverter.ResamplingFilter.BILINEAR
    ResamplingFilter.BICUBIC_MITCHELL_NETRAVALI -> BitmapConverter.ResamplingFilter.BICUBIC_MITCHELL_NETRAVALI
    ResamplingFilter.LANCZOS -> BitmapConverter.ResamplingFilter.LANCZOS
}


private class EmbeddedCache<S : Style, E : Any> {

    // Note that usually, only one Styling is in use at any given time.
    @Volatile private var current: Pair<Styling, MutableMap<S, Optional<E>>>? = null

    fun get(styling: Styling, style: S, create: () -> E?): E? {
        var map = current?.let { (s, m) -> if (s === styling) m else null }
        if (map == null) {
            map = Collections.synchronizedMap(IdentityHashMap())
            current = Pair(styling, map)
        }
        return map.computeIfAbsent(style) { Optional.ofNullable(create()) }.getOrNull()
    }

}


private val MISSING_RECT = Rectangle2D.Double(0.0, 0.0, 200.0, 200.0)

private fun DeferredImage.drawMissing(x: Double, y: Y) = drawShape(
    Coat.Gradient(
        Point2D.Double(0.0, 0.0), Point2D.Double(0.0, MISSING_RECT.height),
        listOf(Coat.Gradient.Stop(Color4f.MISSING_MEDIA_TOP, 0.0), Coat.Gradient.Stop(Color4f.MISSING_MEDIA_BOT, 1.0))
    ),
    MISSING_RECT, x, y, fill = true
)
