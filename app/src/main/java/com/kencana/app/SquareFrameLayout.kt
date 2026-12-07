package com.kencana.app

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * FrameLayout yang selalu persegi (rasio 1:1).
 * - Di ruang terbatas (halaman kamera): sisi = yang terkecil antara lebar dan tinggi.
 * - Di dalam ScrollView (tinggi tak terbatas): sisi = lebar.
 */
class SquareFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)

        val side = if (heightMode == MeasureSpec.UNSPECIFIED) width else minOf(width, height)
        val squareSpec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
        super.onMeasure(squareSpec, squareSpec)
    }
}