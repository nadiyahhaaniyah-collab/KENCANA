package com.kencana.app

import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity

/** Layar awal Friends Hunt: Create Room langsung ke pengaturan room, Join Room langsung ke kode room. */
class FriendsHuntActivity : KencanaComponentActivity() {

    private var activeDialog: Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_friends_hunt)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        findViewById<View>(R.id.btnCreateRoom).setOnClickListener {
            startActivity(Intent(this, RoomSetupActivity::class.java))
        }

        findViewById<View>(R.id.btnJoinRoom).setOnClickListener {
            activeDialog = JoinRoomDialog.show(this) { code ->
                startActivity(
                    Intent(this, RoomActivity::class.java)
                        .putExtra(RoomActivity.EXTRA_ROOM_CODE, code)
                )
            }
        }
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }
}