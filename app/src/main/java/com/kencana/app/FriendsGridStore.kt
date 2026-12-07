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
 * Grid Friends Hunt milik satu akun di satu room, disimpan di perangkat.
 * [cells] berisi nama file foto tiap kotak ("" = belum ada foto milik perangkat ini).
 * [uploaded] menandai foto yang sudah diterima Firestore (false = masih antre dikirim).
 */
data class LocalGrid(
    val size: Int,
    val mode: String,
    val cells: List<String>,
    val uploaded: List<Boolean>,
    val caption: String,
    val finalized: Boolean,
    val createdAt: Long
) {
    fun hasPhoto(index: Int): Boolean = cells.getOrNull(index)?.isNotEmpty() == true
    val pendingCount: Int get() = cells.indices.count { hasPhoto(it) && !uploaded[it] }
}

/**
 * Penyimpanan lokal Friends Hunt: files/friends_grid/<uid>/<kodeRoom>/grid.json + foto.
 * Foto tidak pernah dihapus kecuali digantikan retake yang BERHASIL, jadi foto yang sudah
 * tersimpan tetap aman saat kamera pindah kotak, aplikasi ditutup, atau permainan berakhir.
 * Semua fungsi dipanggil dari main thread.
 */
object FriendsGridStore {

    const val GRID_FILE = "grid.json"

    fun dir(context: Context, code: String): File {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: "guest"
        return File(File(File(context.filesDir, "friends_grid"), uid), code).apply { mkdirs() }
    }

    fun file(context: Context, code: String, name: String): File = File(dir(context, code), name)

    fun photoFile(context: Context, code: String, grid: LocalGrid, index: Int): File? {
        val name = grid.cells.getOrNull(index)?.takeIf { it.isNotEmpty() } ?: return null
        return file(context, code, name).takeIf { it.exists() }
    }

