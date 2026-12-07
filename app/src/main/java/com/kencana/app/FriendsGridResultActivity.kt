package com.kencana.app

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Hasil Friends Hunt yang sudah disimpan, dibuka dari Collection: seluruh foto grid dan caption.
 * Hanya membaca data lokal (tidak butuh koneksi dan tidak bergantung pada status room).
 */
class FriendsGridResultActivity : KencanaComponentActivity() {

    companion object {
        const val EXTRA_ROOM_CODE = "extra_room_code"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val code = RoomRepository.normalizeCode(intent.getStringExtra(EXTRA_ROOM_CODE).orEmpty())
        val grid = if (RoomRepository.isValidCode(code)) FriendsGridStore.loadSaved(this, code) else null
        if (grid == null) {
            Toast.makeText(this, R.string.gr_not_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setContentView(R.layout.activity_friends_grid_result)
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        val columns = RoomRepository.columnsFor(grid.size)
        val rows = (grid.size + columns - 1) / columns
        findViewById<TextView>(R.id.tvGridInfo).text =
            getString(R.string.hp_subtitle_format, grid.size, columns, rows)

        val savedAt = File(FriendsGridStore.dir(this, code), FriendsGridStore.GRID_FILE).lastModified()
        findViewById<TextView>(R.id.tvGridMeta).text = getString(
            R.string.gr_meta_format,
            code,
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
                .format(Date(savedAt))
        )

        val tvCaption = findViewById<TextView>(R.id.tvGridCaption)
        tvCaption.visibility = if (grid.caption.isNotBlank()) View.VISIBLE else View.GONE
        tvCaption.text = grid.caption

        buildGrid(code, grid, columns, rows)
    }

    private fun buildGrid(code: String, grid: LocalGrid, columns: Int, rows: Int) {
        val container = findViewById<LinearLayout>(R.id.gridContainer)
        val gap = dp(6)
        val available = resources.displayMetrics.widthPixels - dp(40) - dp(16)
        val side = (available - gap * (columns - 1)) / columns

        for (row in 0 until rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (row > 0) topMargin = gap
                }
            }
            for (c in 0 until columns) {
                val index = row * columns + c
                if (index >= grid.size) break

                val bg = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(getColor(R.color.surface_secondary))
                }
                val cell = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(side, side).apply {
                        if (c > 0) marginStart = gap
                    }
                    background = bg
                    clipToOutline = true
                    contentDescription = getString(R.string.hg_cd_cell_format, index + 1)
                }
                val photo = FriendsGridStore.photoFile(this, code, grid, index)
                if (photo != null) {
                    val image = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = FrameLayout.LayoutParams(side, side)
                    }
                    PhotoLoader.load(photo.absolutePath, 480, image)
                    cell.addView(image)
                }
                cell.addView(TextView(this).apply {
                    text = (index + 1).toString()
                    textSize = 11f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(getColor(R.color.soft_white))
                    setBackgroundColor(0x66000000)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    layoutParams = FrameLayout.LayoutParams(
                        WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START
                    )
                })
                rowLayout.addView(cell)
            }
            container.addView(rowLayout)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}