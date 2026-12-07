package com.kencana.app

import android.content.Context
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import java.util.Calendar

/** Satu room beserta kotak-kotak yang sudah selesai di dalamnya. */
data class HuntRoomData(val room: Room, val entries: List<Entry>)

/** Hasil satu Hunt bagi satu pemain. SOLO = room 1 pemain (tanpa Win/Loss). DRAW = tidak ada yang menyelesaikan kotak. */
enum class HuntOutcome { WIN, LOSS, DRAW, SOLO }

data class HuntRankRow(val uid: String, val name: String, val wins: Int, val hunts: Int, val rank: Int)

data class HuntChampion(val uid: String, val name: String, val wins: Int)

/** Champion satu hari (riwayat Daily Champion). [dayMillis] = waktu selesai salah satu Hunt hari itu. */
data class HuntChampionDay(val dayMillis: Long, val champion: HuntChampion)

data class HuntSummary(
    val wins: Int,
    val currentStreak: Int,
    val bestStreak: Int,
    val ranking: List<HuntRankRow>,
    val champion: HuntChampion?,
    /** Champion hari-hari sebelumnya (terbaru dulu), dihitung dari Hunt multiplayer yang tersimpan. */
    val championHistory: List<HuntChampionDay> = emptyList()
)

/**
 * Aturan skor Friends Hunt (murni logika, memakai data room + entries yang sudah ada):
 *  - Multiplayer = minimal 2 pemain di room. Hanya multiplayer yang bisa Win/Loss.
 *  - Room 1 pemain (solo) tidak punya Win/Loss: tetap dihitung Hunts Completed, tetapi tidak
 *    masuk Win, Friends Ranking, Win Streak, maupun Daily Champion.
 *  - Team Mode: semua pemain Win jika seluruh kotak terisi, selain itu semua Loss.
 *  - Individual Mode: tepat 1 pemenang = kotak terbanyak; jika seri, yang mencapai skor itu lebih
 *    dulu (waktu entry terakhirnya paling awal) menang; pemain lain Loss. Jika tidak ada yang
 *    menyelesaikan kotak, hasilnya DRAW (tanpa Win/Loss).
 *  - Daily Champion: dari Hunt multiplayer yang selesai pada hari tertentu, pemain dengan Win
 *    terbanyak. Seri: total kotak terbanyak, lalu total waktu penyelesaian tercepat, lalu nama.
 *  - Semua statistik DIHITUNG ULANG dari data room + entries (tidak ada penghitung yang disimpan),
 *    sehingga event selesai yang terpanggil berkali-kali tidak bisa menghitung ganda.
 */
object HuntStats {

    fun isMultiplayer(room: Room): Boolean = room.members.size >= 2

    private fun validEntries(room: Room, entries: List<Entry>): List<Entry> {
        val ids = room.members.map { it.uid }.toSet()
        return entries.filter { it.uid in ids && it.tileIndex in 0 until room.size }
    }

    /** Jumlah kotak berbeda yang sudah terisi di room (dipakai Team Mode). */
    fun doneTiles(room: Room, entries: List<Entry>): Int =
        validEntries(room, entries).map { it.tileIndex }.distinct().size

    /** Jumlah kotak yang diselesaikan satu pemain. */
    fun cellsOf(room: Room, entries: List<Entry>, uid: String): Int =
        validEntries(room, entries).filter { it.uid == uid }.map { it.tileIndex }.distinct().size

    /** Progres utama kartu: Team = kotak tim, Individual = kotak milik [uid]. */
    fun progress(room: Room, entries: List<Entry>, uid: String): Int =
        if (room.mode == RoomMode.TEAM) doneTiles(room, entries) else cellsOf(room, entries, uid)

    fun outcome(room: Room, entries: List<Entry>, uid: String): HuntOutcome {
        if (!isMultiplayer(room)) return HuntOutcome.SOLO
        if (room.mode == RoomMode.TEAM) {
            return if (doneTiles(room, entries) >= room.size) HuntOutcome.WIN else HuntOutcome.LOSS
        }
        val winner = individualWinner(room, entries) ?: return HuntOutcome.DRAW
        return if (winner == uid) HuntOutcome.WIN else HuntOutcome.LOSS
    }

