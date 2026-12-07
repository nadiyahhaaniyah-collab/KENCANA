package com.kencana.app

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Satu kotak hasil grid Friends Hunt: warna target, pemilik foto (kontribusi Team), dan waktu ambil. */
data class GridCell(
    val index: Int,
    val colorKey: String,
    val ownerUid: String = "",
    val ownerName: String = "",
    val takenAt: Long = 0L
)

data class Moment(
    val photo: File,
    val meta: File,
    val source: String,
    val caption: String,
    val audience: String,
    val createdAt: Long,
    val colorKey: String = "",
    val roomCode: String = "",
    /** Hasil grid Friends Hunt: semua foto grid berurutan (null = file hilang). Kosong untuk momen biasa. */
    val gridPhotos: List<File?> = emptyList(),
    val gridColumns: Int = 3,
    /** Warna target tiap kotak (HuntColor.key) untuk hasil grid Friends Hunt; dipakai filter warna. */
    val cellColors: List<String> = emptyList(),
    /** Rincian tiap kotak hasil grid Friends Hunt (kosong untuk data lama / momen biasa). */
    val gridCells: List<GridCell> = emptyList(),
    /** True jika pengguna memilih Share to Profile. Default privat. */
    val sharedToProfile: Boolean = false,
    /** Daftar UID teman yang dipilih untuk audiens specific_friends. */
    val allowedFriendIds: List<String> = emptyList(),
    /** ID dokumen di Firestore sharedMoments jika dibagikan ke teman (kosong untuk Hanya Saya). */
    val cloudId: String = ""
) {
    val isGrid: Boolean get() = gridPhotos.isNotEmpty()
}

/**
 * Penyimpanan lokal momen: setiap momen = satu file foto (.jpg) + satu file metadata (.json)
 * di folder files/moments/<uid akun>. Nanti disinkronkan ke Firebase.
 */
object MomentStore {

    const val SOURCE_CAMERA = "camera_moment"
    const val SOURCE_COLOR_HUNT = "color_hunt"
    const val SOURCE_FRIENDS_HUNT = "friends_hunt"

    /** Folder momen milik akun yang sedang login. */
    fun dir(context: Context): File {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: "guest"
        val root = File(context.filesDir, "moments")
        val userDir = File(root, uid).apply { mkdirs() }

        // Pindahkan file lama (sebelum ada akun) ke folder akun ini
        root.listFiles { f -> f.isFile }?.forEach { old ->
            old.renameTo(File(userDir, old.name))
        }
        return userDir
    }

    /** Semua momen yang sudah disimpan, terbaru lebih dulu. Panggil dari thread background. */
    fun loadAll(context: Context): List<Moment> {
        val metaFiles = dir(context).listFiles { f -> f.extension.equals("json", ignoreCase = true) }
            ?: return emptyList()
        return metaFiles.mapNotNull { readMoment(it) }.sortedByDescending { it.createdAt }
    }

    /** Muat satu momen berdasarkan file fotonya. Null jika metadata tidak ada atau rusak. */
    fun loadForPhoto(photo: File): Moment? {
        val meta = File(photo.parentFile, photo.nameWithoutExtension + ".json")
        if (!meta.exists()) return null
        return readMoment(meta)
    }

    /** Jumlah foto Color Hunt per kategori warna (kunci = HuntColor.key). */
    fun countByColor(context: Context): Map<String, Int> =
        loadAll(context)
            .filter { it.source == SOURCE_COLOR_HUNT && it.colorKey.isNotBlank() }
            .groupingBy { it.colorKey }
            .eachCount()

    /** Foto grid Friends Hunt: nama folder + daftar nama file di metadata. Kosong jika bukan grid. */
    private fun readGridPhotos(parent: File?, json: JSONObject): List<File?> {
        val folder = json.optString("gridDir", "")
        val names = json.optJSONArray("grid") ?: return emptyList()
        if (folder.isEmpty() || parent == null) return emptyList()
        val base = File(parent, File(folder).name)
        return List(names.length()) { i ->
            File(base, File(names.optString(i, "")).name).takeIf { it.exists() }
        }
    }

