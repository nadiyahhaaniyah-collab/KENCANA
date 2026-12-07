package com.kencana.app

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Hasil Hunt: ringkasan satu room Friends Hunt untuk SEMUA peserta room yang sama.
 * - Info room/mode, jumlah peserta, skor/progres, dan daftar peserta dengan tombol "Lihat Grid".
 * - Team Hunt: hasil tim + kontribusi tiap pemain.
 * Memakai data yang sudah ada (rooms/{kode}, rooms/{kode}/entries, rooms/{kode}/photos).
 *
 * Akses: layar ini hanya memuat data jika uid pengguna ada di daftar anggota room di Firestore.
 * Penegakan yang sebenarnya ada di Firestore Security Rules (anggota saja yang boleh membaca
 * room, entries, dan photos). Pengecekan di sini hanya lapisan tambahan.
 */
class HuntResultsActivity : KencanaComponentActivity() {

    companion object {
        const val EXTRA_ROOM_CODE = "extra_room_code"
        private const val MAX_PHOTO_SIDE = 720
    }

    private lateinit var code: String
    private var uid = ""

    private var room: Room? = null
    private var entries: List<Entry> = emptyList()
    private var entriesRequested = false
    private var roomListener: ListenerRegistration? = null
    private var likesListener: ListenerRegistration? = null
    private var likes: List<Like> = emptyList()
    private var gridDialog: Dialog? = null
    private val photoCache = mutableMapOf<String, Bitmap>()

    private lateinit var content: LinearLayout
    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val user = FirebaseAuth.getInstance().currentUser
        val extra = RoomRepository.normalizeCode(intent.getStringExtra(EXTRA_ROOM_CODE).orEmpty())
        if (user == null || !RoomRepository.isValidCode(extra)) {
            finish()
            return
        }
        code = extra
        uid = user.uid