    /**
     * Pemenang tunggal Individual Mode, atau null jika tidak ada yang menyelesaikan kotak.
     * Kotak terbanyak menang; seri dipecah waktu pencapaian skor (entry terakhir paling awal),
     * lalu nama dan uid agar hasilnya selalu deterministik.
     */
    fun individualWinner(room: Room, entries: List<Entry>): String? {
        val valid = validEntries(room, entries)
        val ranked = room.members.map { m ->
            val own = valid.filter { it.uid == m.uid }
            Triple(m, own.map { it.tileIndex }.distinct().size, own.maxOfOrNull { it.version } ?: Long.MAX_VALUE)
        }.filter { it.second > 0 }
        return ranked.sortedWith(
            compareByDescending<Triple<RoomMember, Int, Long>> { it.second }
                .thenBy { it.third }
                .thenBy { it.first.name.lowercase() }
                .thenBy { it.first.uid }
        ).firstOrNull()?.first?.uid
    }

    /** Waktu selesai room (ms); jika belum tercatat, pakai waktu mulai atau dibuat. */
    fun finishedAt(room: Room): Long =
        room.finishedAtMillis ?: room.startedAtMillis ?: room.createdAtMillis ?: 0L

    /** Lama permainan (ms), null jika waktu mulai/selesai belum tercatat. Dibatasi durasi timer. */
    fun durationMillis(room: Room): Long? {
        val start = room.startedAtMillis ?: return null
        val end = room.finishedAtMillis ?: return null
        val d = end - start
        if (d < 0L) return null
        return if (room.hasTimer) minOf(d, room.durationMinutes * 60_000L) else d
    }

    /** Hitung Win, Win Streak, Friends Ranking, dan Daily Champion dari room yang COMPLETED. */
    fun compute(items: List<HuntRoomData>, myUid: String, now: Long = System.currentTimeMillis()): HuntSummary {
        val multi = items
            .filter { it.room.status == RoomStatus.COMPLETED && isMultiplayer(it.room) }
            .sortedBy { finishedAt(it.room) }

        // Win & Win Streak milik sendiri (DRAW tidak memutus maupun menambah streak)
        var wins = 0
        var current = 0
        var best = 0
        for (d in multi) {
            if (d.room.members.none { it.uid == myUid }) continue
            when (outcome(d.room, d.entries, myUid)) {
                HuntOutcome.WIN -> {
                    wins++
                    current++
                    if (current > best) best = current
                }
                HuntOutcome.LOSS -> current = 0
                else -> Unit
            }
        }

        // Friends Ranking: jumlah Win tiap pemain di seluruh Hunt multiplayer yang selesai
        val names = linkedMapOf<String, String>()
        val winMap = mutableMapOf<String, Int>()
        val huntMap = mutableMapOf<String, Int>()
        for (d in multi) {
            for (m in d.room.members) {
                names[m.uid] = m.name
                huntMap[m.uid] = (huntMap[m.uid] ?: 0) + 1
                if (outcome(d.room, d.entries, m.uid) == HuntOutcome.WIN) {
                    winMap[m.uid] = (winMap[m.uid] ?: 0) + 1
                }
            }
        }
        val order = names.keys.sortedWith(
            compareByDescending<String> { winMap[it] ?: 0 }
                .thenBy { huntMap[it] ?: 0 }
                .thenBy { names[it].orEmpty().lowercase() }
        )
        val rows = mutableListOf<HuntRankRow>()
        order.forEachIndexed { i, uid ->
            val w = winMap[uid] ?: 0
            val h = huntMap[uid] ?: 0
            val prev = rows.lastOrNull()
            val rank = if (prev != null && prev.wins == w && prev.hunts == h) prev.rank else i + 1
            rows.add(HuntRankRow(uid, names[uid].orEmpty(), w, h, rank))
        }

        // Daily Champion: hanya multiplayer, tepat 1 per hari; hari-hari lalu menjadi riwayat
        val byDay = multi.groupBy { dayKey(finishedAt(it.room)) }
        val champion = byDay[dayKey(now)]?.let { championOf(it) }
        val history = byDay.entries
            .filter { it.key != dayKey(now) }
            .mapNotNull { (_, day) ->
                championOf(day)?.let { HuntChampionDay(finishedAt(day.first().room), it) }
            }
            .sortedByDescending { it.dayMillis }

        return HuntSummary(wins, current, best, rows, champion, history)
    }

