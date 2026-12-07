package com.kencana.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.File

/**
 * Menghapus akun secara menyeluruh:
 * 1. Re-autentikasi dengan kata sandi (wajib Firebase agar tidak gagal RECENT_LOGIN).
 * 2. Hapus backup momen, profil & username, sharedMoments, friendships, dan keluarkan uid dari rooms.
 * 3. Hapus file lokal perangkat (moments, friends_grid, foto profil, dan prefs riwayat).
 * 4. Hapus akun Firebase Auth lalu signOut.
 */
object AccountDeletion {

    private val main = Handler(Looper.getMainLooper())

    fun execute(context: Context, password: String, onResult: (Result<Unit>) -> Unit) {
        val auth = FirebaseAuth.getInstance()
        val user = auth.currentUser
        val email = user?.email
        if (user == null || email.isNullOrBlank()) {
            main.post { onResult(Result.failure(IllegalStateException("no_user"))) }
            return
        }

        val appContext = context.applicationContext
        val uid = user.uid

        Thread {
            try {
                Tasks.await(user.reauthenticate(EmailAuthProvider.getCredential(email, password)))
                cleanupFirestore(uid)
                cleanupLocal(appContext, uid)
                Tasks.await(user.delete())
                auth.signOut()
                main.post { onResult(Result.success(Unit)) }
            } catch (e: Exception) {
                main.post { onResult(Result.failure(unwrap(e))) }
            }
        }.start()
    }

    private fun cleanupFirestore(uid: String) {
        val db = FirebaseFirestore.getInstance()

        // 1. Backup momen pribadi (users/{uid}/moments/*/photos/*)
        val userRef = db.collection("users").document(uid)
        val moments = Tasks.await(userRef.collection("moments").get())
        for (doc in moments.documents) {
            val photos = Tasks.await(doc.reference.collection("photos").get())
            for (photo in photos.documents) {
                Tasks.await(photo.reference.delete())
            }
            Tasks.await(doc.reference.delete())
        }

        // 2. Klaim username & dokumen profil users/{uid}
        val userSnap = Tasks.await(userRef.get())
        val username = userSnap.getString("username").orEmpty().trim()
        if (username.isNotEmpty()) {
            Tasks.await(db.collection("usernames").document(username).delete())
        }
        if (userSnap.exists()) {
            Tasks.await(userRef.delete())
        }

        // 3. Momen yang dibagikan ke teman (hapus subkoleksi photos dulu baru dokumen induknya)
        val shared = Tasks.await(
            db.collection("sharedMoments").whereEqualTo("ownerId", uid).get()
        )
        for (doc in shared.documents) {
            val photos = Tasks.await(doc.reference.collection("photos").get())
            for (photo in photos.documents) {
                Tasks.await(photo.reference.delete())
            }
            Tasks.await(doc.reference.delete())
        }

        // 4. Relasi pertemanan (membutuhkan allow delete di firestore.rules)
        val friendships = Tasks.await(
            db.collection("friendships").whereArrayContains("participants", uid).get()
        )
        for (doc in friendships.documents) {
            Tasks.await(doc.reference.delete())
        }

        // 5. Keluarkan akun dari room Friends Hunt (agar riwayat pemain lain tetap aman)
        val rooms = Tasks.await(
            db.collection("rooms").whereArrayContains("memberIds", uid).get()
        )
        for (doc in rooms.documents) {
            val updates = hashMapOf<String, Any>(
                "memberIds" to FieldValue.arrayRemove(uid)
            )
            if (doc.getString("hostUid") == uid && doc.getString("status") == RoomStatus.WAITING.name) {
                updates["status"] = RoomStatus.CANCELLED.name
            }
            Tasks.await(doc.reference.update(updates))
        }
    }

    private fun cleanupLocal(context: Context, uid: String) {
        File(File(context.filesDir, "moments"), uid).deleteRecursively()
        File(File(context.filesDir, "friends_grid"), uid).deleteRecursively()
        File(File(context.filesDir, "profile"), "$uid.jpg").delete()
        context.getSharedPreferences("hunt_history_$uid", Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun unwrap(e: Exception): Throwable {
        var cur: Throwable = e
        while (cur.cause != null && cur !is FirebaseAuthException &&
            cur !is FirebaseFirestoreException && cur !is FirebaseNetworkException
        ) {
            cur = cur.cause!!
        }
        return cur
    }

    fun errorMessageRes(t: Throwable): Int = when (t) {
        is FirebaseAuthInvalidCredentialsException -> R.string.delete_account_wrong_password
        is FirebaseNetworkException -> R.string.err_auth_network
        is FirebaseAuthException -> when (t.errorCode) {
            "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL" -> R.string.delete_account_wrong_password
            "ERROR_NETWORK_REQUEST_FAILED" -> R.string.err_auth_network
            "ERROR_TOO_MANY_REQUESTS" -> R.string.err_auth_too_many
            else -> R.string.delete_account_failed
        }
        is FirebaseFirestoreException -> when (t.code) {
            FirebaseFirestoreException.Code.PERMISSION_DENIED -> R.string.delete_account_permission
            FirebaseFirestoreException.Code.UNAVAILABLE,
            FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> R.string.err_auth_network
            else -> R.string.delete_account_failed
        }
        else -> R.string.delete_account_failed
    }
}
