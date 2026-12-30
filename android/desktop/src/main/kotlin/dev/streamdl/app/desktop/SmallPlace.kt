package dev.streamdl.app.desktop

import dev.streamdl.app.platform.KeyValueStore
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Size and place of the small window ([SmallWindow]). It always has the shape of the film (its width by its height), and
 * is as large for a wide film as for a square one. The rooms: what the screens have beside their task bars.
 */
internal object SmallPlace {
    enum class Corner(val right: Boolean, val bottom: Boolean) { TopLeft(false, false), TopRight(true, false), BottomLeft(false, true), BottomRight(true, true) }

    /** None narrower or lower: the controls have to fit. */
    const val MIN_WIDTH = 224
    const val MIN_HEIGHT = 126
    private const val MARGIN = 24

    /** So far from a corner the mouse still takes it. */
    const val GRIP = 20
    private const val KEY = "small"
    private const val USUAL = 16.0 / 9

    /** An odd one (or none yet) could make a window nobody can use. */
    private fun shape(of: Double) = if (of.isFinite() && of > 0) of.coerceIn(0.4, 3.0) else USUAL

    private fun sized(width: Double, shape: Double, most: Dimension): Dimension {
        val least = maxOf(MIN_WIDTH.toDouble(), MIN_HEIGHT * shape)
        val wide = width.coerceAtMost(minOf(most.width.toDouble(), most.height * shape)).coerceAtLeast(least)
        return Dimension(wide.roundToInt(), (wide / shape).roundToInt())
    }

    /** The first time: at the bottom right of [room]. */
    fun first(shape: Double, room: Rectangle): Rectangle {
        val width = (room.width * 0.27).coerceIn(320.0, 640.0)
        return at(Corner.BottomRight, resizedTo(width * width / USUAL, shape(shape), room), room)
    }

    /** [saved] for a film of this [shape], on the rooms there are now. Null: that place is gone. */
    fun fit(saved: Rectangle, shape: Double, rooms: List<Rectangle>): Rectangle? {
        val room = roomOf(saved, rooms) ?: return null
        return reshaped(saved, shape, room)
    }

    /** As large as before in another [shape]; the corner that is nearest to one of the [room] stays where it is. */
    fun reshaped(bounds: Rectangle, shape: Double, room: Rectangle): Rectangle {
        val size = resizedTo(bounds.width.toDouble() * bounds.height, shape(shape), room)
        val right = room.x + room.width - (bounds.x + bounds.width) < bounds.x - room.x
        val bottom = room.y + room.height - (bounds.y + bounds.height) < bounds.y - room.y
        val x = if (right) bounds.x + bounds.width - size.width else bounds.x
        val y = if (bottom) bounds.y + bounds.height - size.height else bounds.y
        return inside(Rectangle(Point(x, y), size), room)
    }

    private fun resizedTo(area: Double, shape: Double, room: Rectangle) = sized(sqrt(area * shape), shape, room.size)

    private fun at(corner: Corner, size: Dimension, room: Rectangle) = Rectangle(
        if (corner.right) room.x + room.width - size.width - MARGIN else room.x + MARGIN,
        if (corner.bottom) room.y + room.height - size.height - MARGIN else room.y + MARGIN, size.width, size.height,
    )

    /** All of it can be seen. */
    fun inside(bounds: Rectangle, room: Rectangle) = Rectangle(
        bounds.x.coerceIn(room.x, maxOf(room.x, room.x + room.width - bounds.width)), bounds.y.coerceIn(room.y, maxOf(room.y, room.y + room.height - bounds.height)),
        bounds.width, bounds.height,
    )

    /** The one with most of [bounds]. */
    fun roomOf(bounds: Rectangle, rooms: List<Rectangle>): Rectangle? = rooms.maxByOrNull { area(it.intersection(bounds)) }?.takeIf { it.intersects(bounds) }

    private fun area(of: Rectangle) = if (of.isEmpty) 0L else of.width.toLong() * of.height

    /** Which corner of a window of this [size] the mouse is at, [at] a place in it. Null: at none, it moves the window. */
    fun corner(at: Point, size: Dimension): Corner? = Corner.entries.firstOrNull {
        val x = if (it.right) size.width - at.x else at.x
        val y = if (it.bottom) size.height - at.y else at.y
        x < GRIP && y < GRIP
    }

    /** [from] with one [corner] pulled [by] so much. The other corner stays. */
    fun pulled(from: Rectangle, corner: Corner, by: Point, room: Rectangle): Rectangle {
        val shape = from.width.toDouble() / from.height
        val x = if (corner.right) by.x else -by.x
        val y = if (corner.bottom) by.y else -by.y
        val most = Dimension(
            if (corner.right) room.x + room.width - from.x else from.x + from.width - room.x,
            if (corner.bottom) room.y + room.height - from.y else from.y + from.height - room.y,
        )
        // (What the mouse does more of.)
        val wider = if (abs(x) >= abs(y * shape)) x.toDouble() else y * shape
        val size = sized(from.width + wider, shape, most)
        return Rectangle(if (corner.right) from.x else from.x + from.width - size.width, if (corner.bottom) from.y else from.y + from.height - size.height, size.width, size.height)
    }

    fun save(settings: KeyValueStore, bounds: Rectangle) = settings.putString(KEY, bounds.run { "$x $y $width $height" })

    fun read(settings: KeyValueStore): Rectangle? =
        settings.getString(KEY)?.split(' ')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }?.let { (x, y, w, h) -> Rectangle(x, y, w, h) }
}
