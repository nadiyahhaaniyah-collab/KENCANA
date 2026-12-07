package com.kencana.app

import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.UserProfileChangeRequest

/**
 * Edit Profile (hanya dari Settings): nama, username, dan foto profil.
 * Username unik (huruf kecil, angka, _ dan .) dipakai teman untuk menemukan akun ini.
 */
class EditProfileActivity : KencanaActivity() {

    private companion object {
        const val MAX_NAME = 30
        const val MAX_USERNAME = 20
    }

    private var activeDialog: Dialog? = null
    private lateinit var avatarImage: ImageView
    private lateinit var avatarInitial: TextView
    private lateinit var nameInput: EditText
    private lateinit var usernameInput: EditText
    private var originalUsername = ""
    private var loadedPublicName: String? = null
    private var profileLoaded = false
    private lateinit var errorText: TextView
    private lateinit var saveButton: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            finish()
            return
        }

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
            setText(R.string.profile_edit)
            setTextColor(getColor(R.color.deep_forest))
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(56)))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(32))
        }

        // Avatar (ketuk untuk kelola foto)
        val avatarHolder = FrameLayout(this).apply {
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.photo_title)
            setOnClickListener {
                activeDialog = ProfilePhoto.showOptions(this@EditProfileActivity) { bindAvatar() }
            }
        }
        val circle = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_avatar)
            clipToOutline = true
        }
        avatarInitial = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.soft_white))
            textSize = 38f
            setTypeface(typeface, Typeface.BOLD)
        }
        avatarImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        circle.addView(avatarInitial, FrameLayout.LayoutParams(-1, -1))
        circle.addView(avatarImage, FrameLayout.LayoutParams(-1, -1))
        avatarHolder.addView(circle, FrameLayout.LayoutParams(dp(96), dp(96)))
        avatarHolder.addView(ImageView(this).apply {
            setBackgroundResource(R.drawable.bg_avatar)
            setImageResource(R.drawable.ic_camera)
            setColorFilter(getColor(R.color.soft_white))
            setPadding(dp(6), dp(6), dp(6), dp(6))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.BOTTOM or Gravity.END))
        body.addView(avatarHolder, LinearLayout.LayoutParams(dp(96), dp(96)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        body.addView(TextView(this).apply {
            setText(R.string.photo_hint)
            setTextColor(getColor(R.color.secondary_text))
            textSize = 13f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // Nama
        body.addView(TextView(this).apply {
            setText(R.string.edit_name_label)
            setTextColor(getColor(R.color.primary_text))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(28) })
        nameInput = EditText(this).apply {
            setText(user.displayName.orEmpty())
            setSelection(text.length)
            hint = getString(R.string.profile_edit_hint)
            setTextColor(getColor(R.color.primary_text))
            setHintTextColor(getColor(R.color.secondary_text))
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters = arrayOf(InputFilter.LengthFilter(MAX_NAME))
            maxLines = 1
            setBackgroundResource(R.drawable.bg_input)
            setPadding(dp(16), 0, dp(16), 0)
        }
        body.addView(nameInput, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })

        // Username
        body.addView(TextView(this).apply {
            setText(R.string.edit_username_label)
            setTextColor(getColor(R.color.primary_text))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        usernameInput = EditText(this).apply {
            hint = getString(R.string.edit_username_hint)
            setTextColor(getColor(R.color.primary_text))
            setHintTextColor(getColor(R.color.secondary_text))
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(
                InputFilter { src, start, end, _, _, _ ->
                    val sb = StringBuilder()
                    for (i in start until end) {
                        val c = src[i].lowercaseChar()
                        if (c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '.') sb.append(c)
                    }
                    sb.toString()
                },
                InputFilter.LengthFilter(MAX_USERNAME)
            )
            maxLines = 1
            setBackgroundResource(R.drawable.bg_input)
            setPadding(dp(16), 0, dp(16), 0)
        }
        body.addView(usernameInput, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })
        body.addView(TextView(this).apply {
            setText(R.string.edit_username_note)
            setTextColor(getColor(R.color.secondary_text))
            textSize = 12f
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        errorText = TextView(this).apply {
            setTextColor(getColor(R.color.error_color))
            textSize = 13f
            visibility = View.GONE
        }
        body.addView(errorText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        // Simpan
        saveButton = TextView(this).apply {
            setText(R.string.save)
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.soft_white))
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_primary_button)
            isClickable = true
            isFocusable = true
            setOnClickListener { save() }
        }
        body.addView(saveButton, LinearLayout.LayoutParams(-1, resources.getDimensionPixelSize(R.dimen.button_height))
            .apply { topMargin = dp(28) })

        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        bindAvatar()

        // Isi username yang sudah tersimpan (jika ada)
        UserDirectory.fetch(user.uid) { r ->
            if (isDestroyed) return@fetch
            r.onSuccess {
                profileLoaded = true
                originalUsername = it.username
                loadedPublicName = it.name
                if (usernameInput.text.isEmpty() && it.username.isNotEmpty()) {
                    usernameInput.setText(it.username)
                }
                if (nameInput.text.isEmpty() && it.name.isNotEmpty()) {
                    nameInput.setText(it.name)
                }
            }
        }
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        ProfilePhoto.handleResult(this, requestCode, resultCode, data) { bindAvatar() }
    }

    private fun bindAvatar() {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val name = user.displayName?.takeIf { it.isNotBlank() }
            ?: getString(R.string.profile_default_name)
        avatarInitial.text = name.first().uppercase()
        ProfilePhoto.bind(this, avatarImage, avatarInitial)
    }

    private fun save() {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        // Rapikan spasi berlebihan
        val name = nameInput.text.toString().trim().replace(Regex("\\s+"), " ")
        when {
            name.isEmpty() -> return showError(R.string.profile_edit_empty)
            name.length > MAX_NAME -> return showError(R.string.edit_name_too_long)
        }
        val username = usernameInput.text.toString().trim()
        if (username.isNotEmpty() && !UserDirectory.isValid(username)) {
            return showError(R.string.edit_username_invalid)
        }
        if (profileLoaded && username.isEmpty() && originalUsername.isNotEmpty()) {
            return showError(R.string.edit_username_invalid)
        }
        errorText.visibility = View.GONE
        val usernameChanged = username.isNotEmpty() && username != originalUsername
        val nameMatchesPublic = loadedPublicName == null || name == loadedPublicName
        if (profileLoaded && name == user.displayName && nameMatchesPublic && !usernameChanged) {
            finish()
            return
        }
        saveButton.isEnabled = false
        saveButton.alpha = 0.6f

        fun fail(res: Int) {
            saveButton.isEnabled = true
            saveButton.alpha = 1f
            showError(res)
        }

        // 1) Firestore (nama publik + klaim username unik), 2) nama di akun Firebase Auth
        UserDirectory.saveProfile(name, if (usernameChanged) username else null) { saved ->
            if (isDestroyed) return@saveProfile
            val ok = saved.getOrNull()
            when {
                saved.isFailure -> fail(R.string.edit_save_failed)
                ok == false -> fail(R.string.edit_username_taken)
                else -> {
                    if (usernameChanged) originalUsername = username
                    loadedPublicName = name
                    val request = UserProfileChangeRequest.Builder().setDisplayName(name).build()
                    user.updateProfile(request).addOnCompleteListener { task ->
                        if (isDestroyed) return@addOnCompleteListener
                        if (task.isSuccessful) {
                            Toast.makeText(this, R.string.profile_edit_saved, Toast.LENGTH_SHORT).show()
                            finish()
                        } else {
                            fail(R.string.edit_save_failed)
                        }
                    }
                }
            }
        }
    }

    private fun showError(res: Int) {
        errorText.setText(res)
        errorText.visibility = View.VISIBLE
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}