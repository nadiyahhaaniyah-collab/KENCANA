package com.kencana.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Backup & restore pribadi ke Cloud Firestore (gratis di Spark Plan, tanpa Firebase Storage).
 * Menyimpan metadata momen + foto terkompres (maks. ~400 KB lewat PhotoCodec) di:
 *   users/{uid}/moments/{docId}
 *   users/{uid}/moments/{docId}/photos/main
 * Hanya pemilik akun yang bisa membaca dan menulis, sehingga momen "Hanya Saya" tetap privat.
 */
object MomentCloudBackup {

    private const val USERS = "users"
    private const val MOMENTS = "moments"
    private const val PHOTOS = "photos"
    private const val PHOTO_ID = "main"
    private val DOC_ID_RE = Regex("^[A-Za-z0-9_-]{1,128}$")

    private val db get() = FirebaseFirestore.getInstance()
    private val main = Handler(Looper.getMainLooper())
    private val checkedUids = HashSet<String>()
    private val pendingCallbacks = HashMap<String, MutableList<(Boolean) -> Unit>>()
    private val lock = Any()

    private fun me(): String? = FirebaseAuth.getInstance().currentUser?.uid

    private fun docIdOf(photo: File): String? =
        photo.nameWithoutExtension.takeIf { DOC_ID_RE.matches(it) }

    private fun momentRef(uid: String, docId: String) =
        db.collection(USERS).document(uid).collection(MOMENTS).document(docId)

    /** Backup satu momen lokal (Camera Moment / Color Hunt) ke cloud secara asynchronous. */
    fun backup(moment: Moment) {
        if (moment.isGrid) return
        val uid = me() ?: return
        val docId = docIdOf(moment.photo) ?: return
        if (!moment.photo.exists()) return

        Thread {
            val bytes = PhotoCodec.compress(moment.photo.absolutePath) ?: return@Thread
            val data = hashMapOf<String, Any>(
                "file" to moment.photo.name,
                "source" to moment.source,
                "colorKey" to moment.colorKey,
                "caption" to moment.caption,
                "audience" to moment.audience,
                "allowedFriendIds" to moment.allowedFriendIds,
                "cloudId" to moment.cloudId,
                "createdAt" to moment.createdAt,
                "sharedToProfile" to moment.sharedToProfile,
                "updatedAt" to System.currentTimeMillis()
            )
            val ref = momentRef(uid, docId)
            val batch = db.batch()
            batch.set(ref, data, SetOptions.merge())
            batch.set(ref.collection(PHOTOS).document(PHOTO_ID), mapOf("data" to Blob.fromBytes(bytes)))
            batch.commit()
        }.start()
    }

    /** Backup berdasarkan file foto lokal yang baru disimpan. */
    fun backupPhoto(photo: File) {
        Thread {
            val moment = MomentStore.loadForPhoto(photo) ?: return@Thread
            backup(moment)
        }.start()
    }

    fun updateCaption(moment: Moment, caption: String) {
        if (moment.isGrid) return
        val uid = me() ?: return
        val docId = docIdOf(moment.photo) ?: return
        momentRef(uid, docId).set(
            mapOf("caption" to caption, "updatedAt" to System.currentTimeMillis()),
            SetOptions.merge()
        )
    }

    fun updateSharing(moment: Moment, audience: String, allowedFriendIds: List<String>, cloudId: String) {
        if (moment.isGrid) return
        val uid = me() ?: return
        val docId = docIdOf(moment.photo) ?: return
        momentRef(uid, docId).set(
            mapOf(
                "audience" to audience,
                "allowedFriendIds" to allowedFriendIds,
                "cloudId" to cloudId,
                "updatedAt" to System.currentTimeMillis()
            ),
            SetOptions.merge()
        )
    }

    fun updateSharedToProfile(moment: Moment, shared: Boolean) {
        if (moment.isGrid) return
        val uid = me() ?: return
        val docId = docIdOf(moment.photo) ?: return
        momentRef(uid, docId).set(
            mapOf("sharedToProfile" to shared, "updatedAt" to System.currentTimeMillis()),
            SetOptions.merge()
        )
    }

