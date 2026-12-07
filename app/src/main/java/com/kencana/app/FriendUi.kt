package com.kencana.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Komponen UI kecil yang dipakai bersama oleh halaman Teman dan Profil Teman. */
object FriendUi {

    private fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** Lingkaran avatar berisi inisial (foto profil hanya tersimpan lokal di HP pemiliknya). */
    fun avatar(ctx: Context, name: String, sizeDp: Int, textSp: Float): View =
        FrameLayout(ctx).apply {
            setBackgroundResource(R.drawable.bg_avatar)
            addView(TextView(ctx).apply {
                gravity = Gravity.CENTER
                text = name.firstOrNull()?.uppercase() ?: "?"
                setTextColor(ctx.getColor(R.color.soft_white))
                textSize = textSp
                setTypeface(typeface, Typeface.BOLD)
            }, FrameLayout.LayoutParams(-1, -1))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp))
        }

    /** Tombol/status sesuai hubungan: Add Friend, Request Sent, Accept + Decline, atau Friends / Hapus Teman. */
    fun actions(
        ctx: Context,
        relation: Relation,
        onAdd: () -> Unit,
        onAccept: () -> Unit,
        onDecline: () -> Unit,
        onRemove: (() -> Unit)? = null,
        showRemoveButton: Boolean = false
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun pill(textRes: Int, bg: Int, color: Int, click: (() -> Unit)?): TextView =
            TextView(ctx).apply {
                setText(textRes)
                gravity = Gravity.CENTER
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ctx.getColor(color))
                if (bg != 0) setBackgroundResource(bg)
                setPadding(dp(ctx, 14), 0, dp(ctx, 14), 0)
                if (click != null) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { click() }
                }
            }

        fun add(v: View) = row.addView(v, LinearLayout.LayoutParams(-2, dp(ctx, 36)).apply {
            if (row.childCount > 0) marginStart = dp(ctx, 8)
        })

        when (relation) {
            Relation.NONE -> add(pill(R.string.friend_add, R.drawable.bg_primary_button, R.color.soft_white, onAdd))
            Relation.REQUEST_SENT -> add(pill(R.string.friend_sent, R.drawable.bg_light_button, R.color.secondary_text, null))
            Relation.REQUEST_RECEIVED -> {
                add(pill(R.string.friend_accept, R.drawable.bg_primary_button, R.color.soft_white, onAccept))
                add(pill(R.string.friend_decline, R.drawable.bg_outline_button, R.color.primary_text, onDecline))
            }
            Relation.FRIENDS -> when {
                onRemove != null && showRemoveButton ->
                    add(pill(R.string.friend_remove, R.drawable.bg_danger_button, R.color.error_color, onRemove))
                onRemove != null ->
                    add(pill(R.string.friend_friends, R.drawable.bg_outline_button, R.color.forest_soft, onRemove))
                else ->
                    add(pill(R.string.friend_friends, 0, R.color.forest_soft, null))
            }
        }
        return row
    }

    fun confirmRemove(activity: Activity, displayName: String, onConfirmed: () -> Unit): Dialog {
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.friend_remove_title)
            .setMessage(activity.getString(R.string.friend_remove_message, displayName))
            .setPositiveButton(R.string.delete) { _, _ -> onConfirmed() }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(activity.getColor(R.color.error_color))
        return dialog
    }
}