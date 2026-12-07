package com.kencana.app

import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration

/**
 * Preview Grid Friends Hunt. Muncul setelah SEMUA kotak terisi.
 * - Menampilkan seluruh foto dalam susunan grid room, sesuai urutan kotak.
 * - Ketuk kotak milik sendiri untuk ambil ulang. Hanya kotak itu yang berubah; jika retake
 *   dibatalkan atau gagal, foto lama tetap.
 * - "Lanjut ke caption" membuka kolom caption (opsional) dan pilihan Pribadi / Bagikan ke Profile, lalu "Simpan".
 * Foto milik pemain lain (Shared Grid) diunduh dari room lalu disimpan di perangkat.
 */
class GridPreviewActivity : KencanaComponentActivity() {

    companion object {
        const val EXTRA_ROOM_CODE = "extra_room_code"
        private const val KEY_STAGE = "key_caption_stage"
        private const val KEY_PREFILLED = "key_prefilled"
        private const val MAX_CAPTION = 150
    }

    private lateinit var code: String
    private var uid = ""

    private var room: Room? = null
    private var entries: List<Entry> = emptyList()
    private var entriesLoaded = false
    private var grid: LocalGrid? = null
    private var roomListener: ListenerRegistration? = null
    private var entriesListener: ListenerRegistration? = null

    // Kotak yang fotonya sedang/ sudah diunduh, dan versi entry yang diunduh
    private val fetching = mutableSetOf<Int>()
    private val fetchedVersion = mutableMapOf<Int, Long>()
    private val fetchFailed = mutableSetOf<Int>()

    private var captionStage = false
    private var prefilled = false
    private var isBusy = false
    private var shareToProfile = false
    private var activeDialog: Dialog? = null

    private lateinit var gridContainer: LinearLayout
    private lateinit var tvGridInfo: TextView
    private lateinit var tvGridHint: TextView
    private lateinit var captionCard: View
    private lateinit var etCaption: EditText
    private lateinit var tvCaptionCount: TextView
    private lateinit var btnNext: TextView
    private lateinit var scroll: ScrollView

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

        setContentView(R.layout.activity_grid_preview)

        captionStage = savedInstanceState?.getBoolean(KEY_STAGE, false) ?: false
        prefilled = savedInstanceState?.getBoolean(KEY_PREFILLED, false) ?: false
        shareToProfile = savedInstanceState?.getBoolean("key_share_profile", false) ?: false

        gridContainer = findViewById(R.id.gridContainer)
        tvGridInfo = findViewById(R.id.tvGridInfo)
        tvGridHint = findViewById(R.id.tvGridHint)
        captionCard = findViewById(R.id.captionCard)
        etCaption = findViewById(R.id.etGridCaption)
        tvCaptionCount = findViewById(R.id.tvCaptionCount)
        btnNext = findViewById(R.id.btnGridNext)
        scroll = findViewById(R.id.scroll)

        findViewById<View>(R.id.btnBack).setOnClickListener { goBack() }
        btnNext.setOnClickListener { if (captionStage) save() else tryOpenCaption() }

