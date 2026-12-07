package com.kencana.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Menggambar empat sudut bracket putih di atas pratinjau kamera.
 * Hanya hiasan visual / panduan bingkai, bukan bagian dari foto.
 */
class CornerBracketsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val inset = 18f * density
    private val length = 34f * density
    private val radius = 14f * density

    // Bracket pojok kiri atas; pojok lain didapat dengan memutar kanvas.
    private val corner = Path().apply {
        moveTo(inset, inset + length)
        lineTo(inset, inset + radius)
        arcTo(RectF(inset, inset, inset + 2 * radius, inset + 2 * radius), 180f, 90f)
        lineTo(inset + length, inset)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        for (i in 0 until 4) {
            canvas.save()
            canvas.rotate(90f * i, cx, cy)
            canvas.drawPath(corner, paint)
            canvas.restore()
        }
    }
}