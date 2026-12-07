package com.kencana.app

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Source

enum class FriendStatus { PENDING, ACCEPTED, REJECTED }

/** Hubungan kita dengan satu user, dibaca dari data Firestore (bukan dari UI). */
enum class Relation { NONE, REQUEST_SENT, REQUEST_RECEIVED, FRIENDS }

data class Friendship(
    val id: String,
    val user1: String,
    val user2: String,
    val requesterId: String,
    val status: FriendStatus
) {
    fun other(me: String): String = if (user1 == me) user2 else user1
}

/**
 * Sistem pertemanan dua arah: satu dokumen friendships/{uidKecil_uidBesar} per hubungan.
 * Status: pending -> accepted / rejected. Hanya status "accepted" yang dihitung sebagai teman.
 * Anggota room Friends Hunt TIDAK otomatis menjadi teman.
 */
object FriendRepository {

    private const val COLLECTION = "friendships"
    private val db get() = FirebaseFirestore.getInstance()

    private fun me(): String? = FirebaseAuth.getInstance().currentUser?.uid

    /** Dengarkan semua friendship yang melibatkan akun ini (realtime). */
    fun listen(
        onChange: (List<Friendship>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration? {
        val uid = me() ?: return null
        return db.collection(COLLECTION).whereArrayContains("participants", uid)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }
                onChange(snap?.documents?.mapNotNull { parse(it) }.orEmpty())
            }
    }

    /** Ambil UID semua teman berstatus accepted langsung dari server Firestore. */
    fun fetchAcceptedUids(onResult: (Result<List<String>>) -> Unit) {
        val uid = me()
        if (uid == null) {
            onResult(Result.failure(IllegalStateException("not signed in")))
            return
        }
        db.collection(COLLECTION).whereArrayContains("participants", uid)
            .get(Source.SERVER)
            .addOnCompleteListener { task ->
                if (!task.isSuccessful) {
                    onResult(Result.failure(task.exception ?: Exception("friends failed")))
                    return@addOnCompleteListener
                }
                val accepted = task.result?.documents?.mapNotNull { parse(it) }
                    ?.filter { it.status == FriendStatus.ACCEPTED }
                    ?.map { it.other(uid) }
                    ?.distinct()
                    .orEmpty()
                onResult(Result.success(accepted))
            }
    }

    /** Dengarkan daftar UID teman accepted yang sudah dikonfirmasi server Firestore. */
    fun listenAcceptedFromServer(onAccepted: (Set<String>) -> Unit): ListenerRegistration? {
        val uid = me() ?: return null
        return db.collection(COLLECTION).whereArrayContains("participants", uid)
            .addSnapshotListener { snap, error ->
                if (error != null || snap == null || snap.metadata.isFromCache) return@addSnapshotListener
                val accepted = snap.documents.mapNotNull { parse(it) }
                    .filter { it.status == FriendStatus.ACCEPTED }
                    .map { it.other(uid) }
                    .toSet()
                onAccepted(accepted)
            }
    }

    private fun parse(d: DocumentSnapshot): Friendship? {
        val status = when (d.getString("status")) {
            "pending" -> FriendStatus.PENDING
            "accepted" -> FriendStatus.ACCEPTED
            "rejected" -> FriendStatus.REJECTED
            else -> return null
        }
        return Friendship(
            id = d.id,
            user1 = d.getString("user1") ?: return null,
            user2 = d.getString("user2") ?: return null,
            requesterId = d.getString("requesterId").orEmpty(),
            status = status
        )
    }

    fun relation(list: List<Friendship>, me: String, other: String): Relation {
        val f = list.firstOrNull { it.user1 == other || it.user2 == other } ?: return Relation.NONE
        return when (f.status) {
            FriendStatus.ACCEPTED -> Relation.FRIENDS
            FriendStatus.PENDING ->
                if (f.requesterId == me) Relation.REQUEST_SENT else Relation.REQUEST_RECEIVED
            FriendStatus.REJECTED -> Relation.NONE
        }
    }

    /** Kirim permintaan teman. Jika sebelumnya ditolak, permintaan dikirim ulang. */
    fun send(other: String, onResult: (Result<Unit>) -> Unit) {
        val uid = me()
        if (uid == null || uid == other) {
            onResult(Result.failure(IllegalStateException("invalid")))
            return
        }
        val (a, b) = listOf(uid, other).sorted()
        val ref = db.collection(COLLECTION).document("${a}_$b")
        db.runTransaction { tx ->
            val snap = tx.get(ref)
            if (!snap.exists()) {
                tx.set(
                    ref,
                    mapOf(
                        "user1" to a,
                        "user2" to b,
                        "participants" to listOf(a, b),
                        "requesterId" to uid,
                        "status" to "pending",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            } else if (snap.getString("status") == "rejected") {
                tx.update(
                    ref,
                    mapOf(
                        "status" to "pending",
                        "requesterId" to uid,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            true
        }.addOnCompleteListener { task ->
            if (task.isSuccessful) onResult(Result.success(Unit))
            else onResult(Result.failure(task.exception ?: Exception("send failed")))
        }
    }

    /** Terima atau tolak permintaan yang ditujukan kepada kita. */
    fun respond(other: String, accept: Boolean, onResult: (Result<Unit>) -> Unit) {
        val uid = me()
        if (uid == null) {
            onResult(Result.failure(IllegalStateException("not signed in")))
            return
        }
        val (a, b) = listOf(uid, other).sorted()
        db.collection(COLLECTION).document("${a}_$b")
            .update(
                mapOf(
                    "status" to if (accept) "accepted" else "rejected",
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            .addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    if (accept) {
                        fetchAcceptedUids { r ->
                            r.getOrNull()?.let { SharedMomentRepository.reconcile(it.toSet()) }
                        }
                    }
                    onResult(Result.success(Unit))
                } else {
                    onResult(Result.failure(task.exception ?: Exception("respond failed")))
                }
            }
    }

    /** Hapus pertemanan (dokumen friendships dihapus untuk kedua pihak). */
    fun remove(other: String, onResult: (Result<Unit>) -> Unit) {
        val uid = me()
        if (uid == null || uid == other) {
            onResult(Result.failure(IllegalStateException("invalid")))
            return
        }
        val (a, b) = listOf(uid, other).sorted()
        db.collection(COLLECTION).document("${a}_$b")
            .delete()
            .addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    fetchAcceptedUids { r ->
                        r.getOrNull()?.let { SharedMomentRepository.reconcile(it.toSet()) }
                    }
                    onResult(Result.success(Unit))
                } else {
                    onResult(Result.failure(task.exception ?: Exception("remove failed")))
                }
            }
    }
}