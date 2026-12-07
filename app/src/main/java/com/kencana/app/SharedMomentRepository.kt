package com.kencana.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.io.File

/** Momen milik teman yang boleh dilihat akun ini (bukan bagian Collection). */
data class FriendMoment(
    val id: String,
    val ownerId: String,
    val caption: String,
    val audience: String,
    val createdAt: Long
)

/**
 * Momen yang dibagikan ke teman (Firestore):
 *  - sharedMoments/{uid}_{namaFile}        : ownerId, caption, audience, allowedFriendIds, viewerIds, createdAt, updatedAt
 *  - sharedMoments/{id}/photos/main        : { data: Blob } foto terkompres (maks. 400 KB)
 * viewerIds = uid yang BOLEH membaca (all_friends: semua teman accepted; specific_friends: teman yang dipilih).
 * Firestore Rules hanya mengizinkan owner dan uid di viewerIds. "Hanya Saya" tidak punya dokumen cloud sama sekali.
 */
object SharedMomentRepository {

    private const val COLLECTION = "sharedMoments"
    private const val PHOTOS = "photos"
    private const val PHOTO_ID = "main"
    private const val MAX_CAPTION = 300

    private val db get() = FirebaseFirestore.getInstance()
    private val main = Handler(Looper.getMainLooper())
    private val thumbs = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 16).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private fun me(): String? = FirebaseAuth.getInstance().currentUser?.uid

    fun cloudId(photo: File): String? = me()?.let { "${it}_${photo.nameWithoutExtension}" }

    /**
     * Terapkan audiens untuk satu momen milik sendiri.
     *  - only_me: hapus salinan cloud (jika ada); hasil sukses = "" (tidak ada cloudId).
     *  - all_friends / specific_friends: kirim foto + data (atau, jika sudah pernah dibagikan, perbarui audiens saja).
     * Hasil sukses = cloudId momen. Hanya teman berstatus accepted yang bisa menjadi viewer.
     */
    fun syncAudience(
        photo: File,
        caption: String,
        audience: String,
        allowed: List<String>,
        createdAt: Long,
        alreadyShared: Boolean,
        onResult: (Result<String>) -> Unit
    ) {
        val uid = me()
        val id = cloudId(photo)
        if (uid == null || id == null) {
            onResult(Result.failure(IllegalStateException("not signed in")))
            return
        }
        if (audience == ComposerActivity.AUDIENCE_ONLY_ME) {
            if (alreadyShared) remove(id)
            onResult(Result.success(""))
            return
        }

        FriendRepository.fetchAcceptedUids { r ->
            if (r.isFailure) {
                onResult(Result.failure(r.exceptionOrNull() ?: Exception("friends failed")))
                return@fetchAcceptedUids
            }
            val accepted = r.getOrThrow()
            val specific = audience == ComposerActivity.AUDIENCE_SPECIFIC
            val viewers = if (specific) allowed.filter { it in accepted }.distinct() else accepted
            if (specific && viewers.isEmpty()) {
                onResult(Result.failure(IllegalArgumentException("no friends selected")))
                return@fetchAcceptedUids
            }
            val audienceFields = mapOf(
                "audience" to audience,
                "allowedFriendIds" to (if (specific) viewers else emptyList<String>()),
                "viewerIds" to viewers,
                "updatedAt" to System.currentTimeMillis()
            )
            val ref = db.collection(COLLECTION).document(id)

            fun publish() {
                Thread {
                    val bytes = PhotoCodec.compress(photo.absolutePath)
                    if (bytes == null) {
                        main.post { onResult(Result.failure(IllegalStateException("photo"))) }
                        return@Thread
                    }
                    val data = audienceFields + mapOf(
                        "ownerId" to uid,
                        "caption" to caption.take(MAX_CAPTION),
                        "createdAt" to createdAt
                    )
                    // Transaksi: gagal cepat jika offline (tidak menggantung di antrean tulis)
                    db.runTransaction { tx ->
                        tx.set(ref, data)
                        tx.set(ref.collection(PHOTOS).document(PHOTO_ID), mapOf("data" to Blob.fromBytes(bytes)))
                        true
                    }.addOnCompleteListener { t ->
                        if (t.isSuccessful) onResult(Result.success(id))
                        else onResult(Result.failure(t.exception ?: Exception("publish failed")))
                    }
                }.start()
            }

            if (alreadyShared) {
                db.runTransaction { tx ->
                    tx.update(ref, audienceFields)
                    true
                }.addOnCompleteListener { t ->
                    if (t.isSuccessful) onResult(Result.success(id)) else publish()
                }
            } else {
                publish()
            }
        }
    }

    /** Hapus salinan cloud. Ditulis lewat batch sehingga tetap terkirim saat koneksi kembali. */
    fun remove(id: String) {
        val ref = db.collection(COLLECTION).document(id)
        val batch = db.batch()
        batch.delete(ref.collection(PHOTOS).document(PHOTO_ID))
        batch.delete(ref)
        batch.commit()
    }

    /** Samakan caption salinan cloud (best effort). */
    fun updateCaption(id: String, caption: String) {
        db.collection(COLLECTION).document(id)
            .update(mapOf("caption" to caption.take(MAX_CAPTION), "updatedAt" to System.currentTimeMillis()))
    }

    /**
     * Owner: samakan viewerIds momen "Semua Teman" dengan daftar teman accepted terbaru
     * (teman baru ikut bisa melihat). Dipanggil hanya dengan data yang sudah dikonfirmasi server.
     */
    fun reconcile(accepted: Set<String>) {
        val uid = me() ?: return
        db.collection(COLLECTION)
            .whereEqualTo("ownerId", uid)
            .whereEqualTo("audience", ComposerActivity.AUDIENCE_ALL)
            .get()
            .addOnSuccessListener { snap ->
                snap.documents.forEach { d ->
                    val current = (d.get("viewerIds") as? List<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
                    if (current != accepted) {
                        d.reference.update(
                            mapOf("viewerIds" to accepted.toList(), "updatedAt" to System.currentTimeMillis())
                        )
                    }
                }
            }
    }

    // ------------------------------------------------------------------
    // Membaca momen teman
    // ------------------------------------------------------------------

    /** Dengarkan momen yang boleh dilihat akun ini (realtime; terbaru lebih dulu). */
    fun listenFriendMoments(
        onChange: (List<FriendMoment>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration? {
        val uid = me() ?: return null
        return db.collection(COLLECTION).whereArrayContains("viewerIds", uid)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }
                onChange(
                    snap?.documents?.mapNotNull { d ->
                        FriendMoment(
                            id = d.id,
                            ownerId = d.getString("ownerId") ?: return@mapNotNull null,
                            caption = d.getString("caption").orEmpty(),
                            audience = d.getString("audience").orEmpty(),
                            createdAt = d.getLong("createdAt") ?: 0L
                        )
                    }.orEmpty().sortedByDescending { it.createdAt }
                )
            }
    }

    /** Muat satu momen (ditolak Firestore jika akun ini tidak punya akses atau momen sudah dihapus). */
    fun fetchMoment(id: String, onResult: (Result<FriendMoment>) -> Unit) {
        db.collection(COLLECTION).document(id).get().addOnCompleteListener { t ->
            val d = if (t.isSuccessful) t.result else null
            if (d == null || !d.exists()) {
                onResult(Result.failure(t.exception ?: Exception("not found")))
                return@addOnCompleteListener
            }
            val owner = d.getString("ownerId")
            if (owner == null) {
                onResult(Result.failure(Exception("invalid")))
                return@addOnCompleteListener
            }
            onResult(
                Result.success(
                    FriendMoment(
                        id = d.id,
                        ownerId = owner,
                        caption = d.getString("caption").orEmpty(),
                        audience = d.getString("audience").orEmpty(),
                        createdAt = d.getLong("createdAt") ?: 0L
                    )
                )
            )
        }
    }

    fun fetchPhoto(id: String, onResult: (Result<ByteArray>) -> Unit) {
        db.collection(COLLECTION).document(id).collection(PHOTOS).document(PHOTO_ID).get()
            .addOnCompleteListener { t ->
                val bytes = if (t.isSuccessful) t.result?.getBlob("data")?.toBytes() else null
                if (bytes != null) onResult(Result.success(bytes))
                else onResult(Result.failure(t.exception ?: Exception("no photo")))
            }
    }

    /** Foto kecil untuk strip Recent Friend Moments (di-cache di memori). */
    fun loadThumb(id: String, maxSide: Int, onResult: (Bitmap?) -> Unit) {
        val key = "$id@$maxSide"
        thumbs.get(key)?.let {
            onResult(it)
            return
        }
        fetchPhoto(id) { r ->
            val bytes = r.getOrNull()
            if (bytes == null) {
                onResult(null)
                return@fetchPhoto
            }
            Thread {
                val bmp = decode(bytes, maxSide)
                if (bmp != null) thumbs.put(key, bmp)
                main.post { onResult(bmp) }
            }.start()
        }
    }

    fun decode(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide && bounds.outHeight / (sample * 2) >= maxSide) {
            sample *= 2
        }
        return BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }
}