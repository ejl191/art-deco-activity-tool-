package com.ejl191.outings.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.ejl191.outings.core.Group
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Art deco line art on a plain Canvas, so the app and the widget draw exactly the same shapes. */
object Glyphs {
    fun stroke(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width
    }

    fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    /** A five-pointed star. */
    fun star(cx: Float, cy: Float, r: Float): Path = Path().apply {
        for (i in 0 until 10) {
            val a = -PI / 2 + i * PI / 5
            val reach = if (i % 2 == 0) r else r * 0.42f
            val x = cx + (cos(a) * reach).toFloat()
            val y = cy + (sin(a) * reach).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    /** A thumb pointing up, or down. */
    fun thumb(cx: Float, cy: Float, r: Float, up: Boolean): Path = Path().apply {
        val y = if (up) 1f else -1f
        fun at(px: Float, py: Float) = (cx + px * r) to (cy + py * r * y)
        fun shape(vararg p: Pair<Float, Float>) { p.forEachIndexed { i, (x, v) -> if (i == 0) moveTo(x, v) else lineTo(x, v) }; close() }
        shape(at(-0.95f, -0.12f), at(-0.55f, -0.12f), at(-0.55f, 0.85f), at(-0.95f, 0.85f))
        shape(at(-0.38f, -0.08f), at(0f, -0.92f), at(0.26f, -0.92f), at(0.36f, -0.62f), at(0.22f, -0.12f), at(0.86f, -0.12f), at(0.95f, 0.1f), at(0.72f, 0.78f), at(0.58f, 0.85f), at(-0.38f, 0.85f))
    }

    /** An hourglass, for "not now". */
    fun hourglass(cx: Float, cy: Float, r: Float): Path = Path().apply {
        moveTo(cx - r * 0.7f, cy - r * 0.9f); lineTo(cx + r * 0.7f, cy - r * 0.9f)
        moveTo(cx - r * 0.7f, cy + r * 0.9f); lineTo(cx + r * 0.7f, cy + r * 0.9f)
        moveTo(cx - r * 0.5f, cy - r * 0.9f); lineTo(cx + r * 0.5f, cy + r * 0.9f); lineTo(cx - r * 0.5f, cy + r * 0.9f); lineTo(cx + r * 0.5f, cy - r * 0.9f)
    }

    /** A large emblem for each group of places, standing on ([cx], [base]) and [h] tall. */
    fun emblem(c: Canvas, group: Group, cx: Float, base: Float, h: Float, line: Paint, solid: Paint) {
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) = c.drawLine(cx + x1 * h, base - y1 * h, cx + x2 * h, base - y2 * h, line)
        when (group) {
            Group.SEE -> { // A stepped tower.
                val steps = listOf(0.34f to 0.30f, 0.25f to 0.52f, 0.16f to 0.70f, 0.08f to 0.84f)
                var under = 0f
                for ((w, top) in steps) { line(-w, under, -w, top); line(w, under, w, top); line(-w, top, w, top); under = top }
                line(0f, 0.84f, 0f, 1f)
                for (x in listOf(-0.05f, 0.05f)) line(x, 0f, x, 0.70f)
                for (x in listOf(-0.14f, 0.14f)) line(x, 0f, x, 0.52f)
                for (x in listOf(-0.24f, 0.24f)) line(x, 0f, x, 0.30f)
                line(-0.42f, 0f, 0.42f, 0f)
            }
            Group.DO -> { // A fan palm.
                line(-0.02f, 0f, -0.02f, 0.46f); line(0.02f, 0f, 0.02f, 0.46f)
                for (i in 0..10) { val a = PI * i / 10; val r = if (i % 2 == 0) 0.5f else 0.4f; line((cos(a) * 0.08).toFloat(), 0.46f + (sin(a) * 0.08).toFloat(), (cos(a) * r).toFloat(), 0.46f + (sin(a) * r).toFloat()) }
                c.drawArc(RectF(cx - 0.4f * h, base - 0.86f * h, cx + 0.4f * h, base - 0.06f * h), 180f, 180f, false, line)
                line(-0.3f, 0f, 0.3f, 0f); line(-0.2f, -0.04f, 0.2f, -0.04f)
            }
            Group.EAT -> { // A coupe glass.
                c.drawArc(RectF(cx - 0.4f * h, base - 1.02f * h, cx + 0.4f * h, base - 0.42f * h), 0f, 180f, false, line)
                line(-0.4f, 0.72f, 0.4f, 0.72f); line(0f, 0.42f, 0f, 0.05f); line(-0.22f, 0.03f, 0.22f, 0.03f); line(-0.14f, 0.07f, 0.14f, 0.07f)
                for ((x, y) in listOf(-0.16f to 0.62f, 0.02f to 0.54f, 0.15f to 0.64f)) diamond(c, cx + x * h, base - y * h, 0.025f * h, solid)
                for (i in 1..5) { val a = PI * i / 6; line((cos(a) * 0.1).toFloat(), 0.78f + (sin(a) * 0.06).toFloat(), (cos(a) * 0.24).toFloat(), 0.78f + (sin(a) * 0.22).toFloat()) }
            }
            Group.EVENTS -> { // Searchlights on opening night.
                for (s in listOf(-1f, 1f)) { line(s * 0.17f, 0.1f, s * 0.95f, 0.72f); line(s * 0.1f, 0.14f, s * 0.42f, 0.98f); line(s * 0.07f, 0.06f, s * 0.21f, 0.06f); line(s * 0.17f, 0.1f, s * 0.1f, 0.14f) }
                c.drawPath(star(cx, base - 0.78f * h, 0.11f * h), solid)
                line(-0.5f, 0f, 0.5f, 0f)
            }
        }
    }

    fun diamond(c: Canvas, cx: Float, cy: Float, r: Float, p: Paint) = c.drawPath(Path().apply {
        moveTo(cx, cy - r); lineTo(cx + r, cy); lineTo(cx, cy + r); lineTo(cx - r, cy); close()
    }, p)

    /** A fan of rays rising from ([cx], [cy]). */
    fun sunburst(c: Canvas, cx: Float, cy: Float, inner: Float, outer: Float, rays: Int, p: Paint) {
        for (i in 0..rays) {
            val a = PI + PI * i / rays
            c.drawLine(
                cx + (cos(a) * inner).toFloat(), cy + (sin(a) * inner).toFloat(),
                cx + (cos(a) * outer).toFloat(), cy + (sin(a) * outer).toFloat(), p,
            )
        }
    }

    /** Rectangle with ziggurat-stepped corners. */
    fun steppedFrame(b: RectF, step: Float): Path = Path().apply {
        moveTo(b.left + 2 * step, b.top)
        lineTo(b.right - 2 * step, b.top); lineTo(b.right - 2 * step, b.top + step)
        lineTo(b.right - step, b.top + step); lineTo(b.right - step, b.top + 2 * step); lineTo(b.right, b.top + 2 * step)
        lineTo(b.right, b.bottom - 2 * step); lineTo(b.right - step, b.bottom - 2 * step)
        lineTo(b.right - step, b.bottom - step); lineTo(b.right - 2 * step, b.bottom - step); lineTo(b.right - 2 * step, b.bottom)
        lineTo(b.left + 2 * step, b.bottom); lineTo(b.left + 2 * step, b.bottom - step)
        lineTo(b.left + step, b.bottom - step); lineTo(b.left + step, b.bottom - 2 * step); lineTo(b.left, b.bottom - 2 * step)
        lineTo(b.left, b.top + 2 * step); lineTo(b.left + step, b.top + 2 * step)
        lineTo(b.left + step, b.top + step); lineTo(b.left + 2 * step, b.top + step)
        close()
    }
}
