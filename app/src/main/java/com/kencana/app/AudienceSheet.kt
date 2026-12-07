package com.kencana.app

import android.app.Activity
import android.app.Dialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView

/**
 * Bottom sheet pilihan audiens ("Bagikan kepada"): Semua Teman, Teman Tertentu (dipilih dari
 * teman accepted lewat FriendPicker), dan Hanya Saya. Dipakai Camera Moment, Color Hunt,
 * dan menu "Ubah Audiens" di Collection.
 */
object AudienceSheet {

    fun label(audience: String): Int = when (audience) {
        ComposerActivity.AUDIENCE_ALL -> R.string.audience_all
        ComposerActivity.AUDIENCE_SPECIFIC -> R.string.audience_specific
        else -> R.string.audience_only_me
    }

    /** [onSelected] menerima audiens dan daftar uid teman terpilih (hanya terisi untuk Teman Tertentu). */
    fun show(
        activity: Activity,
        current: String,
        allowed: List<String> = emptyList(),
        titleRes: Int = R.string.hunt_share_to,
        onSelected: (String, List<String>) -> Unit
    ): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_audience)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dialog.findViewById<TextView>(R.id.tvAudienceTitle).setText(titleRes)

        var selected = current
        var ids = allowed
        val rows = mapOf(
            ComposerActivity.AUDIENCE_ALL to
                (dialog.findViewById<View>(R.id.optAll) to dialog.findViewById<View>(R.id.radioAll)),
            ComposerActivity.AUDIENCE_SPECIFIC to
                (dialog.findViewById<View>(R.id.optSpecific) to dialog.findViewById<View>(R.id.radioSpecific)),
            ComposerActivity.AUDIENCE_ONLY_ME to
                (dialog.findViewById<View>(R.id.optOnlyMe) to dialog.findViewById<View>(R.id.radioOnlyMe))
        )
        // Semua pilihan aktif sekarang (layout memberi alpha 0.5 saat pertemanan belum ada)
        rows.values.forEach { it.first.alpha = 1f }

        fun render() {
            rows.forEach { (key, views) ->
                val on = key == selected
                views.first.setBackgroundResource(if (on) R.drawable.bg_option_selected else 0)
                views.second.setBackgroundResource(if (on) R.drawable.bg_radio_on else R.drawable.bg_radio_off)
            }
        }

        rows[ComposerActivity.AUDIENCE_ONLY_ME]?.first?.setOnClickListener {
            selected = ComposerActivity.AUDIENCE_ONLY_ME
            ids = emptyList()
            render()
            onSelected(selected, ids)
        }
        rows[ComposerActivity.AUDIENCE_ALL]?.first?.setOnClickListener {
            selected = ComposerActivity.AUDIENCE_ALL
            ids = emptyList()
            render()
            onSelected(selected, ids)
        }
        rows[ComposerActivity.AUDIENCE_SPECIFIC]?.first?.setOnClickListener {
            FriendPicker.show(activity, ids) { picked ->
                selected = ComposerActivity.AUDIENCE_SPECIFIC
                ids = picked
                render()
                onSelected(selected, ids)
            }
        }
        dialog.findViewById<View>(R.id.btnAudienceDone).setOnClickListener { dialog.dismiss() }

        render()
        dialog.show()
        return dialog
    }
}