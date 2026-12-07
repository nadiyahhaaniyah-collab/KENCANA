package com.kencana.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.text.InputFilter
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth

/** Dialog "Gabung ke room" yang dipakai di tab Hunt dan layar Friends Hunt. */
object JoinRoomDialog {

    /**
     * Tampilkan dialog kode room. Jika berhasil bergabung, dialog ditutup dan
     * [onJoined] dipanggil dengan kode room. Mengembalikan dialog agar bisa ditutup di onDestroy.
     */
    fun show(activity: Activity, onJoined: (String) -> Unit): Dialog? {
        if (FirebaseAuth.getInstance().currentUser == null) {
            Toast.makeText(activity, R.string.room_error_not_signed_in, Toast.LENGTH_SHORT).show()
            return null
        }

        val content = activity.layoutInflater.inflate(R.layout.dialog_join_room, null)
        val etCode = content.findViewById<EditText>(R.id.etJoinCode)
        val tvError = content.findViewById<TextView>(R.id.tvJoinError)
        etCode.filters = arrayOf(
            InputFilter.AllCaps(),
            InputFilter.LengthFilter(RoomRepository.CODE_LENGTH)
        )

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.join_room_title)
            .setView(content)
            .setPositiveButton(R.string.join_room, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()

        // Dialog tidak menutup sendiri saat kode salah, supaya error tampil di dalamnya
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
            val code = RoomRepository.normalizeCode(etCode.text.toString())
            if (!RoomRepository.isValidCode(code)) {
                tvError.setText(R.string.room_error_code_invalid)
                tvError.visibility = View.VISIBLE
                return@setOnClickListener
            }
            tvError.visibility = View.GONE
            button.isEnabled = false

            RoomRepository.joinRoom(code) { result ->
                if (activity.isDestroyed) return@joinRoom
                button.isEnabled = true
                result.onSuccess {
                    dialog.dismiss()
                    onJoined(it)
                }.onFailure {
                    tvError.setText(RoomRepository.errorMessage(it))
                    tvError.visibility = View.VISIBLE
                }
            }
        }
        return dialog
    }
}