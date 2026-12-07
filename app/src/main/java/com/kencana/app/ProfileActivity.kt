package com.kencana.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.TextView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration

/**
 * Profil ringkas. Sumber data:
 *  - Nama & email: FirebaseAuth (tidak ada username atau foto profil di sistem saat ini).
 *  - Hunts Completed / Wins / Win Streak: room Friends Hunt (Firestore) lewat HuntStats.
 *  - Teman: jumlah friendship berstatus accepted (FriendRepository); halaman lengkap di FriendsActivity.
 *  - Shared Moments: MomentStore, hanya yang sharedToProfile = true.
 */
class ProfileActivity : KencanaActivity() {

    private var activeDialog: Dialog? = null
    private var roomsReg: ListenerRegistration? = null
    private var rooms: List<Room> = emptyList()
    private val entryCache = HashMap<String, List<Entry>>()
    private val fetching = HashSet<String>()
    private var roomsLoaded = false
    private var roomsFailed = false
    private var sharedPaths: Array<String> = emptyArray()
    private var friendsReg: ListenerRegistration? = null
    private var friendships: List<Friendship>? = null
    private var friendsFailed = false
    private lateinit var myUid: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            goToAuth()
            return
        }
        myUid = user.uid

        setContentView(R.layout.activity_profile)
        bindHeader()

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<View>(R.id.btnAvatar).setOnClickListener {
            activeDialog = ProfilePhoto.showOptions(this) { bindHeader() }
        }
        findViewById<View>(R.id.btnFriendsAll).setOnClickListener {
            startActivity(Intent(this, FriendsActivity::class.java))
        }

        renderFriends()
    }

    override fun onStart() {
        super.onStart()
        if (FirebaseAuth.getInstance().currentUser == null) return
        bindHeader() // nama/foto bisa berubah dari Edit Profile
        loadShared()
        HuntStats.syncHiddenHistoryCodes(this, myUid) {
            if (isDestroyed) return@syncHiddenHistoryCodes
            fetchCompletedEntries()
            renderStats()
        }
        if (friendsReg == null) {
            friendsReg = FriendRepository.listen(
                onChange = { list ->
                    if (isDestroyed) return@listen
                    friendships = list
                    friendsFailed = false
                    renderFriends()
                },
                onError = {
                    if (isDestroyed) return@listen
                    friendsFailed = true
                    renderFriends()
                }
            )
        }
        if (roomsReg == null) {
            roomsReg = RoomRepository.listenMyRooms(
                onRooms = { list ->
                    if (isDestroyed) return@listenMyRooms
                    rooms = list
                    roomsLoaded = true
                    roomsFailed = false
                    fetchCompletedEntries()
                    renderStats()
                    renderFriends()
                },
                onError = {
                    if (isDestroyed) return@listenMyRooms
                    roomsFailed = true
                    renderStats()
                    renderFriends()
                }
            )
        }
    }

    override fun onStop() {
        roomsReg?.remove()
        roomsReg = null
        friendsReg?.remove()
        friendsReg = null
        super.onStop()
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Header
    // ------------------------------------------------------------------

    private fun bindHeader() {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val name = user.displayName?.takeIf { it.isNotBlank() }
            ?: getString(R.string.profile_default_name)
        findViewById<TextView>(R.id.tvAvatar).text = name.first().uppercase()
        findViewById<TextView>(R.id.tvProfileName).text = name
        findViewById<TextView>(R.id.tvProfileEmail).text = user.email.orEmpty()
        ProfilePhoto.bind(this, findViewById(R.id.ivAvatar), findViewById(R.id.tvAvatar))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        ProfilePhoto.handleResult(this, requestCode, resultCode, data) { bindHeader() }
    }

    // ------------------------------------------------------------------
    // Statistik (data Friends Hunt yang sama dengan dashboard Hunt)
    // ------------------------------------------------------------------

    private fun fetchCompletedEntries() {
        val hidden = HuntStats.hiddenHistoryCodes(this, myUid)
        rooms.filter { it.status == RoomStatus.COMPLETED && it.code !in hidden && it.code !in entryCache }.forEach { r ->
            if (!fetching.add(r.code)) return@forEach
            RoomRepository.fetchEntries(r.code) { result ->
                fetching.remove(r.code)
                result.onSuccess { entryCache[r.code] = it }
                if (!isDestroyed) renderStats()
            }
        }
    }

    private fun renderStats() {
        val none = getString(R.string.profile_stat_none)
        val tvCompleted = findViewById<TextView>(R.id.tvStatCompleted)
        val tvWins = findViewById<TextView>(R.id.tvStatWins)
        val tvStreak = findViewById<TextView>(R.id.tvStatStreak)
        val err = findViewById<TextView>(R.id.tvStatsError)
        err.visibility = if (roomsFailed) View.VISIBLE else View.GONE
        if (!roomsLoaded) {
            // Memuat atau gagal: tampil "–", bukan 0
            tvCompleted.text = none; tvWins.text = none; tvStreak.text = none
            return
        }
        val hidden = HuntStats.hiddenHistoryCodes(this, myUid)
        val done = rooms.filter { it.status == RoomStatus.COMPLETED && it.code !in hidden }
        // Hunts Completed: semua Hunt selesai (termasuk Solo)
        tvCompleted.text = done.size.toString()
        // Wins & Streak: hanya Multiplayer (aturan ada di HuntStats); tunggu semua entries siap
        val items = done.mapNotNull { r -> entryCache[r.code]?.let { HuntRoomData(r, it) } }
        if (items.size == done.size) {
            val summary = HuntStats.compute(items, myUid)
            tvWins.text = summary.wins.toString()
            tvStreak.text = summary.currentStreak.toString()
        } else {
            tvWins.text = none; tvStreak.text = none
        }
    }

    // ------------------------------------------------------------------
    // Teman: hanya friendship berstatus accepted (bukan anggota room)
    // ------------------------------------------------------------------

    private fun renderFriends() {
        val count = findViewById<TextView>(R.id.tvFriendsCount)
        val sub = findViewById<TextView>(R.id.tvFriendsSub)
        val list = friendships
        if (list == null) {
            // Memuat atau gagal: tampil "–", bukan 0
            count.text = getString(R.string.profile_stat_none)
            sub.text = if (friendsFailed) getString(R.string.profile_friends_failed) else ""
            return
        }
        val accepted = list.count { it.status == FriendStatus.ACCEPTED }
        val incoming = list.count { it.status == FriendStatus.PENDING && it.requesterId != myUid }
        count.text = getString(R.string.profile_friends_count, accepted)
        sub.text = when {
            incoming > 0 -> getString(R.string.profile_friends_incoming, incoming)
            accepted == 0 -> getString(R.string.friends_empty)
            else -> ""
        }
    }

    // ------------------------------------------------------------------
    // Shared Moments: hanya momen yang sengaja dibagikan ke Profile
    // ------------------------------------------------------------------

    private fun loadShared() {
        Thread {
            val shared = MomentStore.loadAll(this).filter { it.sharedToProfile }
            val grid = findViewById<GridLayout>(R.id.gridShared)
            val cell = (resources.displayMetrics.widthPixels - dp(40)) / 3
            val bitmaps = shared.map { decode(it.photo.absolutePath, cell) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                sharedPaths = shared.map { it.photo.absolutePath }.toTypedArray()
                grid.removeAllViews()
                findViewById<View>(R.id.sharedEmpty).visibility =
                    if (shared.isEmpty()) View.VISIBLE else View.GONE
                shared.forEachIndexed { i, m ->
                    val frame = FrameLayout(this).apply {
                        layoutParams = GridLayout.LayoutParams().apply {
                            width = cell; height = cell
                            setMargins(dp(2), dp(2), dp(2), dp(2))
                        }
                        setBackgroundResource(R.drawable.bg_thumb)
                        clipToOutline = true
                        isClickable = true
                        setOnClickListener { openMoment(m.photo.absolutePath) }
                    }
                    frame.addView(ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageBitmap(bitmaps[i])
                    }, FrameLayout.LayoutParams(-1, -1))
                    grid.addView(frame)
                }
            }
        }.start()
    }

    private fun openMoment(path: String) {
        startActivity(
            Intent(this, DetailActivity::class.java)
                .putExtra(DetailActivity.EXTRA_PHOTO_PATH, path)
                .putExtra(DetailActivity.EXTRA_PHOTO_PATHS, sharedPaths)
        )
    }

    private fun decode(path: String, target: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun goToAuth() {
        startActivity(
            Intent(this, AuthActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }
}