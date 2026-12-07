package com.kencana.app

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import kotlin.random.Random

enum class RoomStatus { WAITING, ACTIVE, COMPLETED, CANCELLED }

enum class RoomMode { INDIVIDUAL, TEAM }

data class RoomMember(val uid: String, val name: String)

/**
 * Konfigurasi room yang ditentukan Host: mode, ukuran grid (9, 12, atau 15 foto), warna tiap
 * kotak, durasi, dan jumlah pemain.
 *
 * tiles: kunci warna (HuntColor.key) untuk tiap kotak, urut dari kotak 1. Jumlahnya harus
 * sama dengan size, dan setiap kotak wajib sudah diberi salah satu dari sembilan warna.
 * durationMinutes: 0 = tanpa batas waktu, -1 = diakhiri Host, 5..30 = hitung mundur.
 */
data class RoomConfig(
    val mode: RoomMode,
    val size: Int,
    val durationMinutes: Int = RoomRepository.DEFAULT_DURATION,
    val maxPlayers: Int = RoomRepository.MAX_MEMBERS,
    val tiles: List<String> = emptyList()
) {
    fun isValid(): Boolean =
        size in RoomRepository.BOARD_SIZES &&
            tiles.size == size &&
            tiles.all { HuntColors.find(it) != null } &&
            durationMinutes in RoomRepository.DURATION_OPTIONS &&
            maxPlayers in 1..RoomRepository.MAX_MEMBERS
}

data class Room(
    val code: String,
    val hostUid: String,
    val status: RoomStatus,
    val mode: RoomMode,
    val tiles: List<String>,
    val durationMinutes: Int,
    val maxPlayers: Int,
    val members: List<RoomMember>,
    val startedAtMillis: Long?,
    // [Dashboard Hunt] waktu selesai & dibuat, untuk riwayat dan statistik
    val finishedAtMillis: Long? = null,
    val createdAtMillis: Long? = null
) {
    /** Jumlah kotak grid. */
    val size: Int get() = tiles.size

    /** True jika permainan memakai hitung mundur. */
    val hasTimer: Boolean get() = durationMinutes > 0
}

/** Satu kotak yang sudah berhasil diselesaikan seorang pemain. */
data class Entry(
    val id: String,
    val uid: String,
    val name: String,
    val tileIndex: Int,
    val colorKey: String,
    /** Waktu foto terakhir diubah (ms). Berubah saat retake, dipakai untuk menyegarkan cache. */
    val version: Long = 0L
)

/** Satu suka: [likerUid] menyukai hasil milik [ownerUid] di sebuah room (rooms/{kode}/likes/{owner}_{liker}). */
data class Like(val ownerUid: String, val likerUid: String)

enum class RoomError {
    NOT_SIGNED_IN, NOT_FOUND, FULL, NOT_JOINABLE, INVALID,
    TILE_TAKEN, NOT_ACTIVE, PHOTO_INVALID,
    NETWORK, PERMISSION, UNKNOWN
}

class RoomException(val error: RoomError) : Exception(error.name)

/**
 * Room Friends Hunt di Cloud Firestore: koleksi `rooms`, dokumen = kode room.
 *  - rooms/{code}            : konfigurasi, status, anggota
 *  - rooms/{code}/entries    : kotak yang selesai (ringan, didengarkan realtime)
 *  - rooms/{code}/photos     : foto terkompresi tiap kotak (berat, dibaca hanya saat perlu)
 * Operasi penting memakai transaksi, dan aturan akses dijaga lagi oleh Firestore Security Rules.
 *
 * Semua callback dipanggil di main thread.
 */
object RoomRepository {

    const val CODE_LENGTH = 6
    const val MAX_MEMBERS = 20
    const val DURATION_NO_LIMIT = 0
    const val DURATION_HOST_ONLY = -1
    const val DEFAULT_DURATION = DURATION_NO_LIMIT
    const val MAX_PHOTO_BYTES = 400_000
    val TIMER_OPTIONS = listOf(5, 10, 15, 20, 30)
    val DURATION_OPTIONS = listOf(DURATION_NO_LIMIT, DURATION_HOST_ONLY) + TIMER_OPTIONS

    /** Ukuran grid yang boleh dibuat Host: 3x3, 3x4, 3x5. */
    val BOARD_SIZES = listOf(9, 12, 15)

