package com.kencana.app

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.firebase.auth.FirebaseAuth
import java.text.DateFormat
import java.util.Date

/**
 * Detail momen teman: foto, pemilik, username, caption, dan waktu.
 * Dimuat langsung dari Firestore; jika akun ini tidak punya akses (atau momen sudah dihapus /
 * audiensnya diubah), Firestore menolak dan halaman menampilkan pesan, bukan foto.
 * Tidak ada Like/Comment karena sistemnya belum ada untuk momen.
 */
class FriendMomentActivity : KencanaActivity() {

    companion object {
        const val EXTRA_ID = "extra_id"
    }

    private lateinit var body: LinearLayout
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ID)
        if (FirebaseAuth.getInstance().currentUser == null || id.isNullOrEmpty()) {
            finish()
            return
        }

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
            setText(R.string.friend_moment_title)
            setTextColor(getColor(R.color.deep_forest))
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(56)))

        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(32))
        }
        status = TextView(this).apply {
            setText(R.string.friends_loading)
            setTextColor(getColor(R.color.secondary_text))
            textSize = 14f
            gravity = Gravity.CENTER
        }
        body.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        SharedMomentRepository.fetchMoment(id) { r ->
            if (isDestroyed) return@fetchMoment
            val m = r.getOrNull()
            if (m == null) {
                status.setText(R.string.friend_moment_unavailable)
                return@fetchMoment
            }
            bind(m)
        }
    }

    private fun bind(m: FriendMoment) {
        body.removeAllViews()

        // Foto (persegi, dimuat dari Firestore)
        val frame = SquareFrameLayout(this).apply { setBackgroundResource(R.drawable.bg_thumb); clipToOutline = true }
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        body.addView(frame, LinearLayout.LayoutParams(-1, -2))
        SharedMomentRepository.fetchPhoto(m.id) { r ->
            if (isDestroyed) return@fetchPhoto
            val bytes = r.getOrNull()
            if (bytes == null) {
                body.addView(note(R.string.friend_moment_unavailable))
                return@fetchPhoto
            }
            Thread {
                val bmp = SharedMomentRepository.decode(bytes, 1080)
                runOnUiThread { if (!isDestroyed && bmp != null) image.setImageBitmap(bmp) }
            }.start()
        }

        // Pemilik
        val ownerRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                startActivity(
                    android.content.Intent(this@FriendMomentActivity, FriendProfileActivity::class.java)
                        .putExtra(FriendProfileActivity.EXTRA_UID, m.ownerId)
                )
            }
        }
        val avatarHolder = FrameLayout(this)
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nameView = TextView(this).apply {
            setTextColor(getColor(R.color.primary_text))
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
        }
        val userView = TextView(this).apply {
            setTextColor(getColor(R.color.secondary_text))
            textSize = 13f
        }
        texts.addView(nameView)
        texts.addView(userView)
        ownerRow.addView(avatarHolder, LinearLayout.LayoutParams(dp(44), dp(44)))
        ownerRow.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        body.addView(ownerRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        fun showOwner(info: UserInfo?) {
            val name = info?.name?.takeIf { it.isNotBlank() } ?: getString(R.string.profile_default_name)
            nameView.text = name
            userView.text = if (info != null && info.username.isNotEmpty()) "@" + info.username else ""
            userView.visibility = if (userView.text.isEmpty()) View.GONE else View.VISIBLE
            avatarHolder.removeAllViews()
            avatarHolder.addView(FriendUi.avatar(this, name, 44, 18f).also {
                it.layoutParams = FrameLayout.LayoutParams(dp(44), dp(44))
            })
        }
        showOwner(null)
        UserDirectory.fetch(m.ownerId) { r -> if (!isDestroyed) showOwner(r.getOrNull()) }

        // Caption dan waktu
        if (m.caption.isNotBlank()) {
            body.addView(TextView(this).apply {
                text = m.caption
                setTextColor(getColor(R.color.primary_text))
                textSize = 15f
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        }
        body.addView(TextView(this).apply {
            text = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(m.createdAt)) +
                " · " + TimeAgo.format(this@FriendMomentActivity, m.createdAt)
            setTextColor(getColor(R.color.secondary_text))
            textSize = 12f
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    private fun note(res: Int) = TextView(this).apply {
        setText(res)
        setTextColor(getColor(R.color.secondary_text))
        textSize = 13f
        setPadding(0, dp(12), 0, 0)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}