    fun newPhotoFile(context: Context, code: String, index: Int): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmssSSS", Locale.US).format(Date())
        return File(dir(context, code), "cell_${index}_$stamp.jpg")
    }

    /** Muat grid room ini. Jika belum ada (atau ukurannya berbeda), buat yang kosong. */
    fun load(context: Context, code: String, size: Int, mode: String): LocalGrid {
        val meta = File(dir(context, code), GRID_FILE)
        if (meta.exists()) {
            try {
                val json = JSONObject(meta.readText())
                if (json.getInt("size") == size) {
                    val cellsJson = json.getJSONArray("cells")
                    val upJson = json.optJSONArray("uploaded")
                    val cells = List(size) { i ->
                        val name = File(cellsJson.optString(i, "")).name
                        if (name.isNotEmpty() && file(context, code, name).exists()) name else ""
                    }
                    val uploaded = List(size) { i -> upJson?.optBoolean(i, false) ?: false }
                    return LocalGrid(
                        size, json.optString("mode", mode), cells, uploaded,
                        json.optString("caption", ""), json.optBoolean("finalized", false),
                        json.optLong("createdAt", System.currentTimeMillis())
                    )
                }
            } catch (e: Exception) {
                // File rusak: pakai grid kosong; foto di folder tidak dihapus
            }
        }
        return LocalGrid(
            size, mode, List(size) { "" }, List(size) { false }, "", false, System.currentTimeMillis()
        )
    }

    private fun write(context: Context, code: String, grid: LocalGrid): Boolean = try {
        val json = JSONObject().apply {
            put("size", grid.size)
            put("mode", grid.mode)
            put("cells", JSONArray(grid.cells))
            put("uploaded", JSONArray(grid.uploaded))
            put("caption", grid.caption)
            put("finalized", grid.finalized)
            put("createdAt", grid.createdAt)
            put("roomCode", code)
        }
        File(dir(context, code), GRID_FILE).writeText(json.toString())
        true
    } catch (e: Exception) {
        false
    }

    /** Isi kotak dengan foto baru (belum terkirim). Foto lama di kotak itu tidak dihapus di sini. */
    fun setCell(context: Context, code: String, grid: LocalGrid, index: Int, photo: File, uploaded: Boolean): LocalGrid? {
        if (index !in 0 until grid.size) return null
        val cells = grid.cells.toMutableList().also { it[index] = photo.name }
        val ups = grid.uploaded.toMutableList().also { it[index] = uploaded }
        val updated = grid.copy(cells = cells, uploaded = ups)
        return if (write(context, code, updated)) updated else null
    }

    /** Ganti foto kotak setelah retake berhasil; file lama baru dihapus setelah data baru tersimpan. */
    fun replaceCell(context: Context, code: String, grid: LocalGrid, index: Int, photo: File): LocalGrid? {
        val old = grid.cells.getOrNull(index).orEmpty()
        val updated = setCell(context, code, grid, index, photo, true) ?: return null
        if (old.isNotEmpty() && old != photo.name) file(context, code, old).delete()
        return updated
    }

    fun markUploaded(context: Context, code: String, grid: LocalGrid, index: Int, name: String): LocalGrid {
        // Hanya tandai jika kotak masih memakai file yang sama (bukan hasil retake lain)
        if (grid.cells.getOrNull(index) != name) return grid
        val ups = grid.uploaded.toMutableList().also { it[index] = true }
        val updated = grid.copy(uploaded = ups)
        write(context, code, updated)
        return updated
    }

    /** Pindahkan foto ke kotak lain (Shared Grid: kotak asal sudah diambil pemain lain). */
    fun moveCell(context: Context, code: String, grid: LocalGrid, from: Int, to: Int): LocalGrid? {
        val name = grid.cells.getOrNull(from)?.takeIf { it.isNotEmpty() } ?: return null
        if (to !in 0 until grid.size || grid.hasPhoto(to)) return null
        val cells = grid.cells.toMutableList().also { it[from] = ""; it[to] = name }
        val ups = grid.uploaded.toMutableList().also { it[from] = false; it[to] = false }
        val updated = grid.copy(cells = cells, uploaded = ups)
        return if (write(context, code, updated)) updated else null
    }

    /** Lepas foto dari grid tanpa menghapus file-nya (disimpan sebagai cadangan di folder). */
    fun releaseCell(context: Context, code: String, grid: LocalGrid, index: Int): LocalGrid {
        val cells = grid.cells.toMutableList().also { it[index] = "" }
        val ups = grid.uploaded.toMutableList().also { it[index] = false }
        val updated = grid.copy(cells = cells, uploaded = ups)
        write(context, code, updated)
        return updated
    }

    // ------------------------------------------------------------------
    // Collection: satu grid yang sudah disimpan = satu item (cover = foto pertama)
    // ------------------------------------------------------------------

    /** True jika [moment] adalah hasil grid Friends Hunt (bukan foto tunggal). */
    fun isGridMoment(moment: Moment): Boolean =
        moment.source == MomentStore.SOURCE_FRIENDS_HUNT && moment.meta.name == GRID_FILE

    /**
     * Semua grid Friends Hunt milik akun ini yang sudah disimpan (finalized), sebagai satu
     * [Moment] per room. Foto cover = foto pertama grid. Panggil dari thread background.
     */
    fun finalizedMoments(context: Context): List<Moment> {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: "guest"
        val root = File(File(context.filesDir, "friends_grid"), uid)
        val rooms = root.listFiles { f -> f.isDirectory } ?: return emptyList()
        return rooms.mapNotNull { roomDir ->
            try {
                val meta = File(roomDir, GRID_FILE)
                if (!meta.isFile) return@mapNotNull null
                val json = JSONObject(meta.readText())
                if (!json.optBoolean("finalized", false)) return@mapNotNull null
                val cells = json.getJSONArray("cells")
                val cover = (0 until cells.length())
                    .map { i -> cells.optString(i, "") }
                    .filter { it.isNotEmpty() }
                    .map { File(roomDir, File(it).name) }
                    .firstOrNull { it.isFile } ?: return@mapNotNull null
                Moment(
                    photo = cover,
                    meta = meta,
                    source = MomentStore.SOURCE_FRIENDS_HUNT,
                    caption = json.optString("caption", ""),
                    audience = ComposerActivity.AUDIENCE_ONLY_ME,
                    createdAt = meta.lastModified(),
                    roomCode = roomDir.name
                )
            } catch (e: Exception) {
                null
            }
        }
    }

    /** Grid tersimpan untuk dibuka dari Collection. Null jika belum disimpan atau rusak. */
    fun loadSaved(context: Context, code: String): LocalGrid? {
        return try {
            val meta = File(dir(context, code), GRID_FILE)
            if (!meta.isFile) return null
            val json = JSONObject(meta.readText())
            if (!json.optBoolean("finalized", false)) return null
            val size = json.getInt("size")
            if (size <= 0) return null
            load(context, code, size, json.optString("mode", ""))
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // Foto milik pemain lain / perangkat lain (cache hasil unduhan)
    // ------------------------------------------------------------------

    fun remoteFile(context: Context, code: String, index: Int): File? =
        dir(context, code).listFiles { f -> f.name.startsWith("r${index}_") }
            ?.maxByOrNull { it.lastModified() }

    fun saveRemote(context: Context, code: String, index: Int, bytes: ByteArray): File? = try {
        val old = dir(context, code).listFiles { f -> f.name.startsWith("r${index}_") }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmssSSS", Locale.US).format(Date())
        val out = File(dir(context, code), "r${index}_$stamp.jpg")
        out.writeBytes(bytes)
        old?.forEach { it.delete() }
        out
    } catch (e: Exception) {
        null
    }

    /** Foto yang tampil di kotak: file lokal, atau cache unduhan jika foto milik orang lain. */
    fun displayFile(context: Context, code: String, grid: LocalGrid, index: Int): File? =
        photoFile(context, code, grid, index) ?: remoteFile(context, code, index)

    // ------------------------------------------------------------------
    // Simpan hasil (caption + salinan seluruh foto)
    // ------------------------------------------------------------------

    /**
     * Tandai grid selesai dan simpan caption. Foto milik orang lain yang sudah diunduh
     * ikut disalin menjadi foto lokal, supaya hasil grid utuh dan bisa dibuka kembali.
     * Mengembalikan null (tanpa mengubah apa pun) jika ada kotak tanpa foto.
     */
    fun finalize(context: Context, code: String, grid: LocalGrid, caption: String): LocalGrid? {
        val cells = grid.cells.toMutableList()
        val ups = grid.uploaded.toMutableList()
        for (i in 0 until grid.size) {
            if (grid.hasPhoto(i)) continue
            val remote = remoteFile(context, code, i) ?: return null
            val copy = newPhotoFile(context, code, i)
            try {
                remote.copyTo(copy, overwrite = true)
            } catch (e: Exception) {
                copy.delete()
                return null
            }
            cells[i] = copy.name
            ups[i] = true
        }
        val updated = grid.copy(cells = cells, uploaded = ups, caption = caption, finalized = true)
        return if (write(context, code, updated)) updated else null
    }
}