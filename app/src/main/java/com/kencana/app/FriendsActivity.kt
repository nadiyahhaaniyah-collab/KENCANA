package com.kencana.app

import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration

/**
 * Halaman Teman: Find People (cari username persis), permintaan masuk, dan daftar teman.
 * Semua status berasal dari Firestore (friendships), bukan dari UI.
 */
class FriendsActivity : KencanaActivity() {

    private lateinit var myUid: String
    private var reg: ListenerRegistration? = null
    private var friendships: List<Friendship>? = null
    private var failed = false
    private val infos = HashMap<String, UserInfo>()
    private val fetching = HashSet<String>()
    private var searchResult: UserInfo? = null
    private var searchMessage: Int = 0
    private var myUsername: String? = null // null = belum dimuat
    private var activeDialog: Dialog? = null

    private lateinit var searchInput: EditText
    private lateinit var searchButton: TextView
    private lateinit var resultBox: LinearLayout
    private lateinit var noUsernameBox: LinearLayout
    private lateinit var listBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            finish()
            return
        }
        myUid = user.uid

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.surface_light))
        }

        // Bilah atas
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
            setText(R.string.profile_friends_title)
            setTextColor(getColor(R.color.deep_forest))
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(56)))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(32))
        }

        // Find People
        body.addView(heading(R.string.friends_find_title))
        val searchRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        searchInput = EditText(this).apply {
            hint = getString(R.string.friends_search_hint)
            setTextColor(getColor(R.color.primary_text))
            setHintTextColor(getColor(R.color.secondary_text))
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            maxLines = 1
            filters = arrayOf(usernameFilter(), InputFilter.LengthFilter(21))
            setBackgroundResource(R.drawable.bg_input)
            setPadding(dp(16), 0, dp(16), 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    search()
                    true
                } else false
            }
        }
        searchRow.addView(searchInput, LinearLayout.LayoutParams(0, dp(52), 1f))
        searchButton = TextView(this).apply {
            setText(R.string.friends_search)
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.soft_white))
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_primary_button)
            isClickable = true
            isFocusable = true
            setOnClickListener { search() }
        }
        searchRow.addView(searchButton, LinearLayout.LayoutParams(dp(84), dp(52)).apply { marginStart = dp(8) })
        body.addView(searchRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        resultBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(resultBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // Ajakan membuat username (hanya jika akun ini belum punya)
        noUsernameBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            visibility = View.GONE
        }
        noUsernameBox.addView(TextView(this).apply {
            setText(R.string.friends_no_username)
            setTextColor(getColor(R.color.secondary_text))
            textSize = 13f
        })
        noUsernameBox.addView(TextView(this).apply {
            setText(R.string.friends_set_username)
            setTextColor(getColor(R.color.forest_soft))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(8), 0, 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { startActivity(Intent(this@FriendsActivity, EditProfileActivity::class.java)) }
        })
        body.addView(noUsernameBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(listBox, LinearLayout.LayoutParams(-1, -2))

        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        render()
    }

    override fun onStart() {
        super.onStart()
        if (FirebaseAuth.getInstance().currentUser == null) return
        infos.clear() // nama/username bisa berubah sejak terakhir dibuka
        UserDirectory.fetch(myUid) { r ->
            if (isDestroyed) return@fetch
            r.onSuccess { myUsername = it.username; render() }
        }
        if (reg == null) {
            reg = FriendRepository.listen(
                onChange = { list ->
                    if (isDestroyed) return@listen
                    friendships = list
                    failed = false
                    render()
                },
                onError = {
                    if (isDestroyed) return@listen
                    failed = true
                    render()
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

    // ------------------------------------------------------------------
    // Pencarian
    // ------------------------------------------------------------------

    private fun search() {
        val name = UserDirectory.normalize(searchInput.text.toString())
        searchResult = null
        if (!UserDirectory.isValid(name)) {
            searchMessage = R.string.friends_search_invalid
            renderResult()
            return
        }
        searchMessage = R.string.friends_searching
        renderResult()
        searchButton.isEnabled = false
        UserDirectory.findByUsername(name) { r ->
            if (isDestroyed) return@findByUsername
            searchButton.isEnabled = true
            r.onSuccess { info ->
                when {
                    info == null -> searchMessage = R.string.friends_search_none
                    info.uid == myUid -> searchMessage = R.string.friends_search_self
                    else -> {
                        searchMessage = 0
                        infos[info.uid] = info
                        searchResult = info
                    }
                }
            }
            r.onFailure { searchMessage = R.string.friends_search_failed }
            renderResult()
        }
    }

    // ------------------------------------------------------------------
    // Tampilan
    // ------------------------------------------------------------------

    private fun render() {
        noUsernameBox.visibility = if (myUsername != null && myUsername!!.isEmpty()) View.VISIBLE else View.GONE
        renderResult()

        listBox.removeAllViews()
        if (failed) listBox.addView(note(R.string.friends_load_failed, R.color.error_color))
        val list = friendships
        if (list == null) {
            if (!failed) listBox.addView(note(R.string.friends_loading, R.color.secondary_text))
            return
        }
        val incoming = list.filter { it.status == FriendStatus.PENDING && it.requesterId != myUid }
        val friends = list.filter { it.status == FriendStatus.ACCEPTED }
            .map { it.other(myUid) }
            .sortedBy { infos[it]?.name?.lowercase().orEmpty() }

        if (incoming.isNotEmpty()) {
            listBox.addView(heading(R.string.friends_requests_title), topMargin(24))
            incoming.forEach { listBox.addView(personRow(it.other(myUid)), topMargin(8)) }
        }
        listBox.addView(heading(R.string.profile_friends_title), topMargin(24))
        if (friends.isEmpty()) {
            listBox.addView(TextView(this).apply {
                setText(R.string.friends_empty)
                setTextColor(getColor(R.color.secondary_text))
                textSize = 14f
                setPadding(0, dp(8), 0, 0)
            })
        } else {
            friends.forEach { listBox.addView(personRow(it), topMargin(8)) }
        }
    }

    private fun renderResult() {
        resultBox.removeAllViews()
        if (searchMessage != 0) {
            resultBox.addView(note(searchMessage, R.color.secondary_text))
            return
        }
        searchResult?.let { resultBox.addView(personRow(it.uid)) }
    }

    private fun personRow(uid: String): View {
        val info = infos[uid]
        if (info == null) ensureInfo(uid)
        val name = info?.name?.takeIf { it.isNotBlank() } ?: getString(R.string.profile_default_name)
        val relation = FriendRepository.relation(friendships.orEmpty(), myUid, uid)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                startActivity(Intent(this@FriendsActivity, FriendProfileActivity::class.java)
                    .putExtra(FriendProfileActivity.EXTRA_UID, uid))
            }
        }
        card.addView(FriendUi.avatar(this, name, 44, 18f))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = name
            setTextColor(getColor(R.color.primary_text))
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
        })
        if (!info?.username.isNullOrEmpty()) {
            texts.addView(TextView(this).apply {
                text = "@" + info!!.username
                setTextColor(getColor(R.color.secondary_text))
                textSize = 13f
                maxLines = 1
            })
        }
        card.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12); marginEnd = dp(8) })
        card.addView(FriendUi.actions(
            this, relation,
            onAdd = { act { FriendRepository.send(uid, it) } },
            onAccept = { act { FriendRepository.respond(uid, true, it) } },
            onDecline = { act { FriendRepository.respond(uid, false, it) } },
            onRemove = {
                activeDialog?.dismiss()
                activeDialog = FriendUi.confirmRemove(this, name) {
                    act(R.string.friend_removed) { FriendRepository.remove(uid, it) }
                }
            }
        ))
        return card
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

    private fun ensureInfo(uid: String) {
        if (!fetching.add(uid)) return
        UserDirectory.fetch(uid) { r ->
            fetching.remove(uid)
            infos[uid] = r.getOrNull() ?: UserInfo(uid, "", "")
            if (!isDestroyed) render()
        }
    }

    private fun heading(res: Int) = TextView(this).apply {
        setText(res)
        setTextColor(getColor(R.color.primary_text))
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun note(res: Int, color: Int) = TextView(this).apply {
        setText(res)
        setTextColor(getColor(color))
        textSize = 13f
        setPadding(0, dp(4), 0, 0)
    }

    private fun topMargin(v: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(v) }

    private fun usernameFilter() = InputFilter { src, start, end, _, _, _ ->
        val sb = StringBuilder()
        for (i in start until end) {
            val c = src[i].lowercaseChar()
            if (c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '.' || c == '@') sb.append(c)
        }
        sb.toString()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}