package com.kencana.app

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/** Mengecilkan foto agar muat di Firestore (maks. sisi 720 px, JPEG di bawah batas ukuran). */
object PhotoCodec {

    private val MAX_SIDES = intArrayOf(720, 540, 360)
    private val QUALITIES = intArrayOf(80, 70, 60, 50, 40, 30)

    fun compress(path: String, maxBytes: Int = RoomRepository.MAX_PHOTO_BYTES): ByteArray? {
        val base = PhotoLoader.loadBitmap(path, 720) ?: return null
        try {
            for (maxSide in MAX_SIDES) {
                val longest = maxOf(base.width, base.height)
                val scaled = if (longest > maxSide) {
                    val factor = maxSide.toFloat() / longest
                    Bitmap.createScaledBitmap(
                        base,
                        (base.width * factor).toInt().coerceAtLeast(1),
                        (base.height * factor).toInt().coerceAtLeast(1),
                        true
                    )
                } else {
                    base
                }
                try {
                    for (quality in QUALITIES) {
                        val out = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                        if (out.size() <= maxBytes) return out.toByteArray()
                    }
                } finally {
                    if (scaled !== base) scaled.recycle()
                }
            }
            return null
        } finally {
            base.recycle()
        }
    }
}