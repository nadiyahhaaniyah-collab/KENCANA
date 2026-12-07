package com.kencana.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog

/**
 * Dialog konfirmasi ambil ulang satu kotak Friends Hunt, dengan tombol "Ambil ulang" dan "Cancel".
 * Foto lama tetap dipakai sampai foto baru berhasil disimpan.
 */
object RetakeDialog {

    fun show(activity: Activity, title: String, onRetake: () -> Unit): Dialog {
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(R.string.hp_retake_message)
            .setPositiveButton(R.string.hp_retake_short) { _, _ -> onRetake() }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        return dialog
    }
}