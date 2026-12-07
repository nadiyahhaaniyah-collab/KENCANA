package com.kencana.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Lingkaran progres kecil untuk kartu Hunt. */
class HuntRingView(context: Context) : View(context) {

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = context.getColor(R.color.divider_color)
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = context.getColor(R.color.forest_soft)
    }
    private val rect = RectF()

    var fraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val stroke = width * 0.12f
        track.strokeWidth = stroke
        arc.strokeWidth = stroke
        val inset = stroke / 2f
        rect.set(inset, inset, width - inset, height - inset)
        canvas.drawArc(rect, 0f, 360f, false, track)
        if (fraction > 0f) canvas.drawArc(rect, -90f, 360f * fraction, false, arc)
    }
}

/**
 * Dashboard halaman Hunt: Hunt sedang berlangsung, riwayat, lalu ranking & statistik.
 * Memakai data Friends Hunt yang sudah ada (rooms + entries di Firestore), tanpa sistem baru.
 *
 * Siklus hidup: panggil start() saat halaman tampil dan stop() saat disembunyikan/dijeda.
 * start() aman dipanggil berulang. Semua callback berjalan di main thread.
 */
class HuntDashboard(private val activity: Activity, private val page: View) {

    companion object {
        private const val HISTORY_PREVIEW = 3
        private const val RANK_PREVIEW = 3
        private const val TICK_MS = 1000L

        /** Entry terakhir tiap room (realtime untuk room aktif). Dipakai ulang antar tampilan. */
        private val entryCache = mutableMapOf<String, List<Entry>>()

        /** Room yang entry-nya sudah final (COMPLETED + sudah diunduh sekali). */
        private val finalCodes = mutableSetOf<String>()
    }

    private val myUid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
    private val handler = Handler(Looper.getMainLooper())
    private val density = activity.resources.displayMetrics.density

    private var started = false
    private var loaded = false
    private var errorRes: Int? = null
    private var rooms: List<Room> = emptyList()
    private var roomsReg: ListenerRegistration? = null
    private val entryRegs = mutableMapOf<String, ListenerRegistration>()
    private val fetching = mutableSetOf<String>()
    private val finishRequested = mutableSetOf<String>()
    private val timerViews = mutableListOf<Pair<Room, TextView>>()
    private var doneRooms: List<Room> = emptyList()
    /** Foto pertama tiap Hunt (dari Moment Friends Hunt yang tersimpan lokal), kunci = kode room. */
    private var thumbs: Map<String, File> = emptyMap()
    private var historyDialog: Dialog? = null

    private val activeContainer = page.findViewById<LinearLayout>(R.id.huntActiveContainer)
    private val tvActiveCount = page.findViewById<TextView>(R.id.tvActiveCount)
    private val emptyCard = page.findViewById<View>(R.id.huntActiveEmpty)
    private val tvStatus = page.findViewById<TextView>(R.id.tvHuntStatus)
    private val friendsCard = page.findViewById<View>(R.id.cardFriendsHunt)
    private val historyContainer = page.findViewById<LinearLayout>(R.id.huntHistoryContainer)
    private val tvHistoryEmpty = page.findViewById<TextView>(R.id.tvHuntHistoryEmpty)
    private val tvHistoryToggle = page.findViewById<TextView>(R.id.tvHuntHistoryToggle)
    private val rankContainer = page.findViewById<LinearLayout>(R.id.huntRankContainer)
    private val statsRow = page.findViewById<LinearLayout>(R.id.huntStatsRow)
    private val championContainer = page.findViewById<LinearLayout>(R.id.huntChampionContainer)

    init {
        tvHistoryToggle.setOnClickListener { showAllHistory() }
    }

    // ------------------------------------------------------------------
    // Siklus hidup & data
    // ------------------------------------------------------------------

