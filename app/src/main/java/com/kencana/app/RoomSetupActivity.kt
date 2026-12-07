package com.kencana.app

import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.google.firebase.auth.FirebaseAuth

/**
 * Halaman Create Room (khusus Host) untuk Friends Hunt: ukuran grid (9, 12, atau 15 foto),
 * mode (Individual Grid / Shared Grid), durasi (tanpa batas, diakhiri Host, atau hitung mundur),
 * jumlah pemain, dan ringkasan. Ukuran grid berlaku untuk semua peserta room.
 */
class RoomSetupActivity : KencanaComponentActivity() {

    private companion object {
        const val KEY_SIZE = "key_size"
        const val KEY_MODE = "key_mode"
        const val KEY_DURATION = "key_duration"
        const val KEY_PLAYERS = "key_players"
        const val KEY_TILES = "key_tiles"
        const val MAX_TILES = 15
    }

    private var size = 9
    private var mode = RoomMode.INDIVIDUAL
    private var duration = RoomRepository.DEFAULT_DURATION
    private var players = 4

    /** Warna tiap kotak (kunci HuntColor); null = belum dipilih. Panjang tetap MAX_TILES. */
    private val tiles: MutableList<String?> = MutableList(MAX_TILES) { null }
    private var isBusy = false
    private var activeDialog: Dialog? = null

