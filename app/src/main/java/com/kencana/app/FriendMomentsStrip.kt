package com.kencana.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration

/** Waktu relatif singkat: baru saja / x mnt / x jam / x hari lalu. */
object TimeAgo {
    fun format(ctx: Context, millis: Long): String {
        val diff = (System.currentTimeMillis() - millis).coerceAtLeast(0L)
        val min = diff / 60_000
        return when {
            min < 1 -> ctx.getString(R.string.time_now)
            min < 60 -> ctx.getString(R.string.time_minutes_format, min.toInt())
            min < 60 * 24 -> ctx.getString(R.string.time_hours_format, (min / 60).toInt())
            else -> ctx.getString(R.string.time_days_format, (min / (60 * 24)).toInt())
        }
    }
}

/**
 * "Recent Friend Moments" di halaman Camera: foto teman yang dibagikan kepada akun ini
 * (dibaca realtime dari Firestore; izin ditegakkan Firestore Rules). Bukan bagian Collection.
 * Sekaligus menyamakan daftar viewer momen "Semua Teman" milik sendiri saat daftar teman berubah.
 */
class FriendMomentsStrip(private val activity: Activity, private val root: View) {

    private var momentsReg: ListenerRegistration? = null
    private var acceptedReg: ListenerRegistration? = null
    private var moments: List<FriendMoment>? = null
    private var errorMessage: String? = null
    private val owners = HashMap<String, UserInfo>()
    private val fetching = HashSet<String>()
    private var lastAccepted: Set<String>? = null

    fun start() {
        if (FirebaseAuth.getInstance().currentUser == null) return
        if (momentsReg == null) {
            momentsReg = SharedMomentRepository.listenFriendMoments(
                onChange = { list ->
                    if (activity.isDestroyed) return@listenFriendMoments
                    moments = list
                    errorMessage = null
                    render()
                },
                onError = { err ->
                    if (activity.isDestroyed) return@listenFriendMoments
                    Log.e("FriendMomentsStrip", "Failed to load friend moments", err)
                    momentsReg?.remove()
                    momentsReg = null
                    errorMessage = formatError(err)
                    render()
                }
            )
        }
        if (acceptedReg == null) {
            acceptedReg = FriendRepository.listenAcceptedFromServer { accepted ->
                if (activity.isDestroyed || accepted == lastAccepted) return@listenAcceptedFromServer
                lastAccepted = accepted
                SharedMomentRepository.reconcile(accepted)
                render()
            }
        }
        render()
    }

    fun stop() {
        momentsReg?.remove()
        momentsReg = null
        acceptedReg?.remove()
        acceptedReg = null
    }

    private fun render() {
        val state = root.findViewById<TextView>(R.id.tvFriendMomentsState) ?: return
        val scroll = root.findViewById<HorizontalScrollView>(R.id.hsFriendMoments)
        val list = root.findViewById<LinearLayout>(R.id.friendMomentsList)
        val visible = moments?.let { listItems ->
            lastAccepted?.let { acc -> listItems.filter { it.ownerId in acc } } ?: listItems
        }
        when {
            visible == null -> {
                val err = errorMessage
                if (err != null) {
                    state.text = err
                    state.isClickable = true
                    state.setOnClickListener {
                        errorMessage = null
                        start()
                    }
                } else {
                    state.setText(R.string.friend_moments_loading)
                    state.isClickable = false
                    state.setOnClickListener(null)
                }
                state.visibility = View.VISIBLE
                scroll.visibility = View.GONE
            }
            visible.isEmpty() -> {
                state.setText(R.string.friend_moments_empty)
                state.isClickable = false
                state.setOnClickListener(null)
                state.visibility = View.VISIBLE
                scroll.visibility = View.GONE
            }
            else -> {
                state.isClickable = false
                state.setOnClickListener(null)
                state.visibility = View.GONE
                scroll.visibility = View.VISIBLE
                list.removeAllViews()
                visible.take(12).forEach { list.addView(item(it)) }
            }
        }
    }

    private fun item(m: FriendMoment): View {
        val info = owners[m.ownerId]
        if (info == null) ensureOwner(m.ownerId)
        val name = info?.name?.takeIf { it.isNotBlank() } ?: activity.getString(R.string.profile_default_name)

        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                activity.startActivity(
                    Intent(activity, FriendMomentActivity::class.java)
                        .putExtra(FriendMomentActivity.EXTRA_ID, m.id)
                )
            }
        }
        val frame = FrameLayout(activity).apply {
            setBackgroundResource(R.drawable.cam_thumb_bg)
            clipToOutline = true
        }
        val image = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            tag = m.id
        }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        SharedMomentRepository.loadThumb(m.id, 160) { bmp ->
            if (bmp != null && image.tag == m.id) image.setImageBitmap(bmp)
        }
        col.addView(frame, LinearLayout.LayoutParams(dp(52), dp(52)))
        col.addView(label(name, 10f, true), LinearLayout.LayoutParams(dp(52), -2).apply { topMargin = dp(2) })
        col.addView(label(TimeAgo.format(activity, m.createdAt), 9f, false), LinearLayout.LayoutParams(dp(52), -2))
        col.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) }
        return col
    }

    private fun label(text: String, size: Float, bold: Boolean) = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(activity.getColor(R.color.soft_white))
        alpha = if (bold) 1f else 0.7f
        if (bold) setTypeface(typeface, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.START
    }

    private fun ensureOwner(uid: String) {
        if (!fetching.add(uid)) return
        UserDirectory.fetch(uid) { r ->
            fetching.remove(uid)
            owners[uid] = r.getOrNull() ?: UserInfo(uid, "", "")
            if (!activity.isDestroyed && momentsReg != null) render()
        }
    }

    private fun formatError(err: Throwable): String {
        var cur: Throwable? = err
        var code: FirebaseFirestoreException.Code? = null
        while (cur != null) {
            if (cur is FirebaseFirestoreException) {
                code = cur.code
                break
            }
            cur = cur.cause
        }
        return when (code) {
            FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                activity.getString(R.string.friend_moments_error_permission)
            FirebaseFirestoreException.Code.UNAVAILABLE,
            FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                activity.getString(R.string.friend_moments_error_network)
            null -> activity.getString(R.string.friend_moments_error)
            else -> activity.getString(R.string.friend_moments_error_code_format, code.name)
        }
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
}