    /** Ukuran papan room lama (1, 4, 9) tetap bisa dibuka. */
    private val LEGACY_SIZES = listOf(1, 4, 9)

    fun isSupportedSize(size: Int): Boolean = size in BOARD_SIZES || size in LEGACY_SIZES

    /** Jumlah kolom grid: 3 untuk grid baru, 1 atau 2 untuk papan lama. */
    fun columnsFor(size: Int): Int = when (size) {
        1 -> 1
        4 -> 2
        else -> 3
    }

    /** Daftar kunci warna pengisi `tiles` (tidak dipakai sebagai target foto). */
    fun placeholderTiles(size: Int): List<String> =
        List(size) { HuntColors.all[it % HuntColors.all.size].key }

    private const val COLLECTION = "rooms"
    private const val MAX_CODE_ATTEMPTS = 5

    // Tanpa karakter yang mudah tertukar (0/O, 1/I)
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private class CodeCollision : Exception()

    private val db: FirebaseFirestore get() = FirebaseFirestore.getInstance()

    fun normalizeCode(raw: String): String =
        raw.trim().uppercase().filter { it in ALPHABET }

    fun isValidCode(code: String): Boolean =
        code.length == CODE_LENGTH && code.all { it in ALPHABET }

    /** Id dokumen entry: Team = satu per kotak, Individual = satu per (pemain, kotak). */
    fun entryIdFor(mode: RoomMode, uid: String, tileIndex: Int): String =
        if (mode == RoomMode.TEAM) "t$tileIndex" else "${uid}_$tileIndex"

    private fun currentUid(): String? = FirebaseAuth.getInstance().currentUser?.uid

    private fun currentName(): String {
        val user = FirebaseAuth.getInstance().currentUser
        return user?.displayName?.takeIf { it.isNotBlank() }
            ?: user?.email?.substringBefore('@')?.takeIf { it.isNotBlank() }
            ?: "Pemain"
    }

    private fun randomCode(): String =
        buildString { repeat(CODE_LENGTH) { append(ALPHABET[Random.nextInt(ALPHABET.length)]) } }

