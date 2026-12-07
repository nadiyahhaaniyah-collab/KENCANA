package com.kencana.app

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/** Layar pilih warna Color Hunt: tepat sembilan kategori, tidak bisa ditambah. */
class ColorHuntActivity : KencanaComponentActivity() {

    private val tiles = mutableMapOf<String, TextView>()
    private val ioExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_color_hunt)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        buildTiles()
    }

    override fun onResume() {
        super.onResume()
        // Perbarui jumlah foto tiap warna (misalnya setelah kembali dari kamera)
        refreshCounts()
    }

    override fun onDestroy() {
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun buildTiles() {
        val container = findViewById<LinearLayout>(R.id.tileContainer)

        HuntColors.all.chunked(3).forEach { rowItems ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(108)).apply {
                    bottomMargin = dp(12)
                }
            }

            rowItems.forEach { item ->
                val tileBackground = ContextCompat.getDrawable(this, R.drawable.bg_color_tile)!!
                    .mutate() as GradientDrawable
                tileBackground.setColor(getColor(item.color))

                val tile = TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                        marginStart = dp(6)
                        marginEnd = dp(6)
                    }
                    background = tileBackground
                    gravity = Gravity.BOTTOM or Gravity.START
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                    setTextColor(
                        getColor(if (item.darkText) R.color.hunt_dark_text else R.color.soft_white)
                    )
                    textSize = 14f
                    contentDescription = getString(R.string.cd_color_tile, getString(item.name))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { openHuntCamera(item) }
                }
                tiles[item.key] = tile
                setTileText(item, null)
                row.addView(tile)
            }
            container.addView(row)
        }
    }

    /** Baca jumlah foto per warna di thread background, lalu tampilkan di kotak warna. */
    private fun refreshCounts() {
        ioExecutor.execute {
            val counts = MomentStore.countByColor(this)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                HuntColors.all.forEach { item -> setTileText(item, counts[item.key] ?: 0) }
            }
        }
    }

    /** Nama warna (tebal) dan, jika sudah dimuat, jumlah foto di baris kedua. */
    private fun setTileText(item: HuntColor, count: Int?) {
        val tile = tiles[item.key] ?: return
        val label = getString(item.name)

        val text = SpannableStringBuilder(label)
        text.setSpan(StyleSpan(Typeface.BOLD), 0, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (count != null) {
            text.append("\n")
            val start = text.length
            text.append(getString(R.string.hunt_count_format, count))
            text.setSpan(
                RelativeSizeSpan(0.85f), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        tile.text = text
    }

    private fun openHuntCamera(item: HuntColor) {
        startActivity(
            Intent(this, ColorHuntCameraActivity::class.java)
                .putExtra(ColorHuntCameraActivity.EXTRA_COLOR_KEY, item.key)
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}