        setContentView(buildRoot())
    }

    override fun onStart() {
        super.onStart()
        if (!::code.isInitialized) return

        roomListener = RoomRepository.listen(
            code,
            onRoom = { r ->
                if (isDestroyed) return@listen
                when {
                    r == null || r.status == RoomStatus.CANCELLED -> deny(R.string.hr_load_failed)
                    // Hanya anggota room yang boleh melihat hasil
                    r.members.none { it.uid == uid } -> deny(R.string.hr_not_member)
                    else -> {
                        room = r
                        if (!entriesRequested) loadEntries() else render()
                    }
                }
            },
            onError = { e ->
                if (isDestroyed) return@listen
                android.util.Log.e("KencanaRoom", "hasil hunt: listen room gagal", e)
                deny(if (e.error == RoomError.PERMISSION) R.string.hr_permission_denied else R.string.hr_load_failed)
            }
        )
        // Suka (realtime); hanya anggota room yang bisa membaca. Galat diabaikan: layar ini sudah menolak non-anggota.
        likesListener = RoomRepository.listenLikes(
            code,
            onLikes = {
                if (isDestroyed) return@listenLikes
                likes = it
                if (room != null && entriesRequested) render()
            },
            onError = { }
        )
    }

    override fun onStop() {
        roomListener?.remove()
        roomListener = null
        likesListener?.remove()
        likesListener = null
        super.onStop()
    }

    override fun onDestroy() {
        gridDialog?.dismiss()
        gridDialog = null
        super.onDestroy()
    }

    private fun deny(messageRes: Int) {
        Toast.makeText(this, messageRes, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun loadEntries() {
        entriesRequested = true
        RoomRepository.fetchEntries(code) { result ->
            if (isDestroyed) return@fetchEntries
            result.onSuccess {
                entries = it
                render()
            }.onFailure { e ->
                android.util.Log.e("KencanaRoom", "hasil hunt: entries gagal (${RoomRepository.errorDetail(e)})", e)
                val permission = (e as? RoomException)?.error == RoomError.PERMISSION
                deny(if (permission) R.string.hr_permission_denied else R.string.hr_load_failed)
            }
        }
    }

    // ------------------------------------------------------------------
    // Layar
    // ------------------------------------------------------------------

    private fun buildRoot(): View {
        val root = vbox().apply { setBackgroundColor(getColor(R.color.surface_light)) }

        val bar = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(56))
            setPadding(dp(8), 0, dp(8), 0)
        }
        bar.addView(
            FrameLayout(this).apply {
                isClickable = true
                isFocusable = true
                contentDescription = getString(R.string.cd_back)
                setOnClickListener { finish() }
                addView(
                    ImageView(context).apply {
                        setImageResource(R.drawable.ic_back)
                        imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.deep_forest))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
                )
            },
            FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER_VERTICAL or Gravity.START)
        )
        bar.addView(
            tv(getString(R.string.hr_title), 18f, R.color.primary_text, true),
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)
        )
        root.addView(bar)

        content = vbox().apply { setPadding(dp(20), dp(8), dp(20), dp(24)) }
        tvStatus = tv(getString(R.string.hr_loading), 14f, R.color.secondary_text).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, 0)
        }
        content.addView(tvStatus)

        root.addView(
            ScrollView(this).apply {
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(content)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        )
        return root
    }

    private fun render() {
        val r = room ?: return
        content.removeAllViews()
        val team = r.mode == RoomMode.TEAM
        val total = r.size

        // --- Info room ---
        val info = vbox().apply {
            background = getDrawable(R.drawable.bg_card)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT)
        }
        val head = hbox().apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(pill(modeLabel(r.mode), R.color.forest_soft, R.color.soft_white))
        head.addView(
            tv(getString(R.string.hr_room_format, r.code), 13f, R.color.secondary_text).apply {
                layoutParams = lp(0, WRAP_CONTENT, weight = 1f, start = 10)
            }
        )
        outcomePill(HuntStats.outcome(r, entries, uid))?.let { head.addView(it) }
        info.addView(head)

        info.addView(
            tv(
                getString(R.string.hr_cells_format, total) + " · " +
                    getString(R.string.hr_participants_format, r.members.size),
                14f, R.color.primary_text, true
            ).apply { layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT, top = 12) }
        )
        info.addView(
            tv(
                if (team) getString(R.string.hr_team_result_format, HuntStats.doneTiles(r, entries), total)
                else getString(R.string.hr_my_score_format, HuntStats.cellsOf(r, entries, uid), total),
                15f, R.color.deep_forest, true
            ).apply { layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT, top = 6) }
        )
        val finished = HuntStats.finishedAt(r)
        if (finished > 0L) {
            info.addView(
                tv(
                    getString(
                        R.string.hd_status_done_date_format,
                        DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(Date(finished))
                    ),
                    12f, R.color.forest_soft, true
                ).apply { layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT, top = 6) }
            )
        }
        content.addView(info)

        val ordered = r.members
            .map { it to HuntStats.cellsOf(r, entries, it.uid) }
            .sortedWith(compareByDescending<Pair<RoomMember, Int>> { it.second }.thenBy { it.first.name.lowercase() })

        // --- Team: kontribusi pemain ---
        if (team) {
            content.addView(sectionTitle(R.string.hr_contrib_title))
            val card = vbox().apply {
                background = getDrawable(R.drawable.bg_card)
                setPadding(dp(16), dp(8), dp(16), dp(16))
                layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 8)
            }
            ordered.forEach { (m, count) ->
                card.addView(contributionRow(displayName(m), count, total))
            }
            content.addView(card)
        }

        // --- Daftar peserta ---
        content.addView(sectionTitle(R.string.hr_participants_title))
        ordered.forEach { (m, count) -> content.addView(participantCard(r, m, count)) }
    }

    private fun participantCard(r: Room, m: RoomMember, count: Int): View {
        val team = r.mode == RoomMode.TEAM
        val total = r.size
        val card = vbox().apply {
            background = getDrawable(R.drawable.bg_card)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 10)
        }
        val head = hbox().apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(
            tv(displayName(m), 15f, R.color.primary_text, true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = lp(0, WRAP_CONTENT, weight = 1f, end = 8)
            }
        )
        head.addView(likeButton(m))
        if (!team) outcomePill(HuntStats.outcome(r, entries, m.uid))?.let { head.addView(it) }
        card.addView(head)

        val line = hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 10)
        }
        line.addView(bar(count, total).apply { layoutParams = lp(0, dp(8), weight = 1f, end = 10) })
        line.addView(
            tv(
                if (team) getString(R.string.hr_contrib_format, count) else "$count/$total",
                13f, R.color.secondary_text, true
            )
        )
        card.addView(line)

        card.addView(
            tv(getString(R.string.hr_view_grid), 14f, R.color.forest_soft, true).apply {
                gravity = Gravity.CENTER
                background = getDrawable(R.drawable.bg_outline_button)
                isClickable = true
                isFocusable = true
                layoutParams = lp(MATCH_PARENT, dp(44), top = 12)
                setOnClickListener { showGrid(m) }
            }
        )
        return card
    }

    /** Suka untuk hasil peserta: jumlah suka tampil untuk semua; tombol aktif hanya untuk hasil peserta lain. */
    private fun likeButton(m: RoomMember): View {
        val count = likes.count { it.ownerUid == m.uid }
        val liked = likes.any { it.ownerUid == m.uid && it.likerUid == uid }
        val own = m.uid == uid
        return tv("${if (liked) "♥" else "♡"} $count", 13f, if (liked) R.color.forest_soft else R.color.secondary_text, liked).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            contentDescription = getString(R.string.hr_like_cd_format, displayName(m))
            if (!own) {
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    isEnabled = false
                    RoomRepository.setLike(code, m.uid, !liked) { result ->
                        if (isDestroyed) return@setLike
                        isEnabled = true
                        result.onFailure {
                            Toast.makeText(this@HuntResultsActivity, R.string.hr_like_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    private fun contributionRow(name: String, count: Int, total: Int): View {
        val row = hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 10)
        }
        row.addView(
            tv(name, 13f, R.color.primary_text).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = lp(dp(84), WRAP_CONTENT)
            }
        )
        row.addView(bar(count, total).apply { layoutParams = lp(0, dp(8), weight = 1f, start = 8, end = 8) })
        row.addView(
            tv(getString(R.string.hr_contrib_format, count), 12f, R.color.secondary_text, true).apply {
                minWidth = dp(52)
                gravity = Gravity.END
            }
        )
        return row
    }

    // ------------------------------------------------------------------
    // Grid personal peserta
    // ------------------------------------------------------------------

    /**
     * Individual: grid milik peserta itu. Team: grid tim, dengan kotak kontribusi peserta itu
     * diberi bingkai hijau. Foto diunduh dari rooms/{kode}/photos (hanya bisa dibaca anggota room).
     */
    private fun showGrid(m: RoomMember) {
        val r = room ?: return
        val team = r.mode == RoomMode.TEAM
        gridDialog?.dismiss()

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val box = vbox().apply {
            background = getDrawable(R.drawable.bg_bottom_nav)
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        box.addView(
            tv(getString(R.string.hr_grid_title_format, displayName(m)), 17f, R.color.primary_text, true).apply {
                gravity = Gravity.CENTER
                layoutParams = lp(MATCH_PARENT, WRAP_CONTENT)
            }
        )
        if (team) {
            box.addView(
                tv(getString(R.string.hr_grid_team_note, displayName(m)), 12f, R.color.secondary_text).apply {
                    gravity = Gravity.CENTER
                    layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 4)
                }
            )
        }

        val columns = RoomRepository.columnsFor(r.size)
        val rows = (r.size + columns - 1) / columns
        val gap = dp(6)
        val side = (resources.displayMetrics.widthPixels - dp(40) - gap * (columns - 1)) / columns

        val grid = vbox().apply { layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 14) }
        for (row in 0 until rows) {
            val line = hbox().apply {
                layoutParams = lp(MATCH_PARENT, WRAP_CONTENT).apply { if (row > 0) topMargin = gap }
            }
            for (c in 0 until columns) {
                val index = row * columns + c
                if (index >= r.size) break
                line.addView(buildGridCell(r, m, index, side, if (c > 0) gap else 0))
            }
            grid.addView(line)
        }

        val maxHeight = (resources.displayMetrics.heightPixels * 0.7f).toInt()
        val scroll = object : ScrollView(this) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            addView(grid)
        }
        box.addView(scroll, lp(MATCH_PARENT, WRAP_CONTENT))
        box.addView(
            tv(getString(R.string.hr_close), 14f, R.color.soft_white, true).apply {
                gravity = Gravity.CENTER
                background = getDrawable(R.drawable.bg_primary_button)
                isClickable = true
                isFocusable = true
                layoutParams = lp(MATCH_PARENT, dp(46), top = 16)
                setOnClickListener { dialog.dismiss() }
            }
        )

        dialog.setContentView(box)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(MATCH_PARENT, WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dialog.setOnDismissListener { if (gridDialog === dialog) gridDialog = null }
        gridDialog = dialog
        dialog.show()
    }

    private fun buildGridCell(r: Room, m: RoomMember, index: Int, side: Int, startMargin: Int): View {
        val team = r.mode == RoomMode.TEAM
        val entry = entries.firstOrNull {
            it.tileIndex == index && (team || it.uid == m.uid)
        }
        val mine = entry != null && entry.uid == m.uid
        val hunt = HuntColors.find(r.tiles.getOrNull(index).orEmpty())

        val bg = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(getColor(R.color.surface_secondary))
            // Team: bingkai hijau untuk kontribusi peserta yang dipilih
            if (team && mine) setStroke(dp(3), getColor(R.color.forest_soft))
        }
        val cell = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(side, side).apply { marginStart = startMargin }
            background = bg
            clipToOutline = true
            contentDescription = getString(R.string.hg_cd_cell_format, index + 1)
        }

        if (entry == null) {
            // Kotak belum diisi: tampilkan warna target
            if (hunt != null) cell.setBackgroundColor(getColor(hunt.color))
            cell.addView(
                tv(getString(R.string.hr_cell_empty), 11f, R.color.secondary_text).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            )
        } else {
            val image = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            }
            cell.addView(image)
            loadPhoto(entry, image, cell)
            if (team) {
                cell.addView(
                    tv(entry.name.take(10), 10f, R.color.soft_white).apply {
                        setBackgroundColor(0x66000000)
                        setPadding(dp(6), dp(2), dp(6), dp(2))
                    },
                    FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
                )
            }
        }

        cell.addView(
            tv((index + 1).toString(), 11f, R.color.soft_white, true).apply {
                setBackgroundColor(0x66000000)
                setPadding(dp(6), dp(2), dp(6), dp(2))
            },
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START)
        )
        return cell
    }

    private fun loadPhoto(entry: Entry, image: ImageView, cell: FrameLayout) {
        photoCache[entry.id]?.let {
            image.setImageBitmap(it)
            return
        }
        RoomRepository.fetchPhoto(code, entry.id) { result ->
            if (isDestroyed) return@fetchPhoto
            result.onSuccess { bytes ->
                Thread {
                    val bmp = decode(bytes)
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        if (bmp != null) {
                            photoCache[entry.id] = bmp
                            image.setImageBitmap(bmp)
                        } else {
                            showPhotoFailed(cell)
                        }
                    }
                }.start()
            }.onFailure { showPhotoFailed(cell) }
        }
    }

    private fun showPhotoFailed(cell: FrameLayout) {
        cell.addView(
            tv(getString(R.string.hr_photo_failed), 11f, R.color.secondary_text).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        )
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_PHOTO_SIDE) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // Util tampilan
    // ------------------------------------------------------------------

    private fun displayName(m: RoomMember): String =
        if (m.uid == uid) getString(R.string.hd_you) else m.name.ifBlank { "Pemain" }

    private fun modeLabel(mode: RoomMode): String =
        getString(if (mode == RoomMode.TEAM) R.string.rm_mode_team else R.string.rm_mode_individual)

    private fun outcomePill(outcome: HuntOutcome): View? {
        val (label, bg, fg) = when (outcome) {
            HuntOutcome.WIN -> Triple(R.string.hd_result_win, R.color.forest_soft, R.color.soft_white)
            HuntOutcome.LOSS -> Triple(R.string.hd_result_loss, R.color.dusty_rose, R.color.deep_forest)
            HuntOutcome.DRAW -> Triple(R.string.hd_result_draw, R.color.soft_cream, R.color.deep_forest)
            HuntOutcome.SOLO -> Triple(R.string.hd_result_solo, R.color.surface_secondary, R.color.secondary_text)
        }
        return pill(getString(label), bg, fg)
    }

    private fun sectionTitle(res: Int): View =
        tv(getString(res), 11f, R.color.forest_soft, true).apply {
            letterSpacing = 0.1f
            layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT, top = 22)
        }

    private fun bar(value: Int, total: Int): View {
        val safeTotal = total.coerceAtLeast(1)
        val v = value.coerceIn(0, safeTotal)
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = round(getColor(R.color.divider_color), 4)
            weightSum = safeTotal.toFloat()
        }
        track.addView(
            View(this).apply {
                background = round(getColor(R.color.forest_soft), 4)
                layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, v.toFloat())
            }
        )
        track.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, (safeTotal - v).toFloat())
        })
        return track
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun vbox() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun hbox() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun lp(
        w: Int, h: Int, weight: Float = 0f, top: Int = 0, start: Int = 0, end: Int = 0
    ) = LinearLayout.LayoutParams(w, h, weight).apply {
        topMargin = dp(top)
        marginStart = dp(start)
        marginEnd = dp(end)
    }

    private fun round(color: Int, radiusDp: Int) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun tv(value: CharSequence, size: Float, colorRes: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(getColor(colorRes))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun pill(value: String, bgRes: Int, fgRes: Int) =
        tv(value, 11f, fgRes, true).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = round(getColor(bgRes), 12)
            layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT)
        }
}