    /** Ubah error apa pun (termasuk yang dibungkus transaksi) menjadi RoomException. */
    private fun mapError(t: Throwable?): RoomException {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is RoomException) return cur
            cur = cur.cause
        }
        cur = t
        while (cur != null) {
            if (cur is FirebaseFirestoreException) {
                return when (cur.code) {
                    FirebaseFirestoreException.Code.UNAVAILABLE,
                    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                        RoomException(RoomError.NETWORK)
                    FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                        RoomException(RoomError.PERMISSION)
                    else -> RoomException(RoomError.UNKNOWN)
                }
            }
            cur = cur.cause
        }
        return RoomException(RoomError.UNKNOWN)
    }

    private fun isCollision(t: Throwable?): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is CodeCollision) return true
            cur = cur.cause
        }
        return false
    }

    /** Teks pesan (resource string) untuk error room. */
    fun errorMessage(t: Throwable): Int = when (mapError(t).error) {
        RoomError.NOT_SIGNED_IN -> R.string.room_error_not_signed_in
        RoomError.NOT_FOUND -> R.string.room_error_not_found
        RoomError.FULL -> R.string.room_error_full
        RoomError.NOT_JOINABLE -> R.string.rm_error_not_joinable
        RoomError.INVALID -> R.string.rm_error_invalid
        RoomError.TILE_TAKEN -> R.string.gm_error_tile_taken
        RoomError.NOT_ACTIVE -> R.string.gm_error_not_active
        RoomError.PHOTO_INVALID -> R.string.gm_error_photo
        RoomError.NETWORK -> R.string.err_auth_network
        RoomError.PERMISSION -> R.string.room_error_permission
        RoomError.UNKNOWN -> R.string.err_auth_unknown
    }

    /**
     * Kode galat yang jelas untuk ditampilkan/dicatat, mis. "PERMISSION_DENIED" (ditolak Firestore rules),
     * "UNAVAILABLE" (jaringan), atau nama RoomError. Log lengkap ada di Logcat dengan tag "KencanaRoom".
     */
    fun errorDetail(t: Throwable): String {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is FirebaseFirestoreException) return cur.code.name
            cur = cur.cause
        }
        return mapError(t).error.name
    }

    private fun idsOf(snap: DocumentSnapshot): List<String> =
        (snap.get("memberIds") as? List<*>)?.filterIsInstance<String>().orEmpty()

    private fun tilesOf(snap: DocumentSnapshot): List<String> =
        (snap.get("tiles") as? List<*>)?.filterIsInstance<String>().orEmpty()

    private fun maxPlayersOf(snap: DocumentSnapshot): Int =
        (snap.getLong("maxPlayers") ?: MAX_MEMBERS.toLong()).toInt()

    // ------------------------------------------------------------------
    // Buat room (Host otomatis menjadi anggota pertama dan ikut bermain)
    // ------------------------------------------------------------------

    fun createRoom(config: RoomConfig, onResult: (Result<String>) -> Unit) {
        val uid = currentUid()
        if (uid == null) {
            onResult(Result.failure(RoomException(RoomError.NOT_SIGNED_IN)))
            return
        }
        if (!config.isValid()) {
            onResult(Result.failure(RoomException(RoomError.INVALID)))
            return
        }
        tryCreate(uid, currentName(), config, MAX_CODE_ATTEMPTS, onResult)
    }

    private fun tryCreate(
        uid: String,
        name: String,
        config: RoomConfig,
        attemptsLeft: Int,
        onResult: (Result<String>) -> Unit
    ) {
        val code = randomCode()
        val ref = db.collection(COLLECTION).document(code)

        db.runTransaction { tx ->
            if (tx.get(ref).exists()) throw CodeCollision()
            tx.set(
                ref,
                hashMapOf<String, Any>(
                    "hostUid" to uid,
                    "status" to RoomStatus.WAITING.name,
                    "mode" to config.mode.name,
                    "boardSize" to config.size,
                    "tiles" to config.tiles,
                    "durationMinutes" to config.durationMinutes,
                    "maxPlayers" to config.maxPlayers,
                    "memberIds" to listOf(uid),
                    "memberNames" to mapOf(uid to name),
                    "createdAt" to FieldValue.serverTimestamp()
                )
            )
            code
        }.addOnSuccessListener { onResult(Result.success(code)) }
            .addOnFailureListener { e ->
                if (isCollision(e)) {
                    if (attemptsLeft > 1) {
                        tryCreate(uid, name, config, attemptsLeft - 1, onResult)
                    } else {
                        onResult(Result.failure(RoomException(RoomError.UNKNOWN)))
                    }
                } else {
                    android.util.Log.e("KencanaRoom", "createRoom gagal", e)
                    onResult(Result.failure(mapError(e)))
                }
            }
    }

    // ------------------------------------------------------------------
    // Gabung / keluar
    // ------------------------------------------------------------------

    /**
     * Gabung ke room dengan kode. Syarat anggota baru: room WAITING, belum penuh
     * (sesuai jumlah pemain yang diatur Host), dan UID belum terdaftar.
     * Jika sudah anggota, langsung berhasil (tidak ditambah dua kali).
     */
    fun joinRoom(rawCode: String, onResult: (Result<String>) -> Unit) {
        val uid = currentUid()
        if (uid == null) {
            onResult(Result.failure(RoomException(RoomError.NOT_SIGNED_IN)))
            return
        }
        val code = normalizeCode(rawCode)
        if (!isValidCode(code)) {
            onResult(Result.failure(RoomException(RoomError.NOT_FOUND)))
            return
        }
        val name = currentName()
        val ref = db.collection(COLLECTION).document(code)

        db.runTransaction { tx ->
            val snap = tx.get(ref)
            if (!snap.exists()) throw RoomException(RoomError.NOT_FOUND)

            val status = snap.getString("status")
            val ids = idsOf(snap)

            if (uid in ids) {
                // Anggota lama boleh masuk lagi, kecuali room sudah dibatalkan
                if (status == RoomStatus.CANCELLED.name) throw RoomException(RoomError.NOT_JOINABLE)
            } else {
                if (status != RoomStatus.WAITING.name) throw RoomException(RoomError.NOT_JOINABLE)
                // Batas keras 20 pemain, juga untuk room lama/kapasitas yang tidak wajar
                if (ids.size >= minOf(maxPlayersOf(snap), MAX_MEMBERS)) throw RoomException(RoomError.FULL)
                tx.update(
                    ref,
                    "memberIds", FieldValue.arrayUnion(uid),
                    "memberNames.$uid", name
                )
            }
            code
        }.addOnSuccessListener { onResult(Result.success(code)) }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    /** Keluar dari room selagi WAITING (Host tidak keluar, Host membatalkan room). */
    fun leaveRoom(code: String, onResult: (Result<Unit>) -> Unit) {
        val uid = currentUid()
        if (uid == null) {
            onResult(Result.failure(RoomException(RoomError.NOT_SIGNED_IN)))
            return
        }
        db.collection(COLLECTION).document(code)
            .update(
                "memberIds", FieldValue.arrayRemove(uid),
                "memberNames.$uid", FieldValue.delete()
            )
            .addOnSuccessListener { onResult(Result.success(Unit)) }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    // ------------------------------------------------------------------
    // Host: mulai, batalkan, akhiri
    // ------------------------------------------------------------------

    /**
     * Mulai permainan (hanya Host). Memeriksa ulang semua syarat di dalam transaksi:
     * room WAITING, Host masih anggota, jumlah anggota tidak melebihi batas room,
     * ukuran grid valid (9/12/15, atau papan lama 1/4/9), durasi valid, dan mode valid.
     * Waktu mulai memakai timestamp server. Main sendiri (1 anggota) diperbolehkan.
     */
    fun startGame(code: String, onResult: (Result<Unit>) -> Unit) {
        val uid = currentUid()
        if (uid == null) {
            onResult(Result.failure(RoomException(RoomError.NOT_SIGNED_IN)))
            return
        }
        val ref = db.collection(COLLECTION).document(code)

        db.runTransaction { tx ->
            val snap = tx.get(ref)
            if (!snap.exists()) throw RoomException(RoomError.NOT_FOUND)
            if (snap.getString("hostUid") != uid) throw RoomException(RoomError.PERMISSION)
            if (snap.getString("status") != RoomStatus.WAITING.name) {
                throw RoomException(RoomError.NOT_JOINABLE)
            }

            val ids = idsOf(snap)
            val max = maxPlayersOf(snap)
            val minutes = (snap.getLong("durationMinutes") ?: DEFAULT_DURATION.toLong()).toInt()
            val mode = runCatching { RoomMode.valueOf(snap.getString("mode").orEmpty()) }.getOrNull()

            val size = tilesOf(snap).size
            val valid = mode != null &&
                isSupportedSize(size) &&
                minutes in DURATION_OPTIONS &&
                max in 1..MAX_MEMBERS &&
                uid in ids &&
                ids.size <= max
            if (!valid) throw RoomException(RoomError.INVALID)

            tx.update(
                ref,
                "status", RoomStatus.ACTIVE.name,
                "startedAt", FieldValue.serverTimestamp()
            )
            code
        }.addOnSuccessListener { onResult(Result.success(Unit)) }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    /** Batalkan room (hanya Host). */
    fun cancelRoom(code: String, onResult: (Result<Unit>) -> Unit) {
        db.collection(COLLECTION).document(code)
            .update("status", RoomStatus.CANCELLED.name)
            .addOnSuccessListener { onResult(Result.success(Unit)) }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    /**
     * Akhiri permainan: status menjadi COMPLETED. Aturan server: Host kapan saja,
     * pemain lain hanya setelah waktu habis. Foto dan entry yang sudah tersimpan tidak disentuh.
     */
    fun finishGame(code: String, onResult: (Result<Unit>) -> Unit) {
        db.collection(COLLECTION).document(code)
            .update(
                "status", RoomStatus.COMPLETED.name,
                "finishedAt", FieldValue.serverTimestamp()
            )
            .addOnSuccessListener { onResult(Result.success(Unit)) }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    // ------------------------------------------------------------------
    // Kirim kotak yang selesai (foto + catatan penyelesaian)
    // ------------------------------------------------------------------

    /**
     * Simpan satu kotak yang selesai beserta foto terkompresinya, secara atomik.
     * Di dalam transaksi: room harus ACTIVE dan pengirim anggota; di Team Mode kotak yang
     * sudah terisi ditolak (TILE_TAKEN); warna kotak diambil dari konfigurasi room, bukan
     * dari klien. Hasil: id entry. Aturan server menjaga ulang waktu dan hak akses.
     */
    fun submitEntry(
        code: String,
        tileIndex: Int,
        photo: ByteArray,
        onResult: (Result<String>) -> Unit
    ) {
        val uid = currentUid()
        if (uid == null) {
            onResult(Result.failure(RoomException(RoomError.NOT_SIGNED_IN)))
            return
        }
        if (photo.isEmpty() || photo.size > MAX_PHOTO_BYTES) {
            onResult(Result.failure(RoomException(RoomError.PHOTO_INVALID)))
            return
        }
        val name = currentName()
        val roomRef = db.collection(COLLECTION).document(code)

        db.runTransaction { tx ->
            val room = tx.get(roomRef)
            if (!room.exists()) throw RoomException(RoomError.NOT_FOUND)
            if (room.getString("status") != RoomStatus.ACTIVE.name) {
                throw RoomException(RoomError.NOT_ACTIVE)
            }
            if (uid !in idsOf(room)) throw RoomException(RoomError.PERMISSION)

            val tiles = tilesOf(room)
            if (tileIndex !in tiles.indices) throw RoomException(RoomError.INVALID)
            val mode = runCatching { RoomMode.valueOf(room.getString("mode").orEmpty()) }
                .getOrNull() ?: throw RoomException(RoomError.INVALID)

            val entryId = entryIdFor(mode, uid, tileIndex)
            val entryRef = roomRef.collection("entries").document(entryId)
            val photoRef = roomRef.collection("photos").document(entryId)

            val existing = tx.get(entryRef)
            if (existing.exists()) {
                // Kotak milik kita sendiri (pengiriman ulang): anggap sudah berhasil, jangan timpa
                if (existing.getString("uid") == uid) return@runTransaction entryId
                throw RoomException(RoomError.TILE_TAKEN)
            }

            tx.set(
                entryRef,
                hashMapOf<String, Any>(
                    "uid" to uid,
                    "name" to name,
                    "tileIndex" to tileIndex,
                    "colorKey" to tiles[tileIndex],
                    "takenAt" to FieldValue.serverTimestamp()
                )
            )
            tx.set(
                photoRef,
                hashMapOf<String, Any>(
                    "uid" to uid,
                    "data" to Blob.fromBytes(photo),
                    "createdAt" to FieldValue.serverTimestamp()
                )
            )
            entryId
        }.addOnSuccessListener { entryId -> onResult(Result.success(entryId)) }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    // ------------------------------------------------------------------
    // Retake dan unduh foto
    // ------------------------------------------------------------------

    /**
     * Ganti foto kotak yang sudah terkirim (retake). Hanya pemilik kotak yang boleh, hanya saat
     * room ACTIVE, dan hanya mengubah dokumen foto kotak itu: kotak dan foto pemain lain tidak
     * tersentuh. Jika gagal, transaksi dibatalkan dan foto lama tetap ada di server.
     */
    fun replaceEntry(
        code: String,
        tileIndex: Int,
        photo: ByteArray,
        onResult: (Result<String>) -> Unit
    ) {
        val uid = currentUid()
        if (uid == null) {
            onResult(Result.failure(RoomException(RoomError.NOT_SIGNED_IN)))
            return
        }
        if (photo.isEmpty() || photo.size > MAX_PHOTO_BYTES) {
            onResult(Result.failure(RoomException(RoomError.PHOTO_INVALID)))
            return
        }
        val roomRef = db.collection(COLLECTION).document(code)

        db.runTransaction { tx ->
            val room = tx.get(roomRef)
            if (!room.exists()) throw RoomException(RoomError.NOT_FOUND)
            if (room.getString("status") != RoomStatus.ACTIVE.name) {
                throw RoomException(RoomError.NOT_ACTIVE)
            }
            if (uid !in idsOf(room)) throw RoomException(RoomError.PERMISSION)
            if (tileIndex !in tilesOf(room).indices) throw RoomException(RoomError.INVALID)
            val mode = runCatching { RoomMode.valueOf(room.getString("mode").orEmpty()) }
                .getOrNull() ?: throw RoomException(RoomError.INVALID)

            val entryId = entryIdFor(mode, uid, tileIndex)
            val entryRef = roomRef.collection("entries").document(entryId)
            val photoRef = roomRef.collection("photos").document(entryId)

            val entry = tx.get(entryRef)
            if (!entry.exists()) throw RoomException(RoomError.NOT_FOUND)
            if (entry.getString("uid") != uid) throw RoomException(RoomError.PERMISSION)

            tx.update(entryRef, "updatedAt", FieldValue.serverTimestamp())
            tx.update(
                photoRef,
                "data", Blob.fromBytes(photo),
                "updatedAt", FieldValue.serverTimestamp()
            )
            entryId
        }.addOnSuccessListener { entryId -> onResult(Result.success(entryId)) }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    /** Unduh foto sebuah kotak (milik pemain lain atau perangkat lain) untuk Preview grid. */
    fun fetchPhoto(code: String, entryId: String, onResult: (Result<ByteArray>) -> Unit) {
        db.collection(COLLECTION).document(code).collection("photos").document(entryId)
            .get()
            .addOnSuccessListener { snap ->
                val bytes = snap.getBlob("data")?.toBytes()
                if (bytes == null || bytes.isEmpty()) {
                    onResult(Result.failure(RoomException(RoomError.NOT_FOUND)))
                } else {
                    onResult(Result.success(bytes))
                }
            }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    // ------------------------------------------------------------------
    // Realtime
    // ------------------------------------------------------------------

    private fun parseRoom(snap: DocumentSnapshot): Room? {
        val status = runCatching { RoomStatus.valueOf(snap.getString("status").orEmpty()) }
            .getOrNull() ?: return null
        val mode = runCatching { RoomMode.valueOf(snap.getString("mode").orEmpty()) }
            .getOrNull() ?: return null

        val tiles = tilesOf(snap)
        if (!isSupportedSize(tiles.size)) return null

        val names = (snap.get("memberNames") as? Map<*, *>).orEmpty()
        val members = idsOf(snap).map { id -> RoomMember(id, names[id] as? String ?: "Pemain") }

        val startedAt = snap.getTimestamp(
            "startedAt",
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        )?.toDate()?.time

        return Room(
            code = snap.id,
            hostUid = snap.getString("hostUid").orEmpty(),
            status = status,
            mode = mode,
            tiles = tiles,
            durationMinutes = snap.getLong("durationMinutes")?.toInt() ?: DEFAULT_DURATION,
            maxPlayers = maxPlayersOf(snap),
            members = members,
            startedAtMillis = startedAt,
            // [Dashboard Hunt]
            finishedAtMillis = snap.getTimestamp(
                "finishedAt",
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )?.toDate()?.time,
            createdAtMillis = snap.getTimestamp(
                "createdAt",
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )?.toDate()?.time
        )
    }

    /**
     * Dengarkan perubahan room secara realtime. onRoom(null) = room tidak ada / tidak valid.
     * Panggil remove() pada hasilnya saat layar berhenti.
     */
    fun listen(
        code: String,
        onRoom: (Room?) -> Unit,
        onError: (RoomException) -> Unit
    ): ListenerRegistration =
        db.collection(COLLECTION).document(code).addSnapshotListener { snap, error ->
            if (error != null) {
                onError(mapError(error))
                return@addSnapshotListener
            }
            if (snap == null || !snap.exists()) {
                onRoom(null)
                return@addSnapshotListener
            }
            onRoom(parseRoom(snap))
        }

    /** Dengarkan kotak-kotak yang selesai (progres semua pemain) secara realtime. */
    fun listenEntries(
        code: String,
        onEntries: (List<Entry>) -> Unit,
        onError: (RoomException) -> Unit
    ): ListenerRegistration =
        db.collection(COLLECTION).document(code).collection("entries")
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    onError(mapError(error))
                    return@addSnapshotListener
                }
                val list = snap?.documents?.mapNotNull { d ->
                    val tile = d.getLong("tileIndex")?.toInt() ?: return@mapNotNull null
                    val stamp = d.getTimestamp(
                        "updatedAt",
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ) ?: d.getTimestamp(
                        "takenAt",
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                    Entry(
                        id = d.id,
                        uid = d.getString("uid").orEmpty(),
                        name = d.getString("name").orEmpty(),
                        tileIndex = tile,
                        colorKey = d.getString("colorKey").orEmpty(),
                        version = stamp?.toDate()?.time ?: 0L
                    )
                }.orEmpty()
                onEntries(list)
            }

    // ------------------------------------------------------------------
    // [Dashboard Hunt] Daftar room milik pengguna + entry room yang selesai
    // ------------------------------------------------------------------

    /**
     * Dengarkan semua room tempat pengguna menjadi anggota (untuk dashboard halaman Hunt).
     * Room yang dibatalkan atau berformat tidak dikenal dilewati. Panggil remove() saat layar
     * berhenti. Mengembalikan null (dan memanggil onError) jika belum masuk akun.
     */
    fun listenMyRooms(
        onRooms: (List<Room>) -> Unit,
        onError: (RoomException) -> Unit
    ): ListenerRegistration? {
        val uid = currentUid()
        if (uid == null) {
            onError(RoomException(RoomError.NOT_SIGNED_IN))
            return null
        }
        return db.collection(COLLECTION).whereArrayContains("memberIds", uid)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    onError(mapError(error))
                    return@addSnapshotListener
                }
                onRooms(
                    snap?.documents?.mapNotNull { parseRoom(it) }.orEmpty()
                        .filter { it.status != RoomStatus.CANCELLED }
                )
            }
    }

    /** Dengarkan semua suka di sebuah room (hanya anggota room yang boleh membaca). */
    fun listenLikes(
        code: String,
        onLikes: (List<Like>) -> Unit,
        onError: (RoomException) -> Unit
    ): ListenerRegistration =
        db.collection(COLLECTION).document(code).collection("likes")
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    onError(mapError(error))
                    return@addSnapshotListener
                }
                onLikes(
                    snap?.documents?.mapNotNull { d ->
                        val owner = d.getString("ownerUid") ?: return@mapNotNull null
                        val liker = d.getString("likerUid") ?: return@mapNotNull null
                        Like(owner, liker)
                    }.orEmpty()
                )
            }

    /**
     * Suka / batal suka hasil milik [ownerUid]. Divalidasi dari keanggotaan room di Firestore:
     * pemberi suka dan pemilik hasil harus anggota room, dan tidak boleh menyukai hasil sendiri.
     * Satu dokumen per pasangan (id tetap), jadi menekan berulang tidak menggandakan suka.
     */
    fun setLike(code: String, ownerUid: String, liked: Boolean, onResult: (Result<Unit>) -> Unit) {
        val uid = currentUid()
        if (uid == null) {
            onResult(Result.failure(RoomException(RoomError.NOT_SIGNED_IN)))
            return
        }
        val roomRef = db.collection(COLLECTION).document(code)
        val likeRef = roomRef.collection("likes").document("${ownerUid}_$uid")
        db.runTransaction { tx ->
            val snap = tx.get(roomRef)
            if (!snap.exists()) throw RoomException(RoomError.NOT_FOUND)
            val ids = idsOf(snap)
            if (uid !in ids || ownerUid !in ids || ownerUid == uid) throw RoomException(RoomError.PERMISSION)
            if (liked) {
                tx.set(
                    likeRef,
                    hashMapOf<String, Any>(
                        "ownerUid" to ownerUid,
                        "likerUid" to uid,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )
            } else {
                tx.delete(likeRef)
            }
            true
        }
            .addOnSuccessListener { onResult(Result.success(Unit)) }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    /** Unduh sekali semua kotak yang selesai di sebuah room (untuk room yang sudah COMPLETED). */
    fun fetchEntries(code: String, onResult: (Result<List<Entry>>) -> Unit) {
        db.collection(COLLECTION).document(code).collection("entries")
            .get()
            .addOnSuccessListener { snap ->
                onResult(Result.success(snap.documents.mapNotNull { entryOf(it) }))
            }
            .addOnFailureListener { e -> onResult(Result.failure(mapError(e))) }
    }

    private fun entryOf(d: DocumentSnapshot): Entry? {
        val tile = d.getLong("tileIndex")?.toInt() ?: return null
        val stamp = d.getTimestamp(
            "updatedAt",
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        ) ?: d.getTimestamp(
            "takenAt",
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        )
        return Entry(
            id = d.id,
            uid = d.getString("uid").orEmpty(),
            name = d.getString("name").orEmpty(),
            tileIndex = tile,
            colorKey = d.getString("colorKey").orEmpty(),
            version = stamp?.toDate()?.time ?: 0L
        )
    }
}