    private fun readMoment(metaFile: File): Moment? {
        return try {
            val json = JSONObject(metaFile.readText())
            val photo = File(metaFile.parentFile, File(json.getString("file")).name)
            if (!photo.exists()) return null
            Moment(
                photo = photo,
                meta = metaFile,
                source = json.optString("source", SOURCE_CAMERA),
                caption = json.optString("caption", ""),
                audience = json.optString("audience", ComposerActivity.AUDIENCE_ONLY_ME),
                createdAt = json.optLong("createdAt", photo.lastModified()),
                colorKey = json.optString("colorKey", ""),
                roomCode = json.optString("roomCode", ""),
                gridPhotos = readGridPhotos(metaFile.parentFile, json),
                gridColumns = json.optInt("gridColumns", 3).coerceIn(1, 5),
                cellColors = json.optJSONArray("cellColors")?.let { a ->
                    List(a.length()) { i -> a.optString(i, "") }
                } ?: emptyList(),
                gridCells = json.optJSONArray("cells")?.let { a ->
                    List(a.length()) { i ->
                        val c = a.optJSONObject(i)
                        GridCell(
                            index = c?.optInt("index", i) ?: i,
                            colorKey = c?.optString("colorKey", "").orEmpty(),
                            ownerUid = c?.optString("ownerUid", "").orEmpty(),
                            ownerName = c?.optString("ownerName", "").orEmpty(),
                            takenAt = c?.optLong("takenAt", 0L) ?: 0L
                        )
                    }
                } ?: emptyList(),
                sharedToProfile = json.optBoolean("sharedToProfile", false),
                allowedFriendIds = json.optJSONArray("allowedFriendIds")?.let { a ->
                    List(a.length()) { i -> a.optString(i, "") }.filter { it.isNotEmpty() }
                } ?: emptyList(),
                cloudId = json.optString("cloudId", "")
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Simpan metadata untuk foto Camera Moment biasa. */
    fun saveCameraMomentMeta(
        photo: File,
        caption: String,
        audience: String,
        allowedFriendIds: List<String> = emptyList(),
        cloudId: String = "",
        createdAt: Long = System.currentTimeMillis()
    ): Boolean {
        return try {
            val json = JSONObject().apply {
                put("file", photo.name)
                put("source", SOURCE_CAMERA)
                put("caption", caption)
                put("audience", audience)
                put("allowedFriendIds", JSONArray(allowedFriendIds))
                put("cloudId", cloudId)
                put("createdAt", createdAt)
            }
            File(photo.parentFile, photo.nameWithoutExtension + ".json").writeText(json.toString())
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Simpan metadata untuk foto Color Hunt. Hanya sembilan kategori warna yang diterima.
     * Caption boleh kosong. Audiens memakai nilai yang sama dengan Camera Moment (default Hanya Saya).
     */
    fun saveColorHuntMeta(
        photo: File,
        colorKey: String,
        caption: String = "",
        audience: String = ComposerActivity.AUDIENCE_ONLY_ME,
        allowedFriendIds: List<String> = emptyList(),
        cloudId: String = "",
        createdAt: Long = System.currentTimeMillis()
    ): Boolean {
        if (HuntColors.find(colorKey) == null) return false
        return try {
            val json = JSONObject().apply {
                put("file", photo.name)
                put("source", SOURCE_COLOR_HUNT)
                put("colorKey", colorKey)
                put("caption", caption)
                put("audience", audience)
                put("allowedFriendIds", JSONArray(allowedFriendIds))
                put("cloudId", cloudId)
                put("createdAt", createdAt)
            }
            File(photo.parentFile, photo.nameWithoutExtension + ".json").writeText(json.toString())
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Simpan metadata untuk foto Friends Hunt (foto milik pemain ini di sebuah room).
     * Foto tetap tersimpan di perangkat; hanya status "warna ditemukan" yang dibagikan ke room.
     */
    fun saveFriendsHuntMeta(
        photo: File,
        colorKey: String,
        roomCode: String,
        caption: String = ""
    ): Boolean {
        if (HuntColors.find(colorKey) == null || roomCode.isBlank()) return false
        return try {
            val json = JSONObject().apply {
                put("file", photo.name)
                put("source", SOURCE_FRIENDS_HUNT)
                put("colorKey", colorKey)
                put("roomCode", roomCode)
                put("caption", caption)
                put("audience", ComposerActivity.AUDIENCE_ONLY_ME)
                put("createdAt", System.currentTimeMillis())
            }
            File(photo.parentFile, photo.nameWithoutExtension + ".json").writeText(json.toString())
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Simpan hasil grid Friends Hunt milik akun ini sebagai SATU item Collection pribadi.
     * Cover (thumbnail) = foto pertama grid; seluruh foto disalin ke folder FHG_<kodeRoom> dan
     * dibuka lengkap (3 kolom x baris) di halaman detail. Rasio tiap foto tetap 1:1.
     * Metadata: room, ukuran grid, tiap kotak (warna target, pemilik, waktu), progres, dan status
     * Share to Profile (default false; jika [sharedToProfile] null, pilihan lama dipertahankan).
     * ID tetap per room (folder milik akun), jadi menyimpan ulang memperbarui item yang sama.
     * Metadata ditulis paling akhir, sehingga jika gagal di tengah jalan item tidak muncul setengah jadi.
     */
    fun saveFriendsHuntGrid(
        context: Context,
        roomCode: String,
        caption: String,
        photos: List<File>,
        columns: Int,
        cells: List<GridCell> = emptyList(),
        mode: String = "",
        playerUid: String = "",
        sharedToProfile: Boolean? = null
    ): Boolean {
        if (roomCode.isBlank() || photos.isEmpty() || photos.any { !it.exists() }) return false
        return try {
            val dir = dir(context)
            val id = "FHG_" + roomCode.filter { it.isLetterOrDigit() }
            val folder = File(dir, id).apply { mkdirs() }

            val names = photos.mapIndexed { i, src ->
                val dest = File(folder, "cell_$i.jpg")
                src.copyTo(dest, overwrite = true)
                dest.name
            }
            val cover = File(dir, "$id.jpg")
            photos.first().copyTo(cover, overwrite = true)

            val metaFile = File(dir, "$id.json")
            val old = try {
                JSONObject(metaFile.readText())
            } catch (e: Exception) {
                null
            }
            val json = JSONObject().apply {
                put("file", cover.name)
                put("source", SOURCE_FRIENDS_HUNT)
                put("roomCode", roomCode)
                put("caption", caption)
                put("audience", ComposerActivity.AUDIENCE_ONLY_ME)
                put("createdAt", old?.optLong("createdAt", System.currentTimeMillis()) ?: System.currentTimeMillis())
                put("gridDir", id)
                put("grid", JSONArray(names))
                put("gridColumns", columns)
                put("gridSize", photos.size)
                put("mode", mode)
                put("playerUid", playerUid)
                put("score", photos.size)
                put("progress", "${photos.size}/${photos.size}")
                put("cellColors", JSONArray(cells.map { it.colorKey }))
                put("cells", JSONArray().apply {
                    cells.forEach { c ->
                        put(JSONObject().apply {
                            put("index", c.index)
                            put("colorKey", c.colorKey)
                            put("file", "cell_${c.index}.jpg")
                            put("ownerUid", c.ownerUid)
                            put("ownerName", c.ownerName)
                            put("takenAt", c.takenAt)
                        })
                    }
                })
                // Privat secara default; pilihan pengguna (Pribadi / Bagikan ke Profile) disimpan di sini
                put("sharedToProfile", sharedToProfile ?: old?.optBoolean("sharedToProfile", false) ?: false)
            }
            metaFile.writeText(json.toString())
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Perbarui audiens, daftar teman terpilih, dan cloudId di metadata lokal. */
    fun updateSharing(
        moment: Moment,
        audience: String,
        allowedFriendIds: List<String>,
        cloudId: String
    ): Boolean {
        return try {
            val json = JSONObject(moment.meta.readText())
            json.put("audience", audience)
            json.put("allowedFriendIds", JSONArray(allowedFriendIds))
            json.put("cloudId", cloudId)
            moment.meta.writeText(json.toString())
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Ubah status Share to Profile suatu momen (tidak mengubah isi Collection pribadinya). */
    fun setSharedToProfile(moment: Moment, shared: Boolean): Boolean {
        return try {
            val json = JSONObject(moment.meta.readText())
            json.put("sharedToProfile", shared)
            moment.meta.writeText(json.toString())
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Ubah caption momen. */
    fun updateCaption(moment: Moment, caption: String): Boolean {
        return try {
            val json = JSONObject(moment.meta.readText())
            json.put("caption", caption)
            moment.meta.writeText(json.toString())
            true
        } catch (e: Exception) {
            false
        }
    }

    fun delete(moment: Moment): Boolean {
        val photoDeleted = !moment.photo.exists() || moment.photo.delete()
        if (photoDeleted) {
            // Hasil grid Friends Hunt: hapus juga foto-foto grid di foldernya
            if (moment.isGrid) {
                File(moment.meta.parentFile, moment.photo.nameWithoutExtension).deleteRecursively()
            }
            moment.meta.delete()
        }
        return photoDeleted
    }
}