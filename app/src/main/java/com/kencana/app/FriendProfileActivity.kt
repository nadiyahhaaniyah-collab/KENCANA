package com.kencana.app

import android.app.Dialog
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration

/**
 * Profil user lain: nama, username, dan status pertemanan (dari Firestore).
 * Statistik Hunt user lain tidak ditampilkan karena datanya tidak bisa dibaca user lain
 * (room hanya bisa dibaca anggotanya); foto profil juga hanya tersimpan lokal di HP pemiliknya.
 */
class FriendProfileActivity : KencanaActivity() {

    companion object {
        const val EXTRA_UID = "extra_uid"
    }

    private lateinit var myUid: String
    private lateinit var otherUid: String
    private var reg: ListenerRegistration? = null
    private var friendships: List<Friendship>? = null
    private var info: UserInfo? = null
    private var activeDialog: Dialog? = null
    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val me = FirebaseAuth.getInstance().currentUser?.uid
        val other = intent.getStringExtra(EXTRA_UID)
        if (me == null || other.isNullOrEmpty() || me == other) {
            finish()
            return
        }
        myUid = me
        otherUid = other

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.surface_light))
        }
        val bar = FrameLayout(this).apply { setPadding(dp(8), 0, dp(8), 0) }
        bar.addView(FrameLayout(this).apply {
            isClickable = true
            contentDescription = getString(R.string.cd_back)
            setOnClickListener { finish() }
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_back)
                setColorFilter(getColor(R.color.deep_forest))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER_VERTICAL or Gravity.START))
        bar.addView(TextView(this).apply {
            setText(R.string.friend_profile_title)
            setTextColor(getColor(R.color.deep_forest))
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(56)))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        render()
    }

    override fun onStart() {
        super.onStart()
        if (FirebaseAuth.getInstance().currentUser == null) return
        UserDirectory.fetch(otherUid) { r ->
            if (isDestroyed) return@fetch
            info = r.getOrNull() ?: UserInfo(otherUid, "", "")
            render()
        }
        if (reg == null) {
            reg = FriendRepository.listen(
                onChange = { list ->
                    if (isDestroyed) return@listen
                    friendships = list
                    render()
                },
                onError = {
                    if (isDestroyed) return@listen
                    Toast.makeText(this, R.string.friends_load_failed, Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    override fun onStop() {
        reg?.remove()
        reg = null
        super.onStop()
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    private fun render() {
        if (!::content.isInitialized) return
        content.removeAllViews()
        val u = info
        val list = friendships
        if (u == null || list == null) {
            content.addView(TextView(this).apply {
                setText(R.string.friends_loading)
                setTextColor(getColor(R.color.secondary_text))
                textSize = 14f
            })
            return
        }
        val name = u.name.ifBlank { getString(R.string.profile_default_name) }
        content.addView(FriendUi.avatar(this, name, 96, 38f).also {
            it.layoutParams = LinearLayout.LayoutParams(dp(96), dp(96))
        })
        content.addView(TextView(this).apply {
            text = name
            setTextColor(getColor(R.color.primary_text))
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
        if (u.username.isNotEmpty()) {
            content.addView(TextView(this).apply {
                text = "@" + u.username
                setTextColor(getColor(R.color.secondary_text))
                textSize = 14f
            })
        }
        val relation = FriendRepository.relation(list, myUid, otherUid)
        content.addView(FriendUi.actions(
            this, relation,
            onAdd = { act { FriendRepository.send(otherUid, it) } },
            onAccept = { act { FriendRepository.respond(otherUid, true, it) } },
            onDecline = { act { FriendRepository.respond(otherUid, false, it) } },
            onRemove = {
                activeDialog?.dismiss()
                activeDialog = FriendUi.confirmRemove(this, name) {
                    act(R.string.friend_removed) { FriendRepository.remove(otherUid, it) }
                }
            },
            showRemoveButton = true
        ), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20) })
    }

    private fun act(successRes: Int = 0, call: ((Result<Unit>) -> Unit) -> Unit) {
        call { r ->
            if (isDestroyed) return@call
            if (r.isFailure) {
                Toast.makeText(this, R.string.friend_action_failed, Toast.LENGTH_SHORT).show()
            } else if (successRes != 0) {
                Toast.makeText(this, successRes, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}