    fun start() {
        if (started) return
        started = true
        roomsReg = RoomRepository.listenMyRooms(
            onRooms = { list ->
                if (!started) return@listenMyRooms
                rooms = list
                loaded = true
                errorRes = null
                syncEntries()
                render()
            },
            onError = { e ->
                if (!started) return@listenMyRooms
                errorRes = when (e.error) {
                    RoomError.PERMISSION -> R.string.hd_error_permission
                    RoomError.NETWORK -> R.string.hd_error_network
                    else -> R.string.hd_error_generic
                }
                render()
            }
        )
        handler.post(ticker)
        loadThumbs()
        HuntStats.syncHiddenHistoryCodes(activity, myUid) {
            if (!started) return@syncHiddenHistoryCodes
            syncEntries()
            render()
        }
        render()
    }

    fun stop() {
        if (!started) return
        started = false
        roomsReg?.remove()
        roomsReg = null
        entryRegs.values.forEach { it.remove() }
        entryRegs.clear()
        fetching.clear()
        handler.removeCallbacks(ticker)
        historyDialog?.dismiss()
    }

    /** Pasang listener progres untuk room ACTIVE, dan unduh sekali entry room yang sudah COMPLETED. */
    private fun syncEntries() {
        val active = rooms.filter { it.status == RoomStatus.ACTIVE }.map { it.code }.toSet()

        entryRegs.keys.filter { it !in active }.forEach { entryRegs.remove(it)?.remove() }
        active.filter { it !in entryRegs }.forEach { code ->
            entryRegs[code] = RoomRepository.listenEntries(
                code,
                onEntries = { list ->
                    entryCache[code] = list
                    if (started) render()
                },
                onError = { }
            )
        }

        val hidden = hiddenCodes()
        rooms.filter { it.status == RoomStatus.COMPLETED && it.code !in hidden && it.code !in finalCodes }
            .forEach { r ->
                if (!fetching.add(r.code)) return@forEach
                RoomRepository.fetchEntries(r.code) { result ->
                    fetching.remove(r.code)
                    result.onSuccess {
                        entryCache[r.code] = it
                        finalCodes.add(r.code)
                    }
                    if (started) render()
                }
            }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!started) return
            if (tickTimers()) render()
            handler.postDelayed(this, TICK_MS)
        }
    }

    // ------------------------------------------------------------------
    // Render
    // ------------------------------------------------------------------

    private fun render() {
        if (!started) return
        timerViews.clear()

        val open = rooms
            .filter { it.status == RoomStatus.WAITING || it.status == RoomStatus.ACTIVE }
            .sortedWith(
                compareBy<Room> { if (it.status == RoomStatus.ACTIVE) 0 else 1 }
                    .thenByDescending { it.startedAtMillis ?: it.createdAtMillis ?: 0L }
            )
        val done = rooms
            .filter { it.status == RoomStatus.COMPLETED }
            .sortedByDescending { HuntStats.finishedAt(it) }

        // Riwayat yang dihapus pengguna disembunyikan dari daftar maupun perhitungan statistik
        val hidden = hiddenCodes()
        val visible = done.filter { it.code !in hidden }
        doneRooms = visible
        renderActive(open)
        renderHistory(visible)
        renderStats(visible)
        tickTimers()
    }

    private fun renderActive(open: List<Room>) {
        activeContainer.removeAllViews()
        open.forEach { activeContainer.addView(buildActiveCard(it)) }

        tvActiveCount.text = open.size.toString()
        // Badge jumlah hanya berguna jika ada lebih dari satu Hunt
        tvActiveCount.visibility = if (open.size > 1) View.VISIBLE else View.GONE

        val err = errorRes
        when {
            err != null -> {
                tvStatus.setText(err)
                tvStatus.visibility = View.VISIBLE
            }
            !loaded -> {
                tvStatus.setText(R.string.hd_loading)
                tvStatus.visibility = View.VISIBLE
            }
            else -> tvStatus.visibility = View.GONE
        }
        emptyCard.visibility = if (open.isEmpty() && loaded && err == null) View.VISIBLE else View.GONE
        // Create/Join tetap bisa diakses: lewat empty state, atau kartu ini saat ada Hunt/galat
        friendsCard.visibility = if (open.isNotEmpty() || err != null) View.VISIBLE else View.GONE
    }

    private fun renderHistory(done: List<Room>) {
        historyContainer.removeAllViews()
        val shown = done.take(HISTORY_PREVIEW)
        shown.forEach { historyContainer.addView(buildHistoryCard(it)) }

        tvHistoryEmpty.visibility =
            if (done.isEmpty() && loaded && errorRes == null) View.VISIBLE else View.GONE

        if (done.size > HISTORY_PREVIEW) {
            tvHistoryToggle.visibility = View.VISIBLE
            tvHistoryToggle.setText(R.string.hd_history_see_all)
        } else {
            tvHistoryToggle.visibility = View.GONE
        }
    }

    private fun renderStats(done: List<Room>) {
        val items = done.mapNotNull { r -> entryCache[r.code]?.let { HuntRoomData(r, it) } }
        val summary = HuntStats.compute(items, myUid)

        // Friends Ranking
        rankContainer.removeAllViews()
        rankContainer.addView(tv(str(R.string.hd_ranking_title), 16f, R.color.primary_text, true))
        rankContainer.addView(
            tv(str(R.string.hd_ranking_sub), 12f, R.color.secondary_text)
                .apply { layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT, top = 2) }
        )
        if (summary.ranking.isEmpty()) {
            rankContainer.addView(
                tv(str(R.string.hd_ranking_empty), 13f, R.color.secondary_text)
                    .apply { layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 12) }
            )
        } else {
            val top = summary.ranking.take(RANK_PREVIEW)
            top.forEach { rankContainer.addView(rankRow(it)) }
            summary.ranking.firstOrNull { it.uid == myUid && it !in top }
                ?.let { rankContainer.addView(rankRow(it)) }
        }

        // Hunts Completed (solo tetap dihitung), Wins, Win Streak
        statsRow.removeAllViews()
        statsRow.addView(statTile(done.size.toString(), str(R.string.hd_stat_completed), null, first = true))
        statsRow.addView(statTile(summary.wins.toString(), str(R.string.hd_stat_wins), null, first = false))
        statsRow.addView(
            statTile(
                summary.currentStreak.toString(),
                str(R.string.hd_stat_streak),
                str(R.string.hd_streak_best_format, summary.bestStreak),
                first = false
            )
        )

        // Daily Champion (hanya multiplayer, 1 per hari)
        championContainer.removeAllViews()
        championContainer.addView(championCard(summary.champion, summary.championHistory))
    }

    // ------------------------------------------------------------------
    // Kartu Hunt aktif
    // ------------------------------------------------------------------

    private fun buildActiveCard(r: Room): View {
        val entries = entryCache[r.code].orEmpty()
        val total = r.size
        val done = HuntStats.progress(r, entries, myUid)
        val team = r.mode == RoomMode.TEAM

        val card = vbox().apply {
            background = activity.getDrawable(R.drawable.bg_card)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 12)
        }

        // Baris atas: mode, kode + jumlah pemain, timer
        val head = hbox().apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(pill(modeLabel(r.mode), R.color.forest_soft, R.color.soft_white))
        head.addView(
            tv(playersText(r), 12f, R.color.secondary_text).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = lp(0, WRAP_CONTENT, weight = 1f, start = 10, end = 8)
            }
        )
        val timer = pill("", R.color.surface_secondary, R.color.deep_forest)
        timerViews.add(r to timer)
        head.addView(timer)
        card.addView(head)

        // Isi: mini grid + progress circle + keterangan
        val body = hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 14)
        }
        body.addView(miniGrid(r, entries))

        val ringBox = FrameLayout(activity).apply { layoutParams = lp(dp(76), dp(76), start = 16) }
        val ring = HuntRingView(activity).apply {
            fraction = if (total > 0) done.toFloat() / total else 0f
        }
        ringBox.addView(ring, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        ringBox.addView(
            tv("$done/$total", 15f, R.color.primary_text, true).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        )
        body.addView(ringBox)

        val info = vbox().apply { layoutParams = lp(0, WRAP_CONTENT, weight = 1f, start = 14) }
        info.addView(
            tv(
                str(if (team) R.string.hd_progress_caption_team else R.string.hd_progress_caption_individual),
                13f, R.color.secondary_text
            )
        )
        body.addView(info)
        card.addView(body)

        // Progres pemain (Individual) / kontribusi pemain (Team)
        if (r.status == RoomStatus.ACTIVE && r.members.isNotEmpty()) {
            card.addView(
                tv(
                    str(if (team) R.string.hd_players_title_team else R.string.hd_players_title_individual),
                    11f, R.color.forest_soft, true
                ).apply {
                    letterSpacing = 0.1f
                    layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT, top = 16)
                }
            )
            val palette = listOf(
                R.color.forest_soft, R.color.dusty_rose, R.color.midnight_blue,
                R.color.sage_green, R.color.hunt_orange, R.color.hunt_purple,
                R.color.hunt_blue, R.color.hunt_pink
            )
            r.members
                .map { m -> m to HuntStats.cellsOf(r, entries, m.uid) }
                .sortedByDescending { it.second }
                .forEachIndexed { i, (m, count) ->
                    val colorRes = if (m.uid == myUid) R.color.forest_soft else palette[(i + 1) % palette.size]
                    card.addView(playerRow(displayName(m.uid, m.name), count, total, c(colorRes), team))
                }
        } else if (r.status == RoomStatus.WAITING) {
            card.addView(
                tv(str(R.string.hd_waiting_hint), 12f, R.color.secondary_text)
                    .apply { layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 14) }
            )
        }

        // Tombol kembali ke permainan
        val timeUp = r.status == RoomStatus.ACTIVE && r.hasTimer && remainingMillis(r) <= 0L
        val label = when {
            r.status == RoomStatus.WAITING -> R.string.hd_btn_open_room
            timeUp -> R.string.hd_btn_see_result
            else -> R.string.hd_btn_continue
        }
        card.addView(
            tv(str(label), 14f, R.color.soft_white, true).apply {
                gravity = Gravity.CENTER
                background = activity.getDrawable(R.drawable.bg_primary_button)
                isClickable = true
                isFocusable = true
                layoutParams = lp(MATCH_PARENT, dp(46), top = 16)
                setOnClickListener { openRoom(r.code) }
            }
        )
        return card
    }

    /** Mini papan: kotak berwarna penuh = sudah selesai, kotak berbingkai warna target = belum. */
    private fun miniGrid(r: Room, entries: List<Entry>): View {
        val cols = RoomRepository.columnsFor(r.size)
        val rows = (r.size + cols - 1) / cols
        val filled = (if (r.mode == RoomMode.TEAM) entries else entries.filter { it.uid == myUid })
            .map { it.tileIndex }
            .toSet()
        val side = dp(18)
        val gap = dp(4)

        val grid = vbox()
        for (row in 0 until rows) {
            val line = hbox().apply {
                layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT).apply { if (row > 0) topMargin = gap }
            }
            for (col in 0 until cols) {
                val i = row * cols + col
                if (i >= r.size) break
                val key = r.tiles[i]
                val colorInt = c(HuntColors.find(key)?.color ?: R.color.divider_color)
                val d = GradientDrawable().apply {
                    cornerRadius = dp(5).toFloat()
                    if (i in filled) {
                        setColor(colorInt)
                        setStroke(dp(1), c(R.color.divider_color))
                    } else {
                        setColor(c(R.color.surface_secondary))
                        setStroke(dp(2), if (key == "white") c(R.color.disabled_text) else colorInt)
                    }
                }
                line.addView(
                    View(activity).apply {
                        background = d
                        layoutParams = LinearLayout.LayoutParams(side, side).apply {
                            if (col > 0) marginStart = gap
                        }
                    }
                )
            }
            grid.addView(line)
        }
        grid.contentDescription = str(R.string.hd_cd_mini_grid, filled.size, r.size)
        return grid
    }

    private fun playerRow(name: String, count: Int, total: Int, color: Int, team: Boolean): View {
        val row = hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 8)
        }
        row.addView(
            tv(name, 13f, R.color.primary_text).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = lp(dp(84), WRAP_CONTENT)
            }
        )
        row.addView(bar(count, total, color).apply { layoutParams = lp(0, dp(8), weight = 1f, start = 8, end = 8) })
        row.addView(
            tv(
                if (team) str(R.string.hd_team_cells_format, count)
                else str(R.string.hd_player_cells_format, count, total),
                12f, R.color.secondary_text, true
            ).apply {
                minWidth = dp(44)
                gravity = Gravity.END
            }
        )
        return row
    }

    private fun bar(value: Int, total: Int, color: Int): View {
        val safeTotal = total.coerceAtLeast(1)
        val v = value.coerceIn(0, safeTotal)
        val track = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = round(c(R.color.divider_color), 4)
            weightSum = safeTotal.toFloat()
        }
        track.addView(
            View(activity).apply {
                background = round(color, 4)
                layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, v.toFloat())
            }
        )
        track.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, (safeTotal - v).toFloat())
        })
        return track
    }

    // ------------------------------------------------------------------
    // Kartu riwayat (satu card per Hunt, bukan per foto)
    // ------------------------------------------------------------------

    private fun buildHistoryCard(r: Room): View {
        val entries = entryCache[r.code]
        val e = entries.orEmpty()
        val outcome = if (entries != null) HuntStats.outcome(r, e, myUid) else null
        val score = HuntStats.progress(r, e, myUid)

        val card = hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = activity.getDrawable(R.drawable.bg_card)
            setPadding(dp(12), dp(12), dp(16), dp(12))
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 12)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                historyDialog?.dismiss()
                openResults(r.code)
            }
        }
        card.addView(historyThumb(r))

        val body = vbox().apply { layoutParams = lp(0, WRAP_CONTENT, weight = 1f, start = 12) }

        // Mode + hasil
        val head = hbox().apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(pill(modeLabel(r.mode), R.color.surface_secondary, R.color.deep_forest))
        if (outcome != null) {
            val (label, bg, fg) = when (outcome) {
                HuntOutcome.WIN -> Triple(R.string.hd_result_win, R.color.forest_soft, R.color.soft_white)
                HuntOutcome.LOSS -> Triple(R.string.hd_result_loss, R.color.dusty_rose, R.color.deep_forest)
                HuntOutcome.DRAW -> Triple(R.string.hd_result_draw, R.color.soft_cream, R.color.deep_forest)
                HuntOutcome.SOLO -> Triple(R.string.hd_result_solo, R.color.surface_secondary, R.color.secondary_text)
            }
            head.addView(pill(str(label), bg, fg).apply {
                (layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(8)
            })
        }
        body.addView(head)

        // Kotak, score, waktu
        val stats = hbox().apply { layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 10) }
        stats.addView(historyStat(r.size.toString(), str(R.string.hd_label_cells)))
        stats.addView(
            historyStat(
                if (entries != null) "$score/${r.size}" else "–",
                str(R.string.hd_label_score)
            )
        )
        stats.addView(historyStat(HuntStats.durationMillis(r)?.let { formatDuration(it) } ?: "–", str(R.string.hd_label_time)))
        body.addView(stats)

        // Status selesai + tanggal
        val finished = HuntStats.finishedAt(r)
        val status = if (finished > 0L) {
            str(
                R.string.hd_status_done_date_format,
                DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(Date(finished))
            )
        } else {
            str(R.string.hd_status_done)
        }
        body.addView(
            tv(status, 11f, R.color.forest_soft, true)
                .apply { layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT, top = 8) }
        )
        card.addView(body)

        // Menu hapus riwayat
        card.addView(
            ImageView(activity).apply {
                setImageResource(R.drawable.ic_more)
                imageTintList = android.content.res.ColorStateList.valueOf(c(R.color.secondary_text))
                contentDescription = str(R.string.hd_history_menu)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                isClickable = true
                isFocusable = true
                layoutParams = lp(dp(36), dp(36), start = 4)
                setOnClickListener { showHistoryMenu(it, r) }
            }
        )
        return card
    }

    private fun showHistoryMenu(anchor: View, r: Room) {
        val menu = android.widget.PopupMenu(activity, anchor)
        menu.menu.add(0, 1, 0, R.string.hd_history_delete)
        menu.setOnMenuItemClickListener {
            confirmDeleteHistory(r)
            true
        }
        menu.show()
    }

    private fun confirmDeleteHistory(r: Room) {
        android.app.AlertDialog.Builder(activity)
            .setTitle(R.string.hd_history_delete_title)
            .setMessage(R.string.hd_history_delete_message)
            .setPositiveButton(R.string.delete) { _, _ -> deleteHistory(r.code) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Daftar kode room yang riwayatnya disembunyikan pengguna ini (disimpan lokal per akun). */
    private fun hiddenCodes(): Set<String> = HuntStats.hiddenHistoryCodes(activity, myUid)

    /**
     * Hapus riwayat: sembunyikan dari daftar & statistik, lalu hapus data milik pengguna ini (item Collection
     * dan salinan grid di perangkat). Dokumen room, entries, dan foto di Firestore tidak disentuh, jadi
     * peserta lain tetap bisa melihat hasilnya. Hanya riwayat (Hunt selesai); Hunt berlangsung tidak terpengaruh.
     */
    private fun deleteHistory(code: String) {
        HuntStats.hideHistoryCode(activity, myUid, code)
        render()
        if (historyDialog?.isShowing == true) {
            if (doneRooms.isEmpty()) historyDialog?.dismiss() else showAllHistory()
        }

        val appContext = activity.applicationContext
        Thread {
            try {
                MomentStore.loadAll(appContext)
                    .filter { it.source == MomentStore.SOURCE_FRIENDS_HUNT && it.roomCode == code }
                    .forEach { MomentStore.delete(it) }
                FriendsGridStore.dir(appContext, code).deleteRecursively()
            } catch (e: Exception) {
                // data lokal yang gagal dihapus tidak memengaruhi riwayat yang sudah disembunyikan
            }
            handler.post {
                if (!started) return@post
                loadThumbs()
                android.widget.Toast.makeText(activity, R.string.hd_history_deleted, android.widget.Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    /** Thumbnail foto pertama Hunt. Jika foto lokal belum ada, tampil kotak warna target pertama. */
    private fun historyThumb(r: Room): View {
        val tileColor = c(HuntColors.find(r.tiles.firstOrNull().orEmpty())?.color ?: R.color.surface_secondary)
        val img = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = round(tileColor, 14)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
        }
        thumbs[r.code]?.let { PhotoLoader.load(it.absolutePath, 160, img) }
        return img
    }

    /** Muat peta kode room -> foto pertama dari Moment Friends Hunt lokal (di thread background). */
    private fun loadThumbs() {
        val appContext = activity.applicationContext
        Thread {
            val map = try {
                MomentStore.loadAll(appContext)
                    .filter { it.source == MomentStore.SOURCE_FRIENDS_HUNT && it.roomCode.isNotBlank() }
                    .associate { it.roomCode to it.photo }
            } catch (e: Exception) {
                emptyMap()
            }
            handler.post {
                if (!started) return@post
                thumbs = map
                render()
            }
        }.start()
    }

    /** "Lihat Semua": riwayat lengkap dalam bottom sheet (pola dialog yang sama dengan sheet audiens). */
    private fun showAllHistory() {
        if (doneRooms.isEmpty()) return
        historyDialog?.dismiss()

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val list = vbox()
        doneRooms.forEach { list.addView(buildHistoryCard(it)) }

        val maxHeight = (activity.resources.displayMetrics.heightPixels * 0.7f).toInt()
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }

        val root = vbox().apply {
            background = activity.getDrawable(R.drawable.bg_bottom_nav)
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        root.addView(
            tv(str(R.string.hd_history_all_title), 17f, R.color.primary_text, true).apply {
                gravity = Gravity.CENTER
                layoutParams = lp(MATCH_PARENT, WRAP_CONTENT)
            }
        )
        root.addView(scroll, lp(MATCH_PARENT, WRAP_CONTENT))

        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(MATCH_PARENT, WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dialog.setOnDismissListener { if (historyDialog === dialog) historyDialog = null }
        historyDialog = dialog
        dialog.show()
    }

    private fun historyStat(value: String, label: String): View =
        vbox().apply {
            layoutParams = lp(0, WRAP_CONTENT, weight = 1f)
            addView(tv(value, 16f, R.color.primary_text, true))
            addView(tv(label, 11f, R.color.secondary_text))
        }

    // ------------------------------------------------------------------
    // Ranking & statistik
    // ------------------------------------------------------------------

    private fun rankRow(row: HuntRankRow): View {
        val me = row.uid == myUid
        val line = hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 8)
            if (me) background = round(c(R.color.surface_secondary), 12)
        }
        val (badgeBg, badgeFg) = when (row.rank) {
            1 -> R.color.forest_soft to R.color.soft_white
            2 -> R.color.sage_green to R.color.soft_white
            3 -> R.color.dusty_rose to R.color.deep_forest
            else -> R.color.soft_cream to R.color.deep_forest
        }
        line.addView(
            tv(row.rank.toString(), 13f, badgeFg, true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c(badgeBg))
                }
                layoutParams = lp(dp(28), dp(28))
            }
        )
        line.addView(
            tv(displayName(row.uid, row.name), 14f, R.color.primary_text, me).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = lp(0, WRAP_CONTENT, weight = 1f, start = 12, end = 8)
            }
        )
        val right = vbox().apply { gravity = Gravity.END }
        right.addView(tv(str(R.string.hd_wins_format, row.wins), 14f, R.color.forest_soft, true))
        right.addView(tv(str(R.string.hd_hunts_format, row.hunts), 11f, R.color.secondary_text))
        line.addView(right)
        return line
    }

    private fun statTile(value: String, label: String, sub: String?, first: Boolean): View =
        vbox().apply {
            background = activity.getDrawable(R.drawable.rm_card)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(14), dp(12), dp(14))
            // Tiga kotak sama persis: lebar sama (bobot 1, lebar 0), tinggi sama (mengikuti kotak tertinggi
            // di baris), dan jarak antar kotak sama (10dp). Teks dibatasi agar tidak mengubah ukuran kotak.
            layoutParams = lp(0, MATCH_PARENT, weight = 1f).apply { if (!first) marginStart = dp(10) }
            addView(tv(value, 24f, R.color.deep_forest, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(tv(label, 11f, R.color.secondary_text).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT, top = 2)
            })
            if (sub != null) {
                addView(tv(sub, 11f, R.color.forest_soft, true).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT, top = 2)
                })
            }
        }

    private fun championCard(champion: HuntChampion?, history: List<HuntChampionDay>): View =
        vbox().apply {
            // Memakai warna gelap tetap (cam_bottom) + teks soft_white agar terbaca di Light & Dark Mode
            background = round(c(R.color.cam_bottom), 24)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = lp(MATCH_PARENT, WRAP_CONTENT)
            addView(
                tv(str(R.string.hd_champion_title), 11f, R.color.soft_white, true).apply {
                    letterSpacing = 0.1f
                    alpha = 0.85f
                }
            )
            if (champion == null) {
                addView(
                    tv(str(R.string.hd_champion_empty), 13f, R.color.soft_white).apply {
                        alpha = 0.85f
                        layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 6)
                    }
                )
            } else {
                addView(
                    hbox().apply {
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 6)
                        addView(
                            tv(displayName(champion.uid, champion.name), 20f, R.color.soft_white, true).apply {
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                                layoutParams = lp(0, WRAP_CONTENT, weight = 1f, end = 8)
                            }
                        )
                        addView(
                            tv(str(R.string.hd_champion_wins_format, champion.wins), 13f, R.color.soft_white)
                                .apply { alpha = 0.85f }
                        )
                    }
                )
            }
            // Riwayat champion hari-hari sebelumnya (3 terakhir)
            history.take(3).forEachIndexed { i, h ->
                if (i == 0) {
                    addView(
                        tv(str(R.string.hd_champion_history_title), 11f, R.color.soft_white, true)
                            .apply {
                                letterSpacing = 0.1f
                                alpha = 0.85f
                                layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 14)
                            }
                    )
                }
                val date = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(Date(h.dayMillis))
                addView(
                    tv(
                        str(
                            R.string.hd_champion_history_format,
                            date, displayName(h.champion.uid, h.champion.name), h.champion.wins
                        ),
                        12f, R.color.soft_white
                    ).apply {
                        alpha = 0.85f
                        layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 4)
                    }
                )
            }
            addView(
                tv(str(R.string.hd_champion_note), 11f, R.color.soft_white)
                    .apply {
                        alpha = 0.7f
                        layoutParams = lp(MATCH_PARENT, WRAP_CONTENT, top = 8)
                    }
            )
        }

    // ------------------------------------------------------------------
    // Timer
    // ------------------------------------------------------------------

    private fun remainingMillis(r: Room): Long {
        val total = r.durationMinutes * 60_000L
        val start = r.startedAtMillis ?: return total
        return total - (System.currentTimeMillis() - start)
    }

    private fun clock(ms: Long): String {
        val s = (ms + 999L) / 1000L
        return str(R.string.rm_timer_format, (s / 60L).toInt(), (s % 60L).toInt())
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = ms / 1000L
        val h = (totalSec / 3600L).toInt()
        val m = ((totalSec % 3600L) / 60L).toInt()
        val s = (totalSec % 60L).toInt()
        return if (h > 0) str(R.string.hd_duration_hm_format, h, m) else str(R.string.rm_timer_format, m, s)
    }

    /**
     * Perbarui teks timer semua kartu aktif. Mengembalikan true jika ada room yang baru saja
     * kehabisan waktu (kartu perlu digambar ulang). Room yang waktunya habis ditutup lewat
     * finishGame, sama seperti yang dilakukan layar Room; server menolak jika belum waktunya.
     */
    private fun tickTimers(): Boolean {
        var changed = false
        val now = System.currentTimeMillis()
        for ((r, view) in timerViews) {
            when {
                r.status == RoomStatus.WAITING ->
                    setTimerPill(view, str(R.string.hd_status_waiting), false)
                r.hasTimer -> {
                    val remaining = remainingMillis(r)
                    if (remaining <= 0L) {
                        setTimerPill(view, str(R.string.rm_time_up), true)
                        if (finishRequested.add(r.code)) {
                            RoomRepository.finishGame(r.code) { }
                            changed = true
                        }
                    } else {
                        setTimerPill(view, str(R.string.hd_timer_left_format, clock(remaining)), remaining < 60_000L)
                    }
                }
                else -> {
                    val elapsed = r.startedAtMillis?.let { (now - it).coerceAtLeast(0L) } ?: 0L
                    setTimerPill(view, str(R.string.hd_timer_running_format, clock(elapsed)), false)
                }
            }
        }
        return changed
    }

    private fun setTimerPill(view: TextView, text: String, alert: Boolean) {
        view.text = text
        view.setTextColor(c(if (alert) R.color.soft_white else R.color.deep_forest))
        view.background = round(c(if (alert) R.color.error_color else R.color.surface_secondary), 12)
    }

    // ------------------------------------------------------------------
    // Util
    // ------------------------------------------------------------------

    private fun openRoom(code: String) {
        activity.startActivity(
            Intent(activity, RoomActivity::class.java).putExtra(RoomActivity.EXTRA_ROOM_CODE, code)
        )
    }

    /** Hunt yang sudah selesai: buka halaman Hasil Hunt (hanya untuk peserta room). */
    private fun openResults(code: String) {
        activity.startActivity(
            Intent(activity, HuntResultsActivity::class.java)
                .putExtra(HuntResultsActivity.EXTRA_ROOM_CODE, code)
        )
    }

    private fun modeLabel(mode: RoomMode): String =
        str(if (mode == RoomMode.TEAM) R.string.rm_mode_team else R.string.rm_mode_individual)

    private fun playersText(r: Room): String =
        if (r.status == RoomStatus.WAITING) {
            str(R.string.hd_players_waiting_format, r.code, r.members.size, r.maxPlayers)
        } else {
            str(R.string.hd_players_format, r.code, r.members.size)
        }

    private fun displayName(uid: String, name: String): String =
        if (uid == myUid) str(R.string.hd_you) else name.ifBlank { "Pemain" }

    private fun str(id: Int, vararg args: Any): String = activity.getString(id, *args)

    private fun c(colorRes: Int): Int = activity.getColor(colorRes)

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun vbox() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private fun hbox() = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }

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
        TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(c(colorRes))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun pill(value: String, bgRes: Int, fgRes: Int) =
        tv(value, 11f, fgRes, true).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = round(c(bgRes), 12)
            layoutParams = lp(WRAP_CONTENT, WRAP_CONTENT)
        }
}