        etCaption.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateCount()
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })

        buildShareChoice()
        updateCount()
        applyStage()
    }

    /** Friends Hunt hanya punya dua opsi: Pribadi (default) atau Bagikan ke Profile. */
    private fun buildShareChoice() {
        val card = captionCard as LinearLayout
        card.addView(
            TextView(this).apply {
                text = getString(R.string.fh_share_title)
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(getColor(R.color.primary_text))
                layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(20) }
            }
        )
        val rows = listOf(
            false to (R.string.fh_share_private to R.string.fh_share_private_desc),
            true to (R.string.fh_share_profile to R.string.fh_share_profile_desc)
        ).map { (value, texts) ->
            val radio = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)) }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(12) }
                addView(TextView(context).apply {
                    text = getString(texts.first)
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(getColor(R.color.primary_text))
                })
                addView(TextView(context).apply {
                    text = getString(texts.second)
                    textSize = 12f
                    setTextColor(getColor(R.color.secondary_text))
                })
            }
            row.addView(col)
            row.addView(radio)
            card.addView(row)
            Triple(value, row, radio)
        }
        fun render() {
            rows.forEach { (value, row, radio) ->
                val on = value == shareToProfile
                row.setBackgroundResource(if (on) R.drawable.bg_option_selected else 0)
                radio.setBackgroundResource(if (on) R.drawable.bg_radio_on else R.drawable.bg_radio_off)
            }
        }
        rows.forEach { (value, row, _) ->
            row.setOnClickListener {
                shareToProfile = value
                render()
            }
        }
        render()
    }

    override fun onStart() {
        super.onStart()
        if (!::code.isInitialized) return

        roomListener = RoomRepository.listen(
            code,
            onRoom = { r ->
                if (isDestroyed) return@listen
                if (r == null || r.status == RoomStatus.CANCELLED || r.members.none { it.uid == uid }) {
                    finish()
                } else {
                    room = r
                    refresh()
                }
            },
            onError = { }
        )
        entriesListener = RoomRepository.listenEntries(
            code,
            onEntries = { list ->
                if (isDestroyed) return@listenEntries
                entries = list
                entriesLoaded = true
                FriendsGridSync.updateEntries(code, list)
                refresh()
            },
            onError = { }
        )
    }

    override fun onResume() {
        super.onResume()
        // Kembali dari kamera (ambil ulang): muat foto terbaru
        refresh()
    }

    override fun onStop() {
        roomListener?.remove()
        roomListener = null
        entriesListener?.remove()
        entriesListener = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_STAGE, captionStage)
        outState.putBoolean(KEY_PREFILLED, prefilled)
        outState.putBoolean("key_share_profile", shareToProfile)
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    private fun goBack() {
        if (isBusy) return
        if (captionStage) setStage(false) else finish()
    }

    // ------------------------------------------------------------------
    // Data grid
    // ------------------------------------------------------------------

    private fun entryFor(r: Room, index: Int): Entry? =
        entries.firstOrNull { it.tileIndex == index && (r.mode == RoomMode.TEAM || it.uid == uid) }

    private fun isMine(r: Room, index: Int): Boolean {
        val g = grid
        if (g != null && g.hasPhoto(index)) return true
        return entryFor(r, index)?.uid == uid
    }

    /** Kotak terisi jika ada foto di perangkat, atau ada entry di room. */
    private fun isFilled(r: Room, index: Int): Boolean =
        grid?.hasPhoto(index) == true || entryFor(r, index) != null

    private fun isComplete(r: Room): Boolean = (0 until r.size).all { isFilled(r, it) }

    private fun hasImage(r: Room, index: Int): Boolean {
        val g = grid ?: return false
        return FriendsGridStore.displayFile(this, code, g, index) != null
    }

    private fun refresh() {
        val r = room ?: return
        grid = FriendsGridStore.load(this, code, r.size, r.mode.name)

        if (!prefilled) {
            prefilled = true
            val saved = grid?.caption.orEmpty()
            if (saved.isNotEmpty() && etCaption.text.isEmpty()) etCaption.setText(saved)
        }
        fetchMissingPhotos(r)
        renderGrid(r)
        renderHint(r)
    }

    /** Unduh foto kotak yang belum ada di perangkat (milik pemain lain / perangkat lain). */
    private fun fetchMissingPhotos(r: Room) {
        val g = grid ?: return
        for (i in 0 until r.size) {
            if (g.hasPhoto(i)) continue
            val entry = entryFor(r, i) ?: continue
            val cached = FriendsGridStore.remoteFile(this, code, i)
            if (cached != null && fetchedVersion[i] == entry.version) continue
            if (i in fetching) continue
            fetching.add(i)
            RoomRepository.fetchPhoto(code, entry.id) { result ->
                fetching.remove(i)
                if (isDestroyed) return@fetchPhoto
                result.onSuccess { bytes ->
                    FriendsGridStore.saveRemote(applicationContext, code, i, bytes)
                    fetchedVersion[i] = entry.version
                    fetchFailed.remove(i)
                }.onFailure {
                    fetchFailed.add(i)
                }
                room?.let { renderGrid(it); renderHint(it) }
            }
        }
    }

    // ------------------------------------------------------------------
    // Tahap: lihat grid -> caption
    // ------------------------------------------------------------------

    private fun setStage(caption: Boolean) {
        captionStage = caption
        applyStage()
        if (caption) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun applyStage() {
        captionCard.visibility = if (captionStage) View.VISIBLE else View.GONE
        tvGridHint.visibility = if (captionStage) View.GONE else View.VISIBLE
        btnNext.setText(if (captionStage) R.string.hp_save else R.string.hp_next)
    }

    private fun updateCount() {
        tvCaptionCount.text =
            getString(R.string.hp_caption_count_format, etCaption.text.length, MAX_CAPTION)
    }

    /** Caption hanya bisa diisi jika semua kotak sudah terisi dan fotonya sudah tampil. */
    private fun tryOpenCaption() {
        val r = room ?: return
        if (!isComplete(r)) {
            Toast.makeText(this, R.string.fh_preview_incomplete, Toast.LENGTH_SHORT).show()
            return
        }
        if (!(0 until r.size).all { hasImage(r, it) }) {
            Toast.makeText(this, R.string.fh_preview_loading, Toast.LENGTH_SHORT).show()
            return
        }
        setStage(true)
    }

    private fun renderHint(r: Room) {
        val complete = isComplete(r)
        tvGridHint.setText(
            when {
                !complete && r.status == RoomStatus.ACTIVE -> R.string.fh_preview_incomplete
                !complete -> R.string.fh_preview_incomplete_ended
                r.status == RoomStatus.ACTIVE -> R.string.hp_hint
                else -> R.string.fh_preview_ended_hint
            }
        )
        btnNext.alpha = if (complete) 1f else 0.5f
        // Jika grid mendadak tidak lengkap saat di tahap caption, kembali ke grid
        if (!complete && captionStage) setStage(false)
    }

    // ------------------------------------------------------------------
    // Grid
    // ------------------------------------------------------------------

    private fun renderGrid(r: Room) {
        val columns = RoomRepository.columnsFor(r.size)
        val rows = (r.size + columns - 1) / columns

        tvGridInfo.text = getString(R.string.hp_subtitle_format, r.size, columns, rows)
        gridContainer.removeAllViews()

        val gap = dp(6)
        val available = resources.displayMetrics.widthPixels - dp(40) - dp(16)
        val cell = (available - gap * (columns - 1)) / columns

        for (row in 0 until rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (row > 0) topMargin = gap
                }
            }
            for (c in 0 until columns) {
                val index = row * columns + c
                if (index >= r.size) break
                rowLayout.addView(buildCell(r, index, cell, if (c > 0) gap else 0))
            }
            gridContainer.addView(rowLayout)
        }
    }

    private fun buildCell(r: Room, index: Int, side: Int, startMargin: Int): View {
        val bg = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(getColor(R.color.surface_secondary))
        }
        val cell = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(side, side).apply { marginStart = startMargin }
            background = bg
            clipToOutline = true
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.hg_cd_cell_format, index + 1)
            setOnClickListener { onCellClicked(r, index) }
        }

        val g = grid
        val file = g?.let { FriendsGridStore.displayFile(this, code, it, index) }
        if (file != null) {
            val photo = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(side, side)
            }
            PhotoLoader.load(file.absolutePath, 480, photo)
            cell.addView(photo)
        } else {
            val entry = entryFor(r, index)
            cell.addView(TextView(this).apply {
                layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                gravity = Gravity.CENTER
                textSize = 12f
                setTextColor(getColor(R.color.secondary_text))
                text = when {
                    entry == null -> getString(R.string.fh_cell_empty)
                    index in fetchFailed -> getString(R.string.fh_cell_unavailable)
                    else -> getString(R.string.fh_cell_loading)
                }
            })
        }

        cell.addView(TextView(this).apply {
            text = (index + 1).toString()
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(getColor(R.color.soft_white))
            setBackgroundColor(0x66000000)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START)
        })

        // Shared Grid: tandai foto milik pemain lain dengan namanya
        val owner = entryFor(r, index)
        if (r.mode == RoomMode.TEAM && owner != null && owner.uid != uid && g?.hasPhoto(index) != true) {
            cell.addView(TextView(this).apply {
                text = owner.name.take(10)
                textSize = 10f
                setTextColor(getColor(R.color.soft_white))
                setBackgroundColor(0x66000000)
                setPadding(dp(6), dp(2), dp(6), dp(2))
                layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END)
            })
        }
        return cell
    }

    private fun onCellClicked(r: Room, index: Int) {
        if (isBusy) return
        if (!isFilled(r, index)) {
            if (r.status == RoomStatus.ACTIVE) {
                startActivity(
                    Intent(this, FriendsHuntCameraActivity::class.java)
                        .putExtra(FriendsHuntCameraActivity.EXTRA_ROOM_CODE, code)
                        .putExtra(FriendsHuntCameraActivity.EXTRA_START_CELL, index)
                )
            } else {
                Toast.makeText(this, R.string.fh_game_ended, Toast.LENGTH_SHORT).show()
            }
            return
        }
        when {
            r.status != RoomStatus.ACTIVE ->
                Toast.makeText(this, R.string.fh_retake_ended, Toast.LENGTH_SHORT).show()
            !isMine(r, index) -> {
                val owner = entryFor(r, index)?.name.orEmpty()
                Toast.makeText(
                    this, getString(R.string.fh_retake_not_owner_format, owner), Toast.LENGTH_SHORT
                ).show()
            }
            else -> showCellOptions(index)
        }
    }

    private fun showCellOptions(index: Int) {
        val colorName = room?.tiles?.getOrNull(index)
            ?.let { HuntColors.find(it) }?.let { getString(it.name) }
        val title = if (colorName != null) {
            getString(R.string.fh_cell_target_format, index + 1, colorName)
        } else {
            getString(R.string.fh_cell_title_format, index + 1)
        }
        activeDialog = RetakeDialog.show(this, title) { retake(index) }
    }

    /** Ambil ulang satu kotak: kamera hanya menggantikan kotak itu, lalu kembali ke sini. */
    private fun retake(index: Int) {
        startActivity(
            Intent(this, FriendsHuntCameraActivity::class.java)
                .putExtra(FriendsHuntCameraActivity.EXTRA_ROOM_CODE, code)
                .putExtra(FriendsHuntCameraActivity.EXTRA_RETAKE_CELL, index)
        )
    }

    // ------------------------------------------------------------------
    // Simpan (caption opsional)
    // ------------------------------------------------------------------

    private fun save() {
        if (isBusy) return
        val r = room ?: return
        val g = grid ?: return
        if (!isComplete(r)) {
            Toast.makeText(this, R.string.fh_preview_incomplete, Toast.LENGTH_SHORT).show()
            return
        }
        if (r.status == RoomStatus.ACTIVE && g.pendingCount > 0) {
            FriendsGridSync.retryPending(this, r, uid)
            Toast.makeText(
                this, getString(R.string.fh_still_sending_format, g.pendingCount), Toast.LENGTH_SHORT
            ).show()
            return
        }
        isBusy = true
        btnNext.alpha = 0.6f

        val caption = etCaption.text.toString().trim()
        val result = FriendsGridStore.finalize(this, code, g, caption)

        // Hasil grid disimpan sebagai SATU item Collection (cover = foto pertama; detail menampilkan grid lengkap)
        val photos = result?.let { done ->
            (0 until done.size).map { FriendsGridStore.photoFile(this, code, done, it) }
        }
        val cells = photos?.mapIndexed { i, file ->
            val owner = entryFor(r, i) // Team: pemilik foto kotak ini (kontribusi pemain)
            GridCell(
                index = i,
                colorKey = r.tiles.getOrNull(i).orEmpty(),
                ownerUid = owner?.uid ?: uid,
                ownerName = owner?.name.orEmpty(),
                takenAt = file?.lastModified() ?: 0L
            )
        }.orEmpty()
        val savedToCollection = photos != null && photos.all { it != null } &&
            MomentStore.saveFriendsHuntGrid(
                this, code, caption, photos.filterNotNull(), RoomRepository.columnsFor(r.size),
                cells, r.mode.name, uid, shareToProfile
            )
        if (!savedToCollection) {
            isBusy = false
            btnNext.alpha = 1f
            Toast.makeText(this, R.string.hp_save_failed, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, R.string.hp_saved, Toast.LENGTH_SHORT).show()

        // Langsung ke Collection (halaman utama yang sudah ada), bukan kembali ke room
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_COLLECTION, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}