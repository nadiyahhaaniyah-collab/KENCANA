package com.kencana.app

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions

data class UserInfo(val uid: String, val name: String, val username: String)

/**
 * Direktori user (Firestore):
 *  - users/{uid}        : name, username (publik untuk user yang login; hanya pemilik yang menulis)
 *  - usernames/{nama}   : { uid } penanda keunikan username (huruf kecil), dipakai untuk pencarian persis.
 * Pencarian hanya cocok persis (tidak ada daftar semua user), jadi tidak ada hasil ambigu.
 */
object UserDirectory {

    private const val USERS = "users"
    private const val USERNAMES = "usernames"
    private val USERNAME_RE = Regex("^[a-z0-9_.]{3,20}$")

    private val db get() = FirebaseFirestore.getInstance()

    fun normalize(raw: String): String = raw.trim().removePrefix("@").lowercase()

    fun isValid(username: String): Boolean = USERNAME_RE.matches(username)

    /** Ambil profil publik satu user. User yang belum punya dokumen dikembalikan dengan nama kosong. */
    fun fetch(uid: String, onResult: (Result<UserInfo>) -> Unit) {
        db.collection(USERS).document(uid).get().addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                onResult(Result.failure(task.exception ?: Exception("fetch failed")))
                return@addOnCompleteListener
            }
            val d = task.result
            onResult(
                Result.success(
                    UserInfo(
                        uid = uid,
                        name = d?.getString("name").orEmpty(),
                        username = d?.getString("username").orEmpty()
                    )
                )
            )
        }
    }

    /** Cari persis berdasarkan username. Sukses(null) jika tidak ada. */
    fun findByUsername(raw: String, onResult: (Result<UserInfo?>) -> Unit) {
        val name = normalize(raw)
        if (!isValid(name)) {
            onResult(Result.success(null))
            return
        }
        db.collection(USERNAMES).document(name).get().addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                onResult(Result.failure(task.exception ?: Exception("search failed")))
                return@addOnCompleteListener
            }
            val uid = task.result?.getString("uid")
            if (uid.isNullOrEmpty()) {
                onResult(Result.success(null))
            } else {
                fetch(uid) { r -> onResult(r.map { it }) }
            }
        }
    }

    /**
     * Simpan nama (dan username jika tidak null) ke users/{uid} dalam satu transaksi.
     * Sukses(true) = tersimpan, Sukses(false) = username sudah dipakai akun lain.
     * Username lama dilepas, username baru diklaim di usernames/{nama}.
     */
    fun saveProfile(name: String, username: String?, onResult: (Result<Boolean>) -> Unit) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (uid == null) {
            onResult(Result.failure(IllegalStateException("not signed in")))
            return
        }
        val userRef = db.collection(USERS).document(uid)
        db.runTransaction { tx ->
            val old = tx.get(userRef).getString("username").orEmpty()
            val target = username ?: old
            var ok = true
            if (target != old) {
                val newRef = db.collection(USERNAMES).document(target)
                val claim = tx.get(newRef)
                if (claim.exists() && claim.getString("uid") != uid) {
                    ok = false
                } else {
                    tx.set(newRef, mapOf("uid" to uid))
                    if (old.isNotEmpty()) tx.delete(db.collection(USERNAMES).document(old))
                }
            }
            if (ok) {
                tx.set(
                    userRef,
                    mapOf("name" to name, "username" to target, "updatedAt" to FieldValue.serverTimestamp()),
                    SetOptions.merge()
                )
            }
            ok
        }.addOnCompleteListener { task ->
            if (task.isSuccessful) onResult(Result.success(task.result == true))
            else onResult(Result.failure(task.exception ?: Exception("save failed")))
        }
    }
}