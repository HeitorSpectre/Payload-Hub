package app.payloadhub.core

/** A line of a list on screen: its place in the list, where it starts and how tall it is. */
class Span(val index: Int, val start: Int, val size: Int)

object Reorder {
    /**
     * The place a line dragged by [offset] should take, or null to stay. The edge that leads has to pass the middle of the
     * neighbour: lines are not equally tall (long words wrap), and any looser rule puts a short line back right after it passed a tall one.
     */
    fun target(held: Span, offset: Float, lines: List<Span>): Span? {
        val top = held.start + offset
        return if (offset > 0) lines.filter { it.index > held.index && top + held.size > it.start + it.size / 2f }.maxByOrNull { it.index }
        else lines.filter { it.index < held.index && top < it.start + it.size / 2f }.minByOrNull { it.index }
    }
}