    private fun dayKey(ms: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
    }

    /**
     * Champion dari Hunt multiplayer pada satu hari: Win terbanyak; seri -> total kotak terbanyak;
     * seri -> total waktu penyelesaian tercepat; seri -> nama lalu uid. Null jika tidak ada Win.
     */
    private fun championOf(day: List<HuntRoomData>): HuntChampion? {
        val names = mutableMapOf<String, String>()
        val wins = mutableMapOf<String, Int>()
        val cells = mutableMapOf<String, Int>()
        val time = mutableMapOf<String, Long>()
        for (d in day) {
            val dur = durationMillis(d.room) ?: 0L
            for (m in d.room.members) {
                names[m.uid] = m.name
                cells[m.uid] = (cells[m.uid] ?: 0) + cellsOf(d.room, d.entries, m.uid)
                time[m.uid] = (time[m.uid] ?: 0L) + dur
                if (outcome(d.room, d.entries, m.uid) == HuntOutcome.WIN) {
                    wins[m.uid] = (wins[m.uid] ?: 0) + 1
                }
            }
        }
        val uid = wins.keys.sortedWith(
            compareByDescending<String> { wins[it] ?: 0 }
                .thenByDescending { cells[it] ?: 0 }
                .thenBy { time[it] ?: 0L }
                .thenBy { names[it].orEmpty().lowercase() }
                .thenBy { it }
        ).firstOrNull() ?: return null
        return HuntChampion(uid, names[uid].orEmpty(), wins[uid] ?: 0)
    }

    private fun historyPrefs(context: Context, uid: String) =
        context.getSharedPreferences("hunt_history_$uid", Context.MODE_PRIVATE)

    /** Daftar kode room yang riwayatnya sudah dihapus/disembunyikan oleh pengguna [uid]. */
    fun hiddenHistoryCodes(context: Context, uid: String): Set<String> =
        historyPrefs(context, uid).getStringSet("hidden", emptySet())?.toSet().orEmpty()

    /**
     * Tandai kode room sebagai riwayat yang dihapus untuk [uid] (lokal + sinkronisasi Firestore)
     * agar tetap tersembunyi dan tidak dihitung statistik meski aplikasi dipasang ulang.
     */
    fun hideHistoryCode(context: Context, uid: String, code: String) {
        val updated = hiddenHistoryCodes(context, uid) + code
        historyPrefs(context, uid).edit().putStringSet("hidden", updated).apply()
        if (code.isNotBlank()) {
            FirebaseFirestore.getInstance()
                .collection("users")
                .document(uid)
                .set(mapOf("hiddenRoomCodes" to FieldValue.arrayUnion(code)), SetOptions.merge())
        }
    }

    /**
     * Sinkronkan daftar riwayat tersembunyi dari Firestore (`users/{uid}.hiddenRoomCodes`) ke lokal.
     * Memanggil [onChanged] di main thread bila ada kode baru dari cloud.
     */
    fun syncHiddenHistoryCodes(context: Context, uid: String, onChanged: () -> Unit) {
        val appContext = context.applicationContext
        val ref = FirebaseFirestore.getInstance().collection("users").document(uid)
        ref.get().addOnSuccessListener { doc ->
            val cloud = (doc.get("hiddenRoomCodes") as? List<*>)
                ?.filterIsInstance<String>()
                ?.filter { it.isNotBlank() }
                ?.toSet()
                .orEmpty()
            val local = hiddenHistoryCodes(appContext, uid)
            val merged = local + cloud
            if (merged != local) {
                historyPrefs(appContext, uid).edit().putStringSet("hidden", merged).apply()
                onChanged()
            }
            val missingInCloud = local - cloud
            if (missingInCloud.isNotEmpty()) {
                ref.set(
                    mapOf("hiddenRoomCodes" to FieldValue.arrayUnion(*missingInCloud.toTypedArray())),
                    SetOptions.merge()
                )
            }
        }
    }
}