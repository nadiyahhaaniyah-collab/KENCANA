package com.kencana.app

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Bottom sheet pemilih teman untuk audiens "Teman Tertentu".
 * Hanya menampilkan akun yang benar-benar berstatus friendship == accepted di Firestore.
 */
object FriendPicker {

    fun show(
        activity: Activity,
        preselected: List<String>,
        onPicked: (List<String>) -> Unit
    ): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }

        fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_bottom_nav)
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }

        root.addView(TextView(activity).apply {
            setText(R.string.friend_picker_title)
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(R.color.primary_text))
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(12))
        }, LinearLayout.LayoutParams(-1, -2))

        val statusView = TextView(activity).apply {
            setText(R.string.friends_loading)
            setTextColor(activity.getColor(R.color.secondary_text))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(16))
        }
        root.addView(statusView, LinearLayout.LayoutParams(-1, -2))

        val listBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            visibility = View.GONE
            addView(listBox)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, -2).apply {
            // Batasi tinggi agar tombol Done selalu terlihat
            val maxH = (activity.resources.displayMetrics.heightPixels * 0.45f).toInt()
            if (maxH > 0) listBox.minimumHeight = 0
        })

        val selected = preselected.toMutableSet()
        var acceptedUids: List<String> = emptyList()

        val btnDone = TextView(activity).apply {
            setText(R.string.done)
            gravity = Gravity.CENTER
            setTextColor(activity.getColor(R.color.soft_white))
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_primary_button)
            isClickable = true
            isFocusable = true
            isEnabled = false
            alpha = 0.5f
            setOnClickListener {
                val picked = acceptedUids.filter { it in selected }
                if (picked.isEmpty()) {
                    Toast.makeText(activity, R.string.friend_picker_none_selected, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                dialog.dismiss()
                onPicked(picked)
            }
        }
        val btnH = activity.resources.getDimensionPixelSize(R.dimen.button_height)
        root.addView(btnDone, LinearLayout.LayoutParams(-1, btnH).apply { topMargin = dp(12) })

        dialog.setContentView(root)
        dialog.show()

        val infos = HashMap<String, UserInfo>()

        fun renderRows() {
            if (!dialog.isShowing || activity.isDestroyed) return
            if (acceptedUids.isEmpty()) {
                statusView.setText(R.string.friend_picker_empty)
                statusView.visibility = View.VISIBLE
                scroll.visibility = View.GONE
                btnDone.isEnabled = false
                btnDone.alpha = 0.5f
                return
            }

            statusView.visibility = View.GONE
            scroll.visibility = View.VISIBLE
            btnDone.isEnabled = true
            btnDone.alpha = 1f

            val maxScrollH = (activity.resources.displayMetrics.heightPixels * 0.42f).toInt()
            scroll.layoutParams = LinearLayout.LayoutParams(-1, -2).also { lp ->
                if (acceptedUids.size > 5 && maxScrollH > 0) lp.height = maxScrollH
            }

            listBox.removeAllViews()
            acceptedUids.forEach { uid ->
                val info = infos[uid]
                val name = info?.name?.takeIf { it.isNotBlank() }
                    ?: activity.getString(R.string.profile_default_name)

                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(10), dp(8), dp(10))
                    isClickable = true
                    isFocusable = true
                }
                row.addView(FriendUi.avatar(activity, name, 36, 15f))

                val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(TextView(activity).apply {
                    text = name
                    setTextColor(activity.getColor(R.color.primary_text))
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                })
                if (!info?.username.isNullOrEmpty()) {
                    texts.addView(TextView(activity).apply {
                        text = "@" + info!!.username
                        setTextColor(activity.getColor(R.color.secondary_text))
                        textSize = 12f
                        maxLines = 1
                    })
                }
                row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(8)
                })

                val check = CheckBox(activity).apply {
                    isChecked = uid in selected
                    buttonTintList = ColorStateList.valueOf(activity.getColor(R.color.forest_soft))
                    isClickable = false
                    isFocusable = false
                }
                row.addView(check)

                row.setOnClickListener {
                    if (uid in selected) selected.remove(uid) else selected.add(uid)
                    check.isChecked = uid in selected
                }
                listBox.addView(row)
            }
        }

        FriendRepository.fetchAcceptedUids { res ->
            if (!dialog.isShowing || activity.isDestroyed) return@fetchAcceptedUids
            if (res.isFailure) {
                statusView.setText(R.string.friends_load_failed)
                statusView.visibility = View.VISIBLE
                return@fetchAcceptedUids
            }
            acceptedUids = res.getOrThrow()
            selected.retainAll(acceptedUids.toSet())
            renderRows()

            acceptedUids.forEach { uid ->
                UserDirectory.fetch(uid) { infoRes ->
                    if (!dialog.isShowing || activity.isDestroyed) return@fetch
                    infos[uid] = infoRes.getOrNull() ?: UserInfo(uid, "", "")
                    renderRows()
                }
            }
        }

        return dialog
    }
}