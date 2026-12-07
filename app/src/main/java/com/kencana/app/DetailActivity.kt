package com.kencana.app

import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class DetailActivity : KencanaActivity() {

    companion object {
        const val EXTRA_PHOTO_PATH = "extra_photo_path"

        /** Urutan item Collection yang sedang tampil (untuk swipe ke foto berikutnya/sebelumnya). */
        const val EXTRA_PHOTO_PATHS = "extra_photo_paths"

        private const val KEY_INDEX = "key_index"
        private const val KEY_PATHS = "key_paths"
    }

    private lateinit var moment: Moment
    private val paths = mutableListOf<String>()
    private var index = 0
    private lateinit var gestures: GestureDetector
    private lateinit var tvCaption: TextView
    private lateinit var infoBox: LinearLayout
    private var activeDialog: Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val extraPath = intent.getStringExtra(EXTRA_PHOTO_PATH)
        val restoredPaths = savedInstanceState?.getStringArrayList(KEY_PATHS)
        if (!restoredPaths.isNullOrEmpty()) {
            paths.addAll(restoredPaths)
            index = savedInstanceState.getInt(KEY_INDEX, 0).coerceIn(0, paths.lastIndex)
        } else {
            intent.getStringArrayExtra(EXTRA_PHOTO_PATHS)?.let { paths.addAll(it) }
            if (extraPath != null && extraPath !in paths) {
                paths.clear()
                paths.add(extraPath)
            }
            index = paths.indexOf(extraPath).coerceAtLeast(0)
        }

        val currentPath = paths.getOrNull(index) ?: extraPath
        val loaded = currentPath?.let { loadMoment(it) }
        if (loaded == null) {
            Toast.makeText(this, R.string.detail_not_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        moment = loaded

        setContentView(R.layout.activity_detail)

        tvCaption = findViewById(R.id.tvCaption)
        infoBox = findViewById(R.id.detailInfoBox)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnMore).setOnClickListener { anchor ->
            MomentActions.showMenu(this, anchor, moment) { updated ->
                if (updated == null) {
                    removeCurrentAndShowNeighbour()
                } else {
                    moment = updated
                    if (moment.isGrid) buildGrid() // menyegarkan status Share to Profile
                    render()
                }
            }
        }

        // Swipe kiri = foto berikutnya, swipe kanan = foto sebelumnya (urutan Collection)
        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (Math.abs(dx) > dp(80) && Math.abs(dx) > Math.abs(dy) * 1.5f && Math.abs(vx) > 600f) {
                    step(if (dx < 0) 1 else -1)
                }
                return false
            }
        })

        showMoment()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_INDEX, index)
        outState.putStringArrayList(KEY_PATHS, ArrayList(paths))
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::gestures.isInitialized) gestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    /** Validasi: foto harus ada dan berada di folder moments milik aplikasi. */
    private fun loadMoment(path: String): Moment? {
        val file = File(path)
        val momentsDir = MomentStore.dir(this).canonicalFile
        return if (file.exists() && file.canonicalFile.parentFile == momentsDir) {
            MomentStore.loadForPhoto(file)
        } else {
            null
        }
    }

    /** Tampilkan [moment] (foto tunggal atau grid Friends Hunt) beserta caption dan infonya. */
    private fun showMoment() {
        val frame = findViewById<View>(R.id.photoFrame)
        val gridBox = findViewById<LinearLayout>(R.id.gridContainer)
        if (moment.isGrid) {
            // Hasil grid Friends Hunt: tampilkan seluruh foto grid
            frame.visibility = View.GONE
            buildGrid()
        } else {
            gridBox.removeAllViews()
            gridBox.visibility = View.GONE
            frame.visibility = View.VISIBLE
            val iv = findViewById<ImageView>(R.id.ivPhoto)
            iv.setImageDrawable(null)
            PhotoLoader.load(moment.photo.absolutePath, 1080, iv)
        }
        render()
    }

    /** Pindah [delta] item (1 = berikutnya, -1 = sebelumnya); item yang sudah tidak ada dilewati. */
    private fun step(delta: Int) {
        var i = index + delta
        while (i in paths.indices) {
            val m = loadMoment(paths[i])
            if (m != null) {
                index = i
                moment = m
                showMoment()
                return
            }
            i += delta
        }
    }

    /** Foto ini baru dihapus: tampilkan tetangganya, atau tutup halaman jika Collection sudah habis. */
    private fun removeCurrentAndShowNeighbour() {
        if (index in paths.indices) paths.removeAt(index)
        var i = index.coerceAtMost(paths.size - 1)
        while (i in paths.indices) {
            val m = loadMoment(paths[i])
            if (m != null) {
                index = i
                moment = m
                showMoment()
                return
            }
            paths.removeAt(i)
            i = i.coerceAtMost(paths.size - 1)
        }
        finish()
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    private fun render() {
        // Caption di bawah foto: tampil hanya jika ada
        val hasCaption = moment.caption.isNotBlank()
        tvCaption.visibility = if (hasCaption) View.VISIBLE else View.GONE
        if (hasCaption) tvCaption.text = moment.caption

        // Informasi foto: baris chip (jenis Hunt, warna target / jumlah foto), lalu tanggal & waktu
        infoBox.removeAllViews()
        val hunt = HuntColors.find(moment.colorKey)
        val typeLabel = when (moment.source) {
            MomentStore.SOURCE_COLOR_HUNT -> getString(R.string.filter_color_hunt)
            MomentStore.SOURCE_FRIENDS_HUNT -> getString(R.string.filter_friends_hunt)
            else -> getString(R.string.filter_camera_moments)
        }
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        chips.addView(infoChip(typeLabel, null, true))
        if (moment.isGrid) {
            chips.addView(infoChip(getString(R.string.detail_photo_count_format, moment.gridPhotos.size), null, false))
        } else if (hunt != null) {
            chips.addView(infoChip(getString(hunt.name), getColor(hunt.color), false))
        }
        infoBox.addView(chips)

        val created = Date(moment.createdAt)
        val locale = Locale.getDefault()
        infoBox.addView(TextView(this).apply {
            text = getString(
                R.string.detail_info_format,
                DateFormat.getDateInstance(DateFormat.LONG, locale).format(created),
                DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(created)
            )
            textSize = 13f
            setTextColor(getColor(R.color.secondary_text))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
    }

    /** Chip kecil bergaya KENCANA: jenis Hunt (tebal) atau warna target (dengan titik warna). */
    private fun infoChip(label: String, dotColor: Int?, strong: Boolean): TextView =
        TextView(this).apply {
            text = label
            textSize = 12f
            setTypeface(typeface, if (strong) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            setTextColor(getColor(if (strong) R.color.deep_forest else R.color.primary_text))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(getColor(R.color.surface_secondary))
            }
            if (dotColor != null) {
                val dot = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(dotColor)
                    setStroke(dp(1), getColor(R.color.divider_color))
                    setSize(dp(10), dp(10))
                }
                setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
                compoundDrawablePadding = dp(6)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4); marginEnd = dp(4) }
        }

    /** Susun seluruh foto grid Friends Hunt sesuai jumlah kolom grid room. */
    private fun buildGrid() {
        val container = findViewById<LinearLayout>(R.id.gridContainer)
        container.removeAllViews()
        container.visibility = View.VISIBLE

        val photos = moment.gridPhotos
        val columns = moment.gridColumns
        val rows = (photos.size + columns - 1) / columns
        val gap = dp(6)
        // Lebar layar - padding halaman (12dp x2)
        val side = (resources.displayMetrics.widthPixels - dp(24) - gap * (columns - 1)) / columns

        for (row in 0 until rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (row > 0) topMargin = gap }
            }
            for (c in 0 until columns) {
                val index = row * columns + c
                if (index >= photos.size) break

                val cell = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(side, side).apply {
                        if (c > 0) marginStart = gap
                    }
                    setBackgroundResource(R.drawable.bg_thumb)
                    clipToOutline = true
                }
                val file = photos[index]
                if (file != null) {
                    val image = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = FrameLayout.LayoutParams(side, side)
                        contentDescription = getString(R.string.hg_cd_cell_format, index + 1)
                    }
                    PhotoLoader.load(file.absolutePath, 480, image)
                    cell.addView(image)
                }
                val info = moment.gridCells.getOrNull(index)
                // Titik warna target kotak ini
                val hunt = info?.colorKey?.let { HuntColors.find(it) }
                if (hunt != null) {
                    val dot = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(getColor(hunt.color))
                        setStroke(dp(2), getColor(R.color.soft_white))
                    }
                    cell.addView(View(this).apply {
                        background = dot
                        layoutParams = FrameLayout.LayoutParams(dp(16), dp(16), Gravity.TOP or Gravity.START)
                            .apply { setMargins(dp(6), dp(6), 0, 0) }
                    })
                }
                // Team: tandai kontribusi pemain lain dengan namanya
                val myUid = FirebaseAuth.getInstance().currentUser?.uid
                if (info != null && info.ownerName.isNotEmpty() && info.ownerUid != myUid) {
                    cell.addView(TextView(this).apply {
                        text = info.ownerName.take(10)
                        textSize = 10f
                        setTextColor(getColor(R.color.soft_white))
                        setBackgroundColor(0x66000000)
                        setPadding(dp(6), dp(2), dp(6), dp(2))
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM or Gravity.END
                        )
                    })
                }
                rowLayout.addView(cell)
            }
            container.addView(rowLayout)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}