    fun delete(moment: Moment) {
        if (moment.isGrid) return
        val uid = me() ?: return
        val docId = docIdOf(moment.photo) ?: return
        val ref = momentRef(uid, docId)
        val batch = db.batch()
        batch.delete(ref.collection(PHOTOS).document(PHOTO_ID))
        batch.delete(ref)
        batch.commit()
    }

    /**
     * Sinkronkan momen yang ada di cloud (users/{uid}/moments) ke penyimpanan lokal jika
     * file lokalnya belum ada (mis. habis uninstall / ganti HP, termasuk jika sudah ada foto baru).
     */
    fun restoreIfEmpty(context: Context, onDone: (Boolean) -> Unit) {
        val uid = me()
        if (uid == null) {
            onDone(false)
            return
        }
        synchronized(lock) {
            if (uid in checkedUids) {
                onDone(false)
                return
            }
            val waiters = pendingCallbacks[uid]
            if (waiters != null) {
                waiters.add(onDone)
                return
            }
            pendingCallbacks[uid] = mutableListOf(onDone)
        }

        fun finishRestore(restored: Boolean, markChecked: Boolean) {
            val callbacks = synchronized(lock) {
                if (markChecked) checkedUids.add(uid)
                pendingCallbacks.remove(uid).orEmpty()
            }
            main.post { callbacks.forEach { it(restored) } }
        }

        val appContext = context.applicationContext
        Thread {
            val dir = MomentStore.dir(appContext)
            db.collection(USERS).document(uid).collection(MOMENTS).get()
                .addOnSuccessListener { snap ->
                    val docs = snap.documents.filter { DOC_ID_RE.matches(it.id) }
                    if (docs.isEmpty()) {
                        finishRestore(restored = false, markChecked = true)
                        return@addOnSuccessListener
                    }

                    val remaining = AtomicInteger(docs.size)
                    val anyRestored = AtomicBoolean(false)

                    fun finishOne() {
                        if (remaining.decrementAndGet() == 0) {
                            finishRestore(restored = anyRestored.get(), markChecked = true)
                        }
                    }

                    docs.forEach { doc ->
                        val docId = doc.id
                        val photoName = File(doc.getString("file").orEmpty().ifBlank { "$docId.jpg" }).name
                        val photoFile = File(dir, photoName)
                        val metaFile = File(dir, "$docId.json")

                        if (metaFile.exists() && photoFile.exists()) {
                            finishOne()
                            return@forEach
                        }

                        doc.reference.collection(PHOTOS).document(PHOTO_ID).get()
                            .addOnSuccessListener { photoSnap ->
                                val bytes = photoSnap.getBlob("data")?.toBytes()
                                if (bytes == null || bytes.isEmpty()) {
                                    finishOne()
                                    return@addOnSuccessListener
                                }
                                Thread {
                                    try {
                                        photoFile.writeBytes(bytes)
                                        val json = JSONObject().apply {
                                            put("file", photoFile.name)
                                            put("source", doc.getString("source") ?: MomentStore.SOURCE_CAMERA)
                                            val colorKey = doc.getString("colorKey").orEmpty()
                                            if (colorKey.isNotEmpty()) put("colorKey", colorKey)
                                            put("caption", doc.getString("caption").orEmpty())
                                            put("audience", doc.getString("audience") ?: ComposerActivity.AUDIENCE_ONLY_ME)
                                            val allowed = (doc.get("allowedFriendIds") as? List<*>)
                                                ?.filterIsInstance<String>().orEmpty()
                                            put("allowedFriendIds", JSONArray(allowed))
                                            put("cloudId", doc.getString("cloudId").orEmpty())
                                            put("createdAt", doc.getLong("createdAt") ?: System.currentTimeMillis())
                                            put("sharedToProfile", doc.getBoolean("sharedToProfile") ?: false)
                                        }
                                        metaFile.writeText(json.toString())
                                        anyRestored.set(true)
                                    } catch (_: Exception) {
                                        // Abaikan item yang gagal ditulis agar item lain tetap dipulihkan
                                    }
                                    finishOne()
                                }.start()
                            }
                            .addOnFailureListener { finishOne() }
                    }
                }
                .addOnFailureListener {
                    finishRestore(restored = false, markChecked = false)
                }
        }.start()
    }
}