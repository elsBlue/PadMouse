package com.nytefall.padmouse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** Simple arrow pointer. The tip is drawn at (TIP, TIP) inside the view. */
class CursorView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    val tip = (2 * d)
    val widthPx = (20 * d).toInt()
    val heightPx = (28 * d).toInt()

    private val path = Path().apply {
        moveTo(tip, tip)
        lineTo(tip, tip + 22 * d)
        lineTo(tip + 5.5f * d, tip + 17 * d)
        lineTo(tip + 9.5f * d, tip + 25 * d)
        lineTo(tip + 12.5f * d, tip + 23.5f * d)
        lineTo(tip + 8.5f * d, tip + 15.5f * d)
        lineTo(tip + 15.5f * d, tip + 15.5f * d)
        close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = 0xFFFFFFFF.toInt()
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFF000000.toInt()
        strokeWidth = 1.5f * d; strokeJoin = Paint.Join.ROUND
    }

    var clicking = false
        set(value) { field = value; fill.color = if (value) 0xFF00B4FF.toInt() else 0xFFFFFFFF.toInt(); invalidate() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(widthPx, heightPx)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(path, fill)
        canvas.drawPath(path, stroke)
    }
}
