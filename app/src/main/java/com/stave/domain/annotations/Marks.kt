package com.stave.domain.annotations

import com.stave.domain.model.PageCrop
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * One mark drawn on a page. Positions and sizes are fractions of the whole (uncropped) page,
 * so marks stay put when you crop margins, and look the same at any zoom or export size.
 */
@Serializable
sealed interface Mark {
    /** ARGB. */
    val color: Int
}

enum class InkTool { PEN, HIGHLIGHTER }

/** Freehand ink. [points] holds x, y, pressure triples. */
@Serializable @SerialName("ink")
data class InkMark(
    val tool: InkTool,
    override val color: Int,
    /** Line width as a fraction of the page width. */
    val width: Float,
    val points: List<Float>,
) : Mark {
    val count get() = points.size / 3
    fun x(i: Int) = points[i * 3]
    fun y(i: Int) = points[i * 3 + 1]
    fun pressure(i: Int) = points[i * 3 + 2]
}

@Serializable @SerialName("text")
data class TextMark(
    val x: Float,
    val y: Float,
    val text: String,
    override val color: Int,
    /** Text height as a fraction of the page width. */
    val size: Float,
) : Mark

enum class ShapeKind(val label: String) {
    LINE("Line"), ARROW("Arrow"), RECTANGLE("Box"), ELLIPSE("Circle"), CRESCENDO("Crescendo"), DECRESCENDO("Decrescendo")
}

@Serializable @SerialName("shape")
data class ShapeMark(
    val kind: ShapeKind,
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    override val color: Int,
    val width: Float,
) : Mark

/** Music symbols placed with one tap. */
enum class Stamp(val label: String, val spoken: String) {
    FINGER_1("1", "Finger 1"), FINGER_2("2", "Finger 2"), FINGER_3("3", "Finger 3"), FINGER_4("4", "Finger 4"), FINGER_5("5", "Finger 5"),
    PP("pp", "Pianissimo"), P("p", "Piano"), MP("mp", "Mezzo piano"), MF("mf", "Mezzo forte"), F("f", "Forte"), FF("ff", "Fortissimo"),
    BREATH("’", "Breath mark"), UP_BOW("V", "Up bow"), DOWN_BOW("⊓", "Down bow"),
    ACCENT(">", "Accent"), FERMATA("𝄐", "Fermata"), GLASSES("👓", "Watch out"),
}

@Serializable @SerialName("stamp")
data class StampMark(
    val stamp: Stamp,
    val x: Float,
    val y: Float,
    /** Symbol height as a fraction of the page width. */
    val size: Float,
    override val color: Int,
) : Mark

/** A mark saved on one page of one layer. */
data class Annotation(val id: Long = 0, val scoreId: Long, val layerId: Long, val page: Int, val mark: Mark)

data class AnnotationLayer(val id: Long = 0, val scoreId: Long, val name: String, val visible: Boolean = true, val position: Int = 0)

object MarkJson {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(mark: Mark): String = json.encodeToString(Mark.serializer(), mark)
    fun decode(text: String): Mark? = runCatching { json.decodeFromString(Mark.serializer(), text) }.getOrNull()
}

/** Converting between what's on screen (the cropped page) and the stored whole-page fractions. */
object PageSpace {
    fun toPage(fx: Float, fy: Float, crop: PageCrop): Pair<Float, Float> =
        (crop.left + fx * (1f - crop.left - crop.right)) to (crop.top + fy * (1f - crop.top - crop.bottom))

    fun toView(x: Float, y: Float, crop: PageCrop): Pair<Float, Float> =
        ((x - crop.left) / (1f - crop.left - crop.right)) to ((y - crop.top) / (1f - crop.top - crop.bottom))
}

/**
 * Eraser hit test: does a touch at (x, y) with [radius] (all in page fractions, with
 * [aspect] = page height / width so distances are true) touch [mark]?
 */
object MarkHits {
    fun hits(mark: Mark, x: Float, y: Float, radius: Float, aspect: Float): Boolean {
        fun dist(ax: Float, ay: Float, bx: Float, by: Float) = hypot(ax - bx, (ay - by) * aspect)
        return when (mark) {
            is InkMark -> {
                val r = radius + mark.width / 2
                (0 until mark.count).any { i ->
                    if (i == 0) dist(mark.x(0), mark.y(0), x, y) <= r
                    else segmentDistance(x, y, mark.x(i - 1), mark.y(i - 1), mark.x(i), mark.y(i), aspect) <= r
                }
            }
            is ShapeMark -> when (mark.kind) {
                ShapeKind.RECTANGLE, ShapeKind.ELLIPSE ->
                    x in min(mark.x0, mark.x1) - radius..max(mark.x0, mark.x1) + radius &&
                        y in min(mark.y0, mark.y1) - radius / aspect..max(mark.y0, mark.y1) + radius / aspect
                else -> segmentDistance(x, y, mark.x0, mark.y0, mark.x1, mark.y1, aspect) <= radius + mark.width
            }
            is TextMark -> {
                val w = mark.size * 0.62f * mark.text.length.coerceAtLeast(1)
                val h = mark.size / aspect
                x in mark.x - radius..mark.x + w + radius && y in mark.y - h - radius / aspect..mark.y + radius / aspect
            }
            is StampMark -> abs(x - mark.x) <= mark.size / 2 + radius && abs(y - mark.y) * aspect <= mark.size / 2 + radius
        }
    }

    /** Distance from a point to a segment, with y scaled by [aspect]. */
    fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float, aspect: Float): Float {
        val vx = bx - ax
        val vy = (by - ay) * aspect
        val wx = px - ax
        val wy = (py - ay) * aspect
        val len2 = vx * vx + vy * vy
        val t = if (len2 == 0f) 0f else ((wx * vx + wy * vy) / len2).coerceIn(0f, 1f)
        return hypot(wx - t * vx, wy - t * vy)
    }

    /**
     * Thins a freshly drawn stroke: drops points closer than [minStep] to the last kept one,
     * so long strokes stay small without changing their shape.
     */
    fun simplify(points: List<Float>, minStep: Float, aspect: Float): List<Float> {
        if (points.size <= 6) return points
        val out = ArrayList<Float>(points.size)
        out += points[0]; out += points[1]; out += points[2]
        var lx = points[0]
        var ly = points[1]
        var i = 3
        while (i < points.size - 3) {
            if (hypot(points[i] - lx, (points[i + 1] - ly) * aspect) >= minStep) {
                out += points[i]; out += points[i + 1]; out += points[i + 2]
                lx = points[i]; ly = points[i + 1]
            }
            i += 3
        }
        out += points[points.size - 3]; out += points[points.size - 2]; out += points[points.size - 1]
        return out
    }
}

/** Layer names offered when adding one. */
val SuggestedLayers = listOf("Rehearsal", "Teacher", "Concert")