    private lateinit var boardContainer: LinearLayout
    private lateinit var durationRow: LinearLayout
    private lateinit var tvDurationNote: TextView
    private lateinit var summaryContainer: LinearLayout
    private lateinit var tvPlayers: TextView
    private lateinit var tvError: TextView
    private lateinit var btnPlayersMinus: View
    private lateinit var btnPlayersPlus: View
    private lateinit var btnCreate: View
    private lateinit var cardIndividual: View
    private lateinit var cardTeam: View
    private lateinit var chips: Map<Int, TextView>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (FirebaseAuth.getInstance().currentUser == null) {
            Toast.makeText(this, R.string.room_error_not_signed_in, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        setContentView(R.layout.activity_room_setup)

        // Pulihkan pilihan saat layar diputar
        if (savedInstanceState != null) {
            size = savedInstanceState.getInt(KEY_SIZE, 9).takeIf { it in RoomRepository.BOARD_SIZES } ?: 9
            mode = runCatching { RoomMode.valueOf(savedInstanceState.getString(KEY_MODE).orEmpty()) }
                .getOrDefault(RoomMode.INDIVIDUAL)
            duration = savedInstanceState.getInt(KEY_DURATION, duration)
                .takeIf { it in RoomRepository.DURATION_OPTIONS } ?: RoomRepository.DEFAULT_DURATION
            players = savedInstanceState.getInt(KEY_PLAYERS, players)
                .coerceIn(1, RoomRepository.MAX_MEMBERS)
            savedInstanceState.getStringArray(KEY_TILES)?.forEachIndexed { i, key ->
                if (i < MAX_TILES && HuntColors.find(key) != null) tiles[i] = key
            }
        }

        boardContainer = findViewById(R.id.boardContainer)
        durationRow = findViewById(R.id.durationRow)
        tvDurationNote = findViewById(R.id.tvDurationNote)
        summaryContainer = findViewById(R.id.summaryContainer)
        tvPlayers = findViewById(R.id.tvPlayers)
        tvError = findViewById(R.id.tvSetupError)
        btnPlayersMinus = findViewById(R.id.btnPlayersMinus)
        btnPlayersPlus = findViewById(R.id.btnPlayersPlus)
        btnCreate = findViewById(R.id.btnCreateRoom)
        cardIndividual = findViewById(R.id.cardIndividual)
        cardTeam = findViewById(R.id.cardTeam)
        chips = mapOf(
            9 to findViewById<TextView>(R.id.chipSize9),
            12 to findViewById<TextView>(R.id.chipSize12),
            15 to findViewById<TextView>(R.id.chipSize15)
        )

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        chips.forEach { (n, chip) ->
            chip.text = getString(R.string.rm_size_format, n)
            chip.setOnClickListener {
                size = n
                tvError.visibility = View.GONE
                renderAll()
            }
        }
        cardIndividual.setOnClickListener {
            mode = RoomMode.INDIVIDUAL
            renderMode()
            renderSummary()
        }
        cardTeam.setOnClickListener {
            mode = RoomMode.TEAM
            renderMode()
            renderSummary()
        }
        btnPlayersMinus.setOnClickListener {
            if (players > 1) {
                players--
                renderPlayers()
                renderSummary()
            }
        }
        btnPlayersPlus.setOnClickListener {
            if (players < RoomRepository.MAX_MEMBERS) {
                players++
                renderPlayers()
                renderSummary()
            } else {
                Toast.makeText(this, R.string.gm_players_max_reached, Toast.LENGTH_SHORT).show()
            }
        }
        btnCreate.setOnClickListener { createRoom() }

        renderAll()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SIZE, size)
        outState.putString(KEY_MODE, mode.name)
        outState.putInt(KEY_DURATION, duration)
        outState.putInt(KEY_PLAYERS, players)
        outState.putStringArray(KEY_TILES, Array(MAX_TILES) { tiles[it].orEmpty() })
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Tampilan
    // ------------------------------------------------------------------

    private fun renderAll() {
        renderChips()
        renderMode()
        renderDuration()
        renderPlayers()
        renderBoard()
        renderSummary()
    }

    private fun gridLabel(n: Int): String {
        val cols = RoomRepository.columnsFor(n)
        return getString(R.string.rm_grid_format, cols, n / cols)
    }

    private fun modeLabel(): String = getString(
        if (mode == RoomMode.TEAM) R.string.rm_mode_team else R.string.rm_mode_individual
    )

    private fun durationText(minutes: Int): String = when (minutes) {
        RoomRepository.DURATION_NO_LIMIT -> getString(R.string.gm_duration_no_limit)
        RoomRepository.DURATION_HOST_ONLY -> getString(R.string.gm_duration_host)
        else -> getString(R.string.gm_summary_duration_value, minutes)
    }

    private fun renderChips() {
        chips.forEach { (n, chip) ->
            val selected = n == size
            chip.setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
            chip.setTextColor(getColor(if (selected) R.color.soft_white else R.color.primary_text))
            chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun renderMode() {
        cardIndividual.setBackgroundResource(
            if (mode == RoomMode.INDIVIDUAL) R.drawable.rm_card_selected else R.drawable.rm_card
        )
        cardTeam.setBackgroundResource(
            if (mode == RoomMode.TEAM) R.drawable.rm_card_selected else R.drawable.rm_card
        )
    }

    /**
     * Durasi: dua pilihan utama (Tanpa batas waktu, Diakhiri oleh Host) dan satu baris
     * hitung mundur 5-30 menit.
     */
    private fun renderDuration() {
        durationRow.removeAllViews()

        val main = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(44))
        }
        listOf(RoomRepository.DURATION_NO_LIMIT, RoomRepository.DURATION_HOST_ONLY).forEach { value ->
            main.addView(durationChip(value, 6))
        }
        durationRow.addView(main)

        val timers = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { topMargin = dp(8) }
        }
        RoomRepository.TIMER_OPTIONS.forEach { value -> timers.addView(durationChip(value, 3)) }
        durationRow.addView(timers)

        tvDurationNote.setText(
            when (duration) {
                RoomRepository.DURATION_NO_LIMIT -> R.string.gm_duration_note_no_limit
                RoomRepository.DURATION_HOST_ONLY -> R.string.gm_duration_note_host
                else -> R.string.gm_duration_note_timer
            }
        )
    }

