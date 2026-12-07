package com.kencana.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** Hasil mengirim satu foto kotak ke room. */
sealed class SyncResult {
    /** Foto diterima di kotak [cell] (bisa berbeda dari kotak awal pada Shared Grid). */
    data class Sent(val cell: Int, val moved: Boolean) : SyncResult()

    /** Foto tetap tersimpan di perangkat dan akan dicoba lagi (jaringan, dll). */
    data class Pending(val error: RoomError) : SyncResult()

    /** Permainan sudah berakhir: foto tetap tersimpan di perangkat, tidak dikirim. */
    object Ended : SyncResult()

    /** Shared Grid penuh: foto disimpan sebagai cadangan, tidak masuk grid. */
    object NoFreeCell : SyncResult()
}

/**
 * Mengirim foto grid ke Firestore. Foto selalu disimpan lokal lebih dulu (FriendsGridStore),
 * jadi kegagalan kirim tidak pernah menghilangkan foto. Pada Shared Grid, jika dua pemain
 * mengisi kotak yang sama, transaksi Firestore hanya memenangkan satu; foto yang kalah
 * otomatis dipindah ke kotak kosong berikutnya lalu dikirim ulang.
 */
object FriendsGridSync {

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    // Foto yang sedang dikirim: "kode#kotak#namaFile", agar tidak terkirim ganda
    private val inFlight = mutableSetOf<String>()

    /** Entry terbaru tiap room (diisi listener di layar yang aktif), untuk mencari kotak kosong. */
    private val latestEntries = mutableMapOf<String, List<Entry>>()

    fun updateEntries(code: String, entries: List<Entry>) {
        latestEntries[code] = entries
    }

    /** Kotak yang sudah terisi di server, menurut mode room. */
    fun remoteFilled(room: Room, entries: List<Entry>, myUid: String): Set<Int> =
        entries.filter { room.mode == RoomMode.TEAM || it.uid == myUid }
            .map { it.tileIndex }
            .toSet()

    /**
     * Kirim foto kotak [cell]. [onDone] dipanggil di main thread; boleh null.
     * Aman dipanggil berulang: kotak yang sudah terkirim atau sedang dikirim diabaikan.
     */
    fun upload(
        context: Context,
        room: Room,
        myUid: String,
        cell: Int,
        attempt: Int = 0,
        onDone: ((SyncResult) -> Unit)? = null
    ) {
        val app = context.applicationContext
        val code = room.code
        val grid = FriendsGridStore.load(app, code, room.size, room.mode.name)
        val name = grid.cells.getOrNull(cell)?.takeIf { it.isNotEmpty() }
        if (name == null || grid.uploaded[cell]) return
        val file = FriendsGridStore.file(app, code, name)
        if (!file.exists()) return

        val key = "$code#$cell#$name"
        if (!inFlight.add(key)) return

        io.execute {
            val bytes = PhotoCodec.compress(file.absolutePath)
            main.post {
                if (bytes == null) {
                    inFlight.remove(key)
                    onDone?.invoke(SyncResult.Pending(RoomError.PHOTO_INVALID))
                    return@post
                }
                RoomRepository.submitEntry(code, cell, bytes) { result ->
                    inFlight.remove(key)
                    result.onSuccess {
                        val fresh = FriendsGridStore.load(app, code, room.size, room.mode.name)
                        FriendsGridStore.markUploaded(app, code, fresh, cell, name)
                        onDone?.invoke(SyncResult.Sent(cell, false))
                    }.onFailure { e ->
                        handleFailure(app, room, myUid, cell, name, attempt, e, onDone)
                    }
                }
            }
        }
    }

    private fun handleFailure(
        app: Context,
        room: Room,
        myUid: String,
        cell: Int,
        name: String,
        attempt: Int,
        error: Throwable,
        onDone: ((SyncResult) -> Unit)?
    ) {
        val code = room.code
        val kind = runCatching { (error as? RoomException)?.error }.getOrNull()
            ?: RoomError.UNKNOWN

        when {
            kind == RoomError.NOT_ACTIVE -> onDone?.invoke(SyncResult.Ended)

            kind == RoomError.TILE_TAKEN && room.mode == RoomMode.TEAM && attempt < room.size -> {
                // Kotak sudah diisi pemain lain: pindahkan foto ke kotak kosong berikutnya
                val grid = FriendsGridStore.load(app, code, room.size, room.mode.name)
                val taken = (latestEntries[code].orEmpty().map { it.tileIndex } + cell).toSet()
                val target = (1..room.size)
                    .map { (cell + it) % room.size }
                    .firstOrNull { !grid.hasPhoto(it) && it !in taken }
                if (target == null) {
                    FriendsGridStore.releaseCell(app, code, grid, cell)
                    onDone?.invoke(SyncResult.NoFreeCell)
                } else {
                    val moved = FriendsGridStore.moveCell(app, code, grid, cell, target)
                    if (moved == null) {
                        onDone?.invoke(SyncResult.Pending(kind))
                    } else {
                        upload(app, room, myUid, target, attempt + 1) { r ->
                            onDone?.invoke(if (r is SyncResult.Sent) SyncResult.Sent(r.cell, true) else r)
                        }
                    }
                }
            }

            else -> onDone?.invoke(SyncResult.Pending(kind))
        }
    }

    /** Coba kirim ulang semua foto yang masih antre (misalnya setelah koneksi kembali). */
    fun retryPending(context: Context, room: Room, myUid: String) {
        if (room.status != RoomStatus.ACTIVE) return
        val grid = FriendsGridStore.load(context.applicationContext, room.code, room.size, room.mode.name)
        for (i in 0 until grid.size) {
            if (grid.hasPhoto(i) && !grid.uploaded[i]) upload(context, room, myUid, i)
        }
    }

    /**
     * Retake: kirim foto baru [photo] untuk kotak yang sudah terkirim. Foto lama baru diganti
     * (lokal dan di server) jika pengiriman BERHASIL; jika gagal, foto lama tidak berubah dan
     * file baru dihapus. Hanya menyentuh kotak [cell], tidak ada foto pemain lain yang berubah.
     */
    fun replace(
        context: Context,
        room: Room,
        cell: Int,
        photo: java.io.File,
        onDone: (Result<Unit>) -> Unit
    ) {
        val app = context.applicationContext
        io.execute {
            val bytes = PhotoCodec.compress(photo.absolutePath)
            main.post {
                if (bytes == null) {
                    photo.delete()
                    onDone(Result.failure(RoomException(RoomError.PHOTO_INVALID)))
                    return@post
                }
                RoomRepository.replaceEntry(room.code, cell, bytes) { result ->
                    result.onSuccess {
                        val grid = FriendsGridStore.load(app, room.code, room.size, room.mode.name)
                        // Jika penulisan lokal gagal, file lama tetap dipakai dan file baru tidak dihapus
                        FriendsGridStore.replaceCell(app, room.code, grid, cell, photo)
                        onDone(Result.success(Unit))
                    }.onFailure { e ->
                        photo.delete()
                        onDone(Result.failure(e))
                    }
                }
            }
        }
    }
}