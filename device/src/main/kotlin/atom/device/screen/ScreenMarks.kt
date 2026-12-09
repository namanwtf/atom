package atom.device.screen

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/**
 * Marks drawn on a read_screen screenshot, so a model that reads images can tie what it sees to the outline and to
 * tap coordinates: each element of the latest read gets a thin box and its id ("n12") in a corner, and a light grid
 * is labelled in screen pixels every [gridStep] pixels. Where the outline has few or no elements (games, maps,
 * canvas or Flutter screens) the grid still gives exact tap x,y, with no dividing by the image's scale.
 *
 * [plan] and [gridStep] are pure, so they are unit tested; [draw] paints the plan on a bitmap.
 */
internal object ScreenMarks {
    /** At most this many element boxes: past it the image gets too busy to read. */
    const val MAX_MARKS = 60

    class Mark(val id: String, val box: Box)

    class Plan(val marks: List<Mark>, val step: Int, val width: Int, val height: Int)

    /**
     * Which elements of [boxes] (id to screen box) are drawn on a [width]x[height] screenshot: on screen, not empty,
     * at least 8 px each way, and not a container covering more than half the screen. Smallest first when there are
     * more than [MAX_MARKS] (buttons and icons over the panels holding them), then in the outline's id order.
     */
    fun plan(boxes: Map<String, Box>, width: Int, height: Int): Plan {
        val screen = Box(0, 0, width, height)
        val screenArea = width.toLong() * height
        val kept = boxes.mapNotNull { (id, raw) ->
            val box = raw.clampTo(screen)
            val area = box.width.toLong() * box.height
            if (box.isEmpty || box.width < 8 || box.height < 8 || area * 2 > screenArea) null else Mark(id, box)
        }
        val chosen = if (kept.size <= MAX_MARKS) kept else kept.sortedBy { it.box.width.toLong() * it.box.height }.take(MAX_MARKS)
        return Plan(chosen.sortedBy { idNumber(it.id) }, gridStep(width), width, height)
    }

    /** A round grid spacing near a sixth of the screen's width: 100, 200, 250 or 500 px and so on. */
    fun gridStep(width: Int): Int {
        val target = width / 6.0
        val steps = listOf(50, 100, 200, 250, 500, 1000, 2000)
        return steps.minByOrNull { kotlin.math.abs(it - target) } ?: 200
    }

    private fun idNumber(id: String): Int = id.removePrefix("n").toIntOrNull() ?: Int.MAX_VALUE

    /** What the screenshot's note says about the marks. */
    fun note(plan: Plan): String = buildString {
        if (plan.marks.isNotEmpty()) {
            append("Element ids from the outline are drawn on it (a box with its id, such as n12): tap those by id. ")
        }
        append("The grid is labelled in screen pixels every ${plan.step} px: use those numbers for tap x,y.")
    }

    /** Paints [plan] on [bitmap] (made mutable if it is not); returns the bitmap that carries the marks. */
    fun draw(bitmap: Bitmap, plan: Plan): Bitmap {
        val out = if (bitmap.isMutable) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, true).also { bitmap.recycle() }
        val canvas = Canvas(out)
        val unit = out.width / 360f // 3 px on a 1080 px wide screen
        val grid = Paint().apply {
            color = Color.argb(70, 0, 160, 255)
            strokeWidth = maxOf(1f, unit * 0.6f)
        }
        val gridText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 0, 90, 200)
            textSize = unit * 8f
            typeface = Typeface.DEFAULT_BOLD
        }
        val gridBack = Paint().apply { color = Color.argb(170, 255, 255, 255) }
        var x = plan.step
        while (x < plan.width) {
            canvas.drawLine(x.toFloat(), 0f, x.toFloat(), plan.height.toFloat(), grid)
            label(canvas, x.toString(), x + unit, unit * 9f, gridText, gridBack, unit)
            x += plan.step
        }
        var y = plan.step
        while (y < plan.height) {
            canvas.drawLine(0f, y.toFloat(), plan.width.toFloat(), y.toFloat(), grid)
            label(canvas, y.toString(), unit, y - unit, gridText, gridBack, unit)
            y += plan.step
        }
        val box = Paint().apply {
            style = Paint.Style.STROKE
            color = Color.argb(220, 255, 0, 170)
            strokeWidth = maxOf(1f, unit * 0.8f)
        }
        val idText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = unit * 9f
            typeface = Typeface.DEFAULT_BOLD
        }
        val idBack = Paint().apply { color = Color.argb(215, 200, 0, 140) }
        for (m in plan.marks) {
            val b = m.box
            canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), box)
            label(canvas, m.id, b.left + unit, b.top + unit * 9.5f, idText, idBack, unit)
        }
        return out
    }

    /** [text] with its baseline at ([x], [y]) on a filled box. */
    private fun label(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint, back: Paint, unit: Float) {
        val w = paint.measureText(text)
        val fm = paint.fontMetrics
        canvas.drawRect(x - unit * 0.6f, y + fm.ascent - unit * 0.3f, x + w + unit * 0.6f, y + fm.descent + unit * 0.3f, back)
        canvas.drawText(text, x, y, paint)
    }
}