    private fun durationChip(value: Int, margin: Int): TextView {
        val selected = value == duration
        return TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                marginStart = dp(margin)
                marginEnd = dp(margin)
            }
            gravity = Gravity.CENTER
            text = durationText(value)
            textSize = 13f
            setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
            setTextColor(getColor(if (selected) R.color.soft_white else R.color.primary_text))
            setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                duration = value
                renderDuration()
                renderSummary()
            }
        }
    }

    private fun renderPlayers() {
        tvPlayers.text = getString(R.string.gm_players_format, players)
        btnPlayersMinus.alpha = if (players > 1) 1f else 0.4f
        btnPlayersPlus.alpha = if (players < RoomRepository.MAX_MEMBERS) 1f else 0.4f
    }

    /** Pratinjau grid: kotak bernomor 1..N dengan susunan yang dipilih Host. */
    private fun renderBoard() {
        boardContainer.removeAllViews()

        val cols = RoomRepository.columnsFor(size)
        val rows = size / cols
        val gap = dp(8)
        val side = (resources.displayMetrics.widthPixels - dp(40) - gap * (cols - 1)) / cols
        val tileHeight = minOf(side, dp(84))

        for (r in 0 until rows) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, tileHeight).apply {
                    if (r > 0) topMargin = gap
                }
            }
            for (c in 0 until cols) {
                val index = r * cols + c
                val picked = HuntColors.find(tiles[index])
                row.addView(TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                        if (c > 0) marginStart = gap
                    }
                    gravity = Gravity.CENTER
                    textSize = 16f
                    setTypeface(null, Typeface.BOLD)
                    if (picked != null) {
                        val bg = GradientDrawable().apply {
                            cornerRadius = dp(20).toFloat()
                            setColor(getColor(picked.color))
                            setStroke(dp(1), getColor(R.color.divider_color))
                        }
                        background = bg
                        text = "${index + 1}\n${getString(picked.name)}"
                        setTextColor(
                            getColor(if (picked.darkText) R.color.hunt_dark_text else R.color.soft_white)
                        )
                    } else {
                        setBackgroundResource(R.drawable.rm_tile_empty)
                        text = "${index + 1}\n${getString(R.string.rm_tile_empty)}"
                        setTextColor(getColor(R.color.secondary_text))
                    }
                    contentDescription = getString(R.string.fh_cd_preview_cell_format, index + 1)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { showColorPicker(index) }
                })
            }
            boardContainer.addView(row)
        }
    }

    // ------------------------------------------------------------------
    // Ringkasan (kartu): judul + status, lalu baris rincian
    // ------------------------------------------------------------------

    private fun renderSummary() {
        summaryContainer.removeAllViews()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            text = getString(R.string.gm_summary_title_format, modeLabel(), gridLabel(size))
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.primary_text))
        })
        val missing = missingCount()
        header.addView(TextView(this).apply {
            setBackgroundResource(if (missing == 0) R.drawable.bg_chip_selected else R.drawable.bg_chip)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            text = getString(
                if (missing == 0) R.string.gm_summary_ready else R.string.gm_summary_incomplete
            )
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(if (missing == 0) R.color.soft_white else R.color.primary_text))
        })
        btnCreate.alpha = if (missing == 0) 1f else 0.5f
        summaryContainer.addView(header)

        summaryContainer.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply {
                topMargin = dp(14)
                bottomMargin = dp(4)
            }
            setBackgroundColor(getColor(R.color.divider_color))
        })

        summaryContainer.addView(
            summaryRow(
                getString(R.string.gm_summary_board),
                getString(R.string.gm_summary_board_value, size, gridLabel(size))
            )
        )
        summaryContainer.addView(
            summaryRow(getString(R.string.gm_summary_colors), colorsSummary(missing))
        )
        summaryContainer.addView(summaryRow(getString(R.string.gm_summary_mode), modeLabel()))
        summaryContainer.addView(
            summaryRow(getString(R.string.gm_summary_duration), durationText(duration))
        )
        summaryContainer.addView(
            summaryRow(
                getString(R.string.gm_summary_players),
                if (players == 1) getString(R.string.gm_summary_players_solo)
                else getString(R.string.gm_summary_players_value, players)
            )
        )
        summaryContainer.addView(
            summaryRow(
                getString(R.string.fh_summary_flow),
                getString(
                    if (mode == RoomMode.TEAM) R.string.fh_summary_flow_shared
                    else R.string.fh_summary_flow_individual
                )
            )
        )
    }

    private fun summaryRow(label: String, value: String): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
            addView(TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(84), WRAP_CONTENT)
                text = label
                textSize = 13f
                setTextColor(getColor(R.color.secondary_text))
            })
            addView(TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                text = value
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(getColor(R.color.primary_text))
            })
        }

    // ------------------------------------------------------------------
    // Create Room
    // ------------------------------------------------------------------

    private fun createRoom() {
        if (isBusy) return

        // Semua kotak wajib sudah diberi warna sebelum room dibuat
        val missing = missingCount()
        if (missing > 0) {
            tvError.text = getString(R.string.rm_setup_incomplete_format, missing)
            tvError.visibility = View.VISIBLE
            return
        }

        val config = RoomConfig(
            mode, size, duration, players,
            tiles = tiles.take(size).map { it.orEmpty() }
        )
        if (!config.isValid()) {
            tvError.setText(R.string.rm_error_invalid)
            tvError.visibility = View.VISIBLE
            return
        }
        tvError.visibility = View.GONE

        isBusy = true
        btnCreate.alpha = 0.6f
        RoomRepository.createRoom(config) { result ->
            if (isDestroyed) return@createRoom
            isBusy = false
            btnCreate.alpha = if (missingCount() == 0) 1f else 0.5f
            result.onSuccess { code ->
                startActivity(
                    Intent(this, RoomActivity::class.java)
                        .putExtra(RoomActivity.EXTRA_ROOM_CODE, code)
                )
                finish()
            }.onFailure {
                Toast.makeText(
                    this,
                    getString(RoomRepository.errorMessage(it)) + "\n[" + RoomRepository.errorDetail(it) + "]",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // ------------------------------------------------------------------
    // Pilih warna tiap kotak
    // ------------------------------------------------------------------

    /** Jumlah kotak (dari ukuran grid yang dipilih) yang belum diberi warna. */
    private fun missingCount(): Int = (0 until size).count { HuntColors.find(tiles[it]) == null }

    /** Ringkasan warna: sisa kotak kosong, atau jumlah tiap warna jika sudah lengkap. */
    private fun colorsSummary(missing: Int): String {
        if (missing == size) return getString(R.string.gm_summary_colors_none)
        if (missing > 0) return getString(R.string.gm_summary_missing_format, missing)
        return HuntColors.all
            .map { hunt -> hunt to (0 until size).count { tiles[it] == hunt.key } }
            .filter { it.second > 0 }
            .joinToString(", ") { (hunt, n) ->
                getString(R.string.rm_color_count_format, n, getString(hunt.name))
            }
    }

    /** Dialog pilih satu dari sembilan warna untuk kotak [index]. */
    private fun showColorPicker(index: Int) {
        if (isBusy) return
        activeDialog?.dismiss()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.rm_pick_color_title, index + 1))
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
            .create()

        HuntColors.all.chunked(3).forEach { rowItems ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(72)).apply {
                    bottomMargin = dp(8)
                }
            }
            rowItems.forEach { hunt ->
                val selected = tiles[index] == hunt.key
                row.addView(TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                        marginStart = dp(4)
                        marginEnd = dp(4)
                    }
                    background = GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat()
                        setColor(getColor(hunt.color))
                        setStroke(
                            if (selected) dp(3) else dp(1),
                            getColor(if (selected) R.color.deep_forest else R.color.divider_color)
                        )
                    }
                    gravity = Gravity.CENTER
                    text = getString(hunt.name)
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(
                        getColor(if (hunt.darkText) R.color.hunt_dark_text else R.color.soft_white)
                    )
                    contentDescription = getString(R.string.cd_color_tile, getString(hunt.name))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        tiles[index] = hunt.key
                        tvError.visibility = View.GONE
                        dialog.dismiss()
                        renderBoard()
                        renderSummary()
                    }
                })
            }
            content.addView(row)
        }

        activeDialog = dialog
        dialog.show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}