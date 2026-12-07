package com.kencana.app

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Satu sesi Color Hunt = satu grid foto (9, 12, atau 16 kotak).
 * [cells] berisi nama file foto tiap kotak, atau string kosong jika kotak belum terisi.
 */
data class HuntSession(
    val size: Int,
    val createdAt: Long,
    val cells: List<String>
) {
    val columns: Int get() = ColorHuntSession.columnsFor(size)
    val rows: Int get() = size / columns
    val filledCount: Int get() = cells.count { it.isNotEmpty() }
    val isComplete: Boolean get() = filledCount == size

    fun isFilled(index: Int): Boolean = cells.getOrNull(index)?.isNotEmpty() == true

    /** Kotak kosong berikutnya setelah [after] (berputar ke awal). -1 jika semua sudah terisi. */
    fun nextEmpty(after: Int = -1): Int {
        for (step in 1..size) {
            val i = (after + step + size) % size
            if (!isFilled(i)) return i
        }
        return -1
    }
}

/** Hasil Color Hunt yang sudah disimpan permanen: satu sesi = satu grid = satu item. */
data class HuntResult(
    val id: String,
    val size: Int,
    val caption: String,
    val createdAt: Long,
    val cells: List<String>
)

/**
 * Penyimpanan sesi Color Hunt yang sedang berjalan, per akun:
 * files/hunt_sessions/<uid>/active/session.json + foto tiap kotak.
 * Ukuran grid dan foto tetap tersimpan walau aplikasi ditutup.
 */
object ColorHuntSession {

    val SIZES = listOf(9, 12, 16)

    fun columnsFor(size: Int): Int = if (size == 16) 4 else 3

    /** Warna target tiap kotak: bergilir dari sembilan kategori. Tidak ada validasi warna. */
    fun targetFor(index: Int): HuntColor = HuntColors.all[index % HuntColors.all.size]

    private fun dir(context: Context): File {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: "guest"
        return File(File(File(context.filesDir, "hunt_sessions"), uid), "active").apply { mkdirs() }
    }

    fun photoFile(context: Context, session: HuntSession, index: Int): File? {
        val name = session.cells.getOrNull(index)?.takeIf { it.isNotEmpty() } ?: return null
        return File(dir(context), name)
    }

    fun newPhotoFile(context: Context, index: Int): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmssSSS", Locale.US).format(Date())
        return File(dir(context), "cell_${index}_$stamp.jpg")
    }

    /** Sesi aktif, atau null jika belum ada / rusak. Kotak yang filenya hilang dianggap kosong. */
    fun load(context: Context): HuntSession? {
        val meta = File(dir(context), "session.json")
        if (!meta.exists()) return null
        return try {
            val json = JSONObject(meta.readText())
            val size = json.getInt("size")
            if (size !in SIZES) return null
            val arr = json.getJSONArray("cells")
            val cells = List(size) { i ->
                val name = File(arr.optString(i, "")).name
                if (name.isNotEmpty() && File(dir(context), name).exists()) name else ""
            }
            HuntSession(size, json.optLong("createdAt", System.currentTimeMillis()), cells)
        } catch (e: Exception) {
            null
        }
    }

    private fun write(context: Context, session: HuntSession): Boolean = try {
        val json = JSONObject().apply {
            put("size", session.size)
            put("createdAt", session.createdAt)
            put("cells", JSONArray(session.cells))
        }
        File(dir(context), "session.json").writeText(json.toString())
        true
    } catch (e: Exception) {
        false
    }

    /** Mulai sesi baru dan hapus sesi sebelumnya. */
    fun start(context: Context, size: Int): HuntSession? {
        if (size !in SIZES) return null
        discard(context)
        val session = HuntSession(size, System.currentTimeMillis(), List(size) { "" })
        return if (write(context, session)) session else null
    }

    /** Isi (atau ganti) satu kotak dengan [photo] yang sudah berada di folder sesi. */
    fun setCell(context: Context, index: Int, photo: File): HuntSession? {
        val current = load(context) ?: return null
        if (index !in 0 until current.size) return null
        val old = current.cells[index]
        val cells = current.cells.toMutableList().also { it[index] = photo.name }
        val updated = current.copy(cells = cells)
        if (!write(context, updated)) return null
        if (old.isNotEmpty() && old != photo.name) File(dir(context), old).delete()
        return updated
    }

    fun discard(context: Context) {
        dir(context).listFiles()?.forEach { it.delete() }
    }

    // ------------------------------------------------------------------
    // Simpan permanen: files/hunt_results/<uid>/<id>/result.json + cell_N.jpg
    // ------------------------------------------------------------------

    private fun resultsRoot(context: Context): File {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: "guest"
        return File(File(context.filesDir, "hunt_results"), uid).apply { mkdirs() }
    }

    /**
     * Simpan sesi yang sudah penuh sebagai hasil permanen (dengan caption), lalu kosongkan sesi aktif.
     * Foto disalin dulu; sesi aktif baru dihapus setelah semuanya berhasil, jadi tidak ada foto yang hilang.
     */
    fun finalize(context: Context, caption: String): HuntResult? {
        val session = load(context) ?: return null
        if (!session.isComplete) return null

        val id = SimpleDateFormat("yyyyMMdd_HHmmssSSS", Locale.US).format(Date())
        val target = File(resultsRoot(context), id)
        return try {
            target.mkdirs()
            val names = session.cells.mapIndexed { i, name ->
                val dest = File(target, "cell_$i.jpg")
                File(dir(context), name).copyTo(dest, overwrite = true)
                dest.name
            }
            val createdAt = System.currentTimeMillis()
            val json = JSONObject().apply {
                put("id", id)
                put("size", session.size)
                put("caption", caption)
                put("createdAt", createdAt)
                put("cells", JSONArray(names))
            }
            File(target, "result.json").writeText(json.toString())
            discard(context)
            HuntResult(id, session.size, caption, createdAt, names)
        } catch (e: Exception) {
            target.deleteRecursively()
            null
        }
    }
}