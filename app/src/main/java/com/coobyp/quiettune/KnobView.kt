package com.coobyp.quiettune

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.*

/**
 * A big tuning knob. Turning it reports a change in octaves:
 * coarse = 1 octave per full turn, fine = 1/12 octave per full turn.
 */
class KnobView(ctx: Context) : View(ctx) {
    var fine = false
    var onTurn: ((Double) -> Unit)? = null
    private var angle = 0.0          // drawn rotation, radians
    private var lastTouch = Double.NaN
    private var tickAcc = 0.0

    private val face = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF16241F.toInt() }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF00463C.toInt(); style = Paint.Style.STROKE }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A5A52.toInt(); strokeCap = Paint.Cap.ROUND }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF6F59.toInt(); strokeCap = Paint.Cap.ROUND }

    override fun onMeasure(w: Int, h: Int) {
        val s = MeasureSpec.getSize(w)
        setMeasuredDimension(s, (s * 0.8).toInt())
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = min(width, height) / 2f * 0.9f
        rim.strokeWidth = r * 0.08f
        tick.strokeWidth = r * 0.025f
        mark.strokeWidth = r * 0.07f
        c.drawCircle(cx, cy, r, face)
        c.drawCircle(cx, cy, r, rim)
        for (i in 0 until 36) {
            val a = angle + i * PI / 18
            val r1 = r * 0.78f; val r2 = r * 0.88f
            c.drawLine(cx + (r1 * sin(a)).toFloat(), cy - (r1 * cos(a)).toFloat(),
                cx + (r2 * sin(a)).toFloat(), cy - (r2 * cos(a)).toFloat(), tick)
        }
        val r1 = r * 0.25f; val r2 = r * 0.7f
        c.drawLine(cx + (r1 * sin(angle)).toFloat(), cy - (r1 * cos(angle)).toFloat(),
            cx + (r2 * sin(angle)).toFloat(), cy - (r2 * cos(angle)).toFloat(), mark)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val a = atan2((e.x - width / 2f).toDouble(), -(e.y - height / 2f).toDouble())
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lastTouch = a; parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> {
                if (!lastTouch.isNaN()) {
                    var d = a - lastTouch
                    if (d > PI) d -= 2 * PI
                    if (d < -PI) d += 2 * PI
                    lastTouch = a
                    angle += d
                    val perTurn = if (fine) 1.0 / 12 else 1.0
                    onTurn?.invoke(d / (2 * PI) * perTurn)
                    tickAcc += abs(d)
                    if (tickAcc > PI / 18) { tickAcc = 0.0; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                lastTouch = Double.NaN; parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
}
