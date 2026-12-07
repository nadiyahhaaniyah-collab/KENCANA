package com.kencana.app

import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration

/**
 * Layar room Friends Hunt, dari Waiting Room sampai hasil akhir.
 *  - WAITING   : kode room, konfigurasi, daftar pemain, Start Game (Host).
 *  - ACTIVE    : grid foto (tombol Ambil foto membuka kamera berurutan), progres realtime.
 *               Waktu: tanpa batas, diakhiri Host, atau hitung mundur dari timestamp server.
 *  - COMPLETED : hasil akhir; foto yang sudah tersimpan tidak dihapus.
 * Semua data diperbarui realtime dari Firestore.
 */
class RoomActivity : KencanaComponentActivity() {

    companion object {
        const val EXTRA_ROOM_CODE = "extra_room_code"
    }

    private lateinit var code: String
    private var uid: String = ""
    private var registration: ListenerRegistration? = null
    private var entriesRegistration: ListenerRegistration? = null
    private var room: Room? = null
    private var entries: List<Entry> = emptyList()
    private var activeDialog: Dialog? = null
    private var isBusy = false
    private var finishSent = false
    private var lastStatus: RoomStatus? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            updateTimer()
            handler.postDelayed(this, 1000L)
        }
    }

    private lateinit var tvStatus: TextView
    private lateinit var tvRoomInfo: TextView
    private lateinit var tvTimer: TextView
    private lateinit var tvMembersTitle: TextView
    private lateinit var tvStateHint: TextView
    private lateinit var boardContainer: LinearLayout
    private lateinit var memberContainer: LinearLayout
    private lateinit var btnStart: TextView
    private lateinit var btnPlay: TextView
    private lateinit var btnLeave: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val extra = RoomRepository.normalizeCode(intent.getStringExtra(EXTRA_ROOM_CODE).orEmpty())
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null || !RoomRepository.isValidCode(extra)) {
            finish()
            return
        }
        code = extra
        uid = user.uid

        setContentView(R.layout.activity_room)

        tvStatus = findViewById(R.id.tvRoomStatus)
        tvRoomInfo = findViewById(R.id.tvRoomInfo)
        tvTimer = findViewById(R.id.tvTimer)
        tvMembersTitle = findViewById(R.id.tvMembersTitle)
        tvStateHint = findViewById(R.id.tvStateHint)
        boardContainer = findViewById(R.id.boardContainer)
        memberContainer = findViewById(R.id.memberContainer)
        btnStart = findViewById(R.id.btnStartGame)
        btnPlay = findViewById(R.id.btnPlayGame)
        btnLeave = findViewById(R.id.btnLeaveRoom)

        findViewById<TextView>(R.id.tvRoomCode).text = code

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnCopyCode).setOnClickListener { copyCode() }
        findViewById<View>(R.id.btnShareCode).setOnClickListener { shareCode() }
        btnStart.setOnClickListener { startGame() }
        btnPlay.setOnClickListener { room?.let { openPlay(it) } }
        btnLeave.setOnClickListener {
            val r = room
            when {
                r == null -> Unit
                r.status == RoomStatus.ACTIVE -> confirmEnd()
                r.hostUid == uid -> confirmCancel()
                else -> confirmLeave()
            }
        }

        showStatus(R.string.room_loading)
    }

    override fun onStart() {
        super.onStart()
        if (!::code.isInitialized) return

        registration = RoomRepository.listen(
            code,
            onRoom = { r ->
                if (isDestroyed) return@listen
                when {
                    r == null -> {
                        Toast.makeText(this, R.string.room_error_not_found, Toast.LENGTH_LONG).show()
                        finish()
                    }
                    r.status == RoomStatus.CANCELLED -> {
                        Toast.makeText(this, R.string.rm_room_cancelled, Toast.LENGTH_LONG).show()
                        finish()
                    }
                    r.members.none { it.uid == uid } -> finish() // sudah bukan anggota
                    else -> {
                        val before = lastStatus
                        lastStatus = r.status
                        room = r
                        render(r)
                        if (r.status == RoomStatus.ACTIVE) {
                            // Kirim ulang foto yang tertunda (misalnya setelah koneksi kembali)
                            FriendsGridSync.retryPending(this, r, uid)
                        }
                        if (before == RoomStatus.ACTIVE && r.status == RoomStatus.COMPLETED &&
                            r.hostUid != uid && !finishSent
                        ) {
                            showEndedDialog(r)
                        }
                    }
                }
            },
            onError = { e ->
                if (isDestroyed) return@listen
                showStatus(
                    when (e.error) {
                        RoomError.PERMISSION -> R.string.room_error_permission
                        RoomError.NETWORK -> R.string.err_auth_network
                        else -> R.string.err_auth_unknown
                    }
                )
            }
        )

        // Progres semua pemain (kotak yang sudah selesai), realtime
        entriesRegistration = RoomRepository.listenEntries(
            code,
            onEntries = { list ->
                if (isDestroyed) return@listenEntries
                entries = list
                FriendsGridSync.updateEntries(code, list)
                room?.let { render(it) }
            },
            onError = { }
        )
        handler.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        // Kembali dari kamera/Preview: segarkan thumbnail dan progres grid
        room?.let { render(it) }
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        registration?.remove()
        registration = null
        entriesRegistration?.remove()
        entriesRegistration = null
        super.onStop()
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Render
    // ------------------------------------------------------------------

    private fun showStatus(resId: Int) {
        tvStatus.setText(resId)
        tvStatus.visibility = View.VISIBLE
    }

    private fun modeLabel(mode: RoomMode): String = getString(
        if (mode == RoomMode.TEAM) R.string.rm_mode_team else R.string.rm_mode_individual
    )

    private fun gridLabel(n: Int): String {
        val cols = RoomRepository.columnsFor(n)
        return getString(R.string.rm_grid_format, cols, n / cols)
    }

    private fun durationLabel(r: Room): String = when {
        r.durationMinutes == RoomRepository.DURATION_NO_LIMIT -> getString(R.string.gm_duration_no_limit)
        r.durationMinutes == RoomRepository.DURATION_HOST_ONLY -> getString(R.string.gm_duration_host)
        else -> getString(R.string.gm_summary_duration_value, r.durationMinutes)
    }

    private fun localGrid(r: Room): LocalGrid =
        FriendsGridStore.load(this, code, r.size, r.mode.name)

    /** Kotak yang sudah terisi bagi pemain ini: foto di perangkat atau entry di room. */
    private fun myFilledSet(r: Room): Set<Int> {
        val local = localGrid(r)
        return (0 until r.size).filter { local.hasPhoto(it) }.toSet() +
            FriendsGridSync.remoteFilled(r, entries, uid)
    }

    private fun render(r: Room) {
        tvStatus.visibility = View.GONE

        tvRoomInfo.text = getString(
            R.string.rm_info_format,
            modeLabel(r.mode), r.size, gridLabel(r.size), durationLabel(r)
        )

        buildBoard(r)
        renderMembers(r)
        renderActions(r)
        updateTimer()
        finishWhenBoardComplete(r)
    }

    /** Kotak yang sudah selesai: Team = siapa pun, Individual = hanya milik pemain ini. */
    private fun entryFor(r: Room, index: Int): Entry? =
        entries.firstOrNull { it.tileIndex == index && (r.mode == RoomMode.TEAM || it.uid == uid) }

    private fun doneTileCount(r: Room): Int =
        if (r.mode == RoomMode.TEAM) entries.map { it.tileIndex }.distinct().size
        else entries.count { it.uid == uid }

    private fun renderMembers(r: Room) {
        val gameOn = r.status == RoomStatus.ACTIVE || r.status == RoomStatus.COMPLETED

        tvMembersTitle.text = when {
            !gameOn -> getString(R.string.room_members_format, r.members.size, r.maxPlayers)
            r.mode == RoomMode.TEAM ->
                getString(R.string.gm_score_title_team, doneTileCount(r), r.size)
            else -> getString(R.string.gm_score_title_individual, r.size)
        }
        memberContainer.removeAllViews()

        r.members.forEach { m ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp(10)
                }
            }
            val avatar = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.rm_avatar_bg)
                text = m.name.trim().take(1).uppercase()
                setTextColor(getColor(R.color.deep_forest))
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            }
            val label = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                }
                text = buildString {
                    append(m.name)
                    if (m.uid == uid) append(" ").append(getString(R.string.room_you))
                    if (m.uid == r.hostUid) append(" · ").append(getString(R.string.room_host))
                    if (gameOn) {
                        val n = entries.count { it.uid == m.uid }
                        append("  ·  ")
                        append(
                            if (r.mode == RoomMode.TEAM) getString(R.string.gm_score_team_format, n)
                            else getString(R.string.gm_score_individual_format, n, r.size)
                        )
                    }
                }
                setTextColor(getColor(R.color.primary_text))
                textSize = 14f
            }
            row.addView(avatar)
            row.addView(label)
            memberContainer.addView(row)
        }
    }

    /** Tombol dan petunjuk sesuai status room dan peran (Host atau pemain). */
    private fun renderActions(r: Room) {
        val isHost = r.hostUid == uid

        when (r.status) {
            RoomStatus.WAITING -> {
                btnPlay.visibility = View.GONE
                btnStart.visibility = if (isHost) View.VISIBLE else View.GONE
                when {
                    !isHost -> {
                        tvStateHint.setText(R.string.rm_waiting_host)
                        tvStateHint.visibility = View.VISIBLE
                    }
                    r.members.size == 1 -> {
                        tvStateHint.setText(R.string.gm_solo_hint)
                        tvStateHint.visibility = View.VISIBLE
                    }
                    else -> tvStateHint.visibility = View.GONE
                }
                btnLeave.setText(if (isHost) R.string.rm_cancel_room else R.string.room_leave)
                btnLeave.visibility = View.VISIBLE
            }
            RoomStatus.ACTIVE -> {
                btnStart.visibility = View.GONE
                val filled = myFilledSet(r).size
                val complete = filled >= r.size
                btnPlay.text = if (complete) getString(R.string.fh_btn_preview)
                else getString(R.string.fh_btn_take_format, filled, r.size)
                btnPlay.visibility = View.VISIBLE

                tvStateHint.text = when {
                    r.hasTimer && remainingMillis(r) <= 0L -> getString(R.string.gm_counting)
                    complete -> getString(R.string.fh_hint_complete)
                    r.mode == RoomMode.TEAM -> getString(R.string.fh_hint_shared)
                    else -> getString(R.string.gm_active_hint)
                }
                tvStateHint.visibility = View.VISIBLE
                // Selama permainan, Host bisa mengakhiri permainan kapan saja
                btnLeave.setText(R.string.gm_end_game)
                btnLeave.visibility = if (isHost) View.VISIBLE else View.GONE
            }
            RoomStatus.COMPLETED -> {
                btnStart.visibility = View.GONE
                val filled = myFilledSet(r).size
                if (filled >= r.size) {
                    btnPlay.setText(R.string.fh_btn_result)
                    btnPlay.visibility = View.VISIBLE
                } else {
                    btnPlay.visibility = View.GONE
                }
                tvStateHint.text = resultText(r)
                tvStateHint.visibility = View.VISIBLE
                btnLeave.visibility = View.GONE
            }
            RoomStatus.CANCELLED -> Unit // ditangani di listener (layar ditutup)
        }
    }

    /** Hasil akhir dihitung dari data kotak yang benar-benar tersimpan (konsisten dengan HuntStats). */
    private fun resultText(r: Room): String {
        val total = r.size
        val mine = myFilledSet(r).size
        val head = if (r.mode == RoomMode.TEAM) {
            val done = entries.map { it.tileIndex }.distinct().size
            if (done >= total) getString(R.string.gm_result_team_win, done)
            else getString(R.string.gm_result_team_time, done, total)
        } else {
            val winnerUid = HuntStats.individualWinner(r, entries)
            if (winnerUid == null) {
                getString(R.string.gm_result_none)
            } else {
                val winnerName = r.members.firstOrNull { it.uid == winnerUid }?.name.orEmpty().ifBlank { "Pemain" }
                val best = HuntStats.cellsOf(r, entries, winnerUid)
                getString(R.string.gm_result_individual, winnerName, best, total)
            }
        }
        val tail = if (mine >= total) getString(R.string.fh_result_mine_complete)
        else getString(R.string.fh_result_mine_partial_format, mine, total)
        return head + "\n" + tail
    }

    private fun remainingMillis(r: Room): Long {
        if (!r.hasTimer) return Long.MAX_VALUE
        val total = r.durationMinutes * 60_000L
        val start = r.startedAtMillis ?: return total
        return total - (System.currentTimeMillis() - start)
    }

    /** Hitung mundur dari timestamp server saat ACTIVE dan room memakai timer. */
    private fun updateTimer() {
        val r = room
        if (r == null || r.status != RoomStatus.ACTIVE || !r.hasTimer) {
            tvTimer.visibility = View.GONE
            return
        }
        tvTimer.visibility = View.VISIBLE

        val remaining = remainingMillis(r)
        if (remaining <= 0L) {
            tvTimer.setText(R.string.rm_time_up)
            if (!finishSent) {
                finishSent = true
                RoomRepository.finishGame(code) { } // server hanya menerima jika waktu benar-benar habis
            }
        } else {
            val seconds = (remaining + 999L) / 1000L
            tvTimer.text = getString(
                R.string.rm_timer_format,
                (seconds / 60L).toInt(),
                (seconds % 60L).toInt()
            )
        }
    }

    /**
     * Host mengakhiri permainan otomatis saat semua grid penuh, kecuali room memakai
     * "Diakhiri oleh Host" (hanya tombol Akhiri Permainan yang mengakhiri).
     */
    private fun finishWhenBoardComplete(r: Room) {
        if (finishSent || r.status != RoomStatus.ACTIVE || r.hostUid != uid) return
        if (r.durationMinutes == RoomRepository.DURATION_HOST_ONLY) return
        val total = r.size
        val complete = if (r.mode == RoomMode.TEAM) {
            entries.map { it.tileIndex }.distinct().size >= total
        } else {
            r.members.all { m -> entries.count { it.uid == m.uid } >= total }
        }
        if (complete) {
            finishSent = true
            RoomRepository.finishGame(code) { }
        }
    }

    /** Grid: foto milik perangkat ini tampil sebagai thumbnail; kotak kosong bisa diketuk saat ACTIVE. */
    private fun buildBoard(r: Room) {
        boardContainer.removeAllViews()

        val cols = RoomRepository.columnsFor(r.size)
        val rows = (r.size + cols - 1) / cols
        val gap = dp(8)
        // Lebar layar - padding halaman (20dp x2)
        val side = (resources.displayMetrics.widthPixels - dp(40) - gap * (cols - 1)) / cols
        val local = localGrid(r)
        val remote = FriendsGridSync.remoteFilled(r, entries, uid)

        for (row in 0 until rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (row > 0) topMargin = gap
                }
            }
            for (c in 0 until cols) {
                val index = row * cols + c
                if (index >= r.size) break

                val photo = FriendsGridStore.displayFile(this, code, local, index)
                val entry = entryFor(r, index)
                val filled = local.hasPhoto(index) || index in remote
                val target = r.tiles.getOrNull(index)?.let { HuntColors.find(it) }

                // Kotak kosong memakai warna targetnya, supaya jelas warna apa yang harus dicari
                val bg = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(
                        getColor(
                            when {
                                filled -> R.color.forest_soft
                                target != null -> target.color
                                else -> R.color.surface_secondary
                            }
                        )
                    )
                }
                val tile = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(side, side).apply {
                        if (c > 0) marginStart = gap
                    }
                    background = bg
                    clipToOutline = true
                    isClickable = true
                    isFocusable = true
                    contentDescription = target?.let {
                        getString(R.string.fh_cell_target_format, index + 1, getString(it.name))
                    } ?: getString(R.string.hg_cd_cell_format, index + 1)
                    setOnClickListener { onTileClicked(r, index, filled) }
                }
                if (photo != null) {
                    val image = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = FrameLayout.LayoutParams(side, side)
                    }
                    PhotoLoader.load(photo.absolutePath, 360, image)
                    tile.addView(image)
                }
                // Nama warna yang harus dicari, di tengah kotak yang masih kosong
                if (!filled && target != null) {
                    tile.addView(TextView(this).apply {
                        text = getString(target.name)
                        textSize = 12f
                        setTypeface(typeface, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        setTextColor(
                            getColor(if (target.darkText) R.color.hunt_dark_text else R.color.soft_white)
                        )
                        layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    })
                }
                tile.addView(TextView(this).apply {
                    text = if (filled && photo == null) "✓ ${index + 1}" else (index + 1).toString()
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(
                        getColor(
                            when {
                                filled -> R.color.soft_white
                                target != null -> if (target.darkText) R.color.hunt_dark_text else R.color.soft_white
                                else -> R.color.primary_text
                            }
                        )
                    )
                    if (photo != null) setBackgroundColor(0x66000000)
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                    layoutParams = FrameLayout.LayoutParams(
                        WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START
                    )
                })
                // Shared Grid: nama kontributor kotak ini
                if (r.mode == RoomMode.TEAM && entry != null) {
                    tile.addView(TextView(this).apply {
                        text = entry.name.take(10)
                        textSize = 10f
                        setTextColor(getColor(R.color.soft_white))
                        setBackgroundColor(0x66000000)
                        setPadding(dp(6), dp(2), dp(6), dp(2))
                        layoutParams = FrameLayout.LayoutParams(
                            WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END
                        )
                    })
                }
                rowLayout.addView(tile)
            }
            boardContainer.addView(rowLayout)
        }
    }

    private fun onTileClicked(r: Room, index: Int, filled: Boolean) {
        val complete = myFilledSet(r).size >= r.size
        when {
            filled && complete -> openPlay(r)
            filled && r.status == RoomStatus.ACTIVE && isMine(r, index) -> confirmRetake(r, index)
            filled && r.mode == RoomMode.TEAM ->
                toast(getString(R.string.gm_tile_taken_format, entryFor(r, index)?.name.orEmpty()))
            filled -> toast(getString(R.string.gm_tile_done))
            r.status != RoomStatus.ACTIVE -> toast(getString(R.string.gm_tile_not_active))
            remainingMillis(r) <= 0L -> toast(getString(R.string.gm_tile_time_up))
            else -> startActivity(
                Intent(this, FriendsHuntCameraActivity::class.java)
                    .putExtra(FriendsHuntCameraActivity.EXTRA_ROOM_CODE, code)
                    .putExtra(FriendsHuntCameraActivity.EXTRA_START_CELL, index)
            )
        }
    }

    /** Kotak ini milik pemain ini: fotonya ada di perangkat, atau entry di room atas namanya. */
    private fun isMine(r: Room, index: Int): Boolean =
        localGrid(r).hasPhoto(index) || entryFor(r, index)?.uid == uid

    /** Ambil ulang satu kotak yang sudah terisi (foto lama tetap sampai foto baru berhasil). */
    private fun confirmRetake(r: Room, index: Int) {
        val hunt = r.tiles.getOrNull(index)?.let { HuntColors.find(it) }
        val title = if (hunt != null) {
            getString(R.string.fh_cell_target_format, index + 1, getString(hunt.name))
        } else {
            getString(R.string.fh_cell_title_format, index + 1)
        }
        activeDialog?.dismiss()
        activeDialog = RetakeDialog.show(this, title) {
            startActivity(
                Intent(this, FriendsHuntCameraActivity::class.java)
                    .putExtra(FriendsHuntCameraActivity.EXTRA_ROOM_CODE, code)
                    .putExtra(FriendsHuntCameraActivity.EXTRA_RETAKE_CELL, index)
            )
        }
    }

    /** Tombol utama: lanjut ambil foto, atau buka Preview jika semua kotak sudah terisi. */
    private fun openPlay(r: Room) {
        val complete = myFilledSet(r).size >= r.size
        when {
            complete -> startActivity(
                Intent(this, GridPreviewActivity::class.java)
                    .putExtra(GridPreviewActivity.EXTRA_ROOM_CODE, code)
            )
            r.status != RoomStatus.ACTIVE -> toast(getString(R.string.gm_tile_not_active))
            remainingMillis(r) <= 0L -> toast(getString(R.string.gm_tile_time_up))
            else -> startActivity(
                Intent(this, FriendsHuntCameraActivity::class.java)
                    .putExtra(FriendsHuntCameraActivity.EXTRA_ROOM_CODE, code)
            )
        }
    }

    /** Peserta (bukan Host) diberi tahu bahwa Host mengakhiri permainan. */
    private fun showEndedDialog(r: Room) {
        val filled = myFilledSet(r).size
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.fh_ended_title)
            .setMessage(
                if (filled >= r.size) getString(R.string.fh_ended_message_complete)
                else getString(R.string.fh_ended_message_partial_format, filled, r.size)
            )
            .setPositiveButton(R.string.fh_ok, null)
            .create()
        activeDialog = dialog
        dialog.show()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------
    // Aksi: Start Game, salin/bagikan kode, keluar, batalkan, akhiri
    // ------------------------------------------------------------------

    private fun startGame() {
        if (isBusy) return
        isBusy = true
        btnStart.alpha = 0.6f
        RoomRepository.startGame(code) { result ->
            if (isDestroyed) return@startGame
            isBusy = false
            btnStart.alpha = 1f
            result.onFailure {
                Toast.makeText(this, RoomRepository.errorMessage(it), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun copyCode() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("KENCANA room", code))
        Toast.makeText(this, R.string.room_code_copied, Toast.LENGTH_SHORT).show()
    }

    private fun shareCode() {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, getString(R.string.room_share_text_format, code))
        startActivity(Intent.createChooser(send, getString(R.string.room_share)))
    }

    private fun confirmLeave() {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.room_leave_title)
            .setMessage(R.string.room_leave_message)
            .setPositiveButton(R.string.room_leave) { _, _ ->
                RoomRepository.leaveRoom(code) { result ->
                    result.onFailure {
                        Toast.makeText(
                            applicationContext, R.string.room_leave_failed, Toast.LENGTH_SHORT
                        ).show()
                    }
                    if (result.isSuccess && !isDestroyed) finish()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        activeDialog = dialog
        dialog.show()
    }

    private fun confirmCancel() {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.rm_cancel_title)
            .setMessage(R.string.rm_cancel_message)
            .setPositiveButton(R.string.rm_cancel_room) { _, _ ->
                RoomRepository.cancelRoom(code) { result ->
                    result.onFailure {
                        Toast.makeText(
                            applicationContext, RoomRepository.errorMessage(it), Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        activeDialog = dialog
        dialog.show()
    }

    /** Host mengakhiri permainan lebih awal; kotak yang belum selesai tidak mendapat poin. */
    private fun confirmEnd() {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.gm_end_title)
            .setMessage(R.string.gm_end_message)
            .setPositiveButton(R.string.gm_end_game) { _, _ ->
                finishSent = true
                RoomRepository.finishGame(code) { result ->
                    result.onFailure {
                        Toast.makeText(
                            applicationContext, R.string.gm_end_failed, Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        activeDialog = dialog
        dialog.show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}