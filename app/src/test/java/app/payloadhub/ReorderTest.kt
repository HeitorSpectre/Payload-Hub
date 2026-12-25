package app.payloadhub

import app.payloadhub.core.Reorder
import app.payloadhub.core.Span
import org.junit.Assert.*
import org.junit.Test

class ReorderTest {
    /** Drags a line pixel by pixel like the screen does and returns every order the list went through. */
    private fun drag(heights: List<Int>, from: Int, way: Int): List<List<Int>> {
        var order = heights.indices.toList(); var offset = 0f; val seen = mutableListOf(order)
        repeat(heights.sum() + 100) {
            offset += way
            var y = 0
            val lines = order.mapIndexed { i, id -> Span(i, y, heights[id]).also { y += heights[id] + 8 } }
            val held = lines[order.indexOf(from)]
            val over = Reorder.target(held, offset, lines) ?: return@repeat
            offset += if (over.index > held.index) held.start - (over.start + over.size - held.size) else held.start - over.start
            order = order.toMutableList().apply { add(over.index, removeAt(held.index)) }
            seen += order
        }
        return seen
    }

    @Test fun `each neighbour is passed once however tall it is`() {
        for (h in listOf(listOf(56, 56, 56), listOf(56, 93, 56), listOf(93, 56, 140), listOf(40, 200, 40))) {
            assertEquals(listOf(listOf(0, 1, 2), listOf(1, 0, 2), listOf(1, 2, 0)), drag(h, 0, 1))
            assertEquals(listOf(listOf(0, 1, 2), listOf(0, 2, 1), listOf(2, 0, 1)), drag(h, 2, -1))
        }
    }

    @Test fun `a small movement changes nothing`() = assertNull(Reorder.target(Span(0, 0, 56), 20f, listOf(Span(0, 0, 56), Span(1, 64, 93))))
}
