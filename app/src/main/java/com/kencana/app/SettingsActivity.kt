package com.kencana.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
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
import java.text.DateFormat
import java.util.Date

/**
 * Pengaturan, per bagian: Akun (Edit Profile, Informasi Akun, Ubah Kata Sandi, Hapus Akun),
 * Privasi, Tampilan (Tema), Lainnya (Tentang, Keluar).
 */
class SettingsActivity : KencanaActivity() {

    private var activeDialog: Dialog? = null
    private var themeValue: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (FirebaseAuth.getInstance().currentUser == null) {
            goToAuth()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.surface_light))
        }

        // Bilah atas: back + judul
        val bar = FrameLayout(this).apply { setPadding(dp(8), 0, dp(8), 0) }
        val back = FrameLayout(this).apply {
            isClickable = true
            contentDescription = getString(R.string.cd_back)
            setOnClickListener { finish() }
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_back)
                setColorFilter(getColor(R.color.deep_forest))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        bar.addView(back, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER_VERTICAL or Gravity.START))
        bar.addView(TextView(this).apply {
            text = getString(R.string.settings_title)
            setTextColor(getColor(R.color.deep_forest))
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(56)))

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(32))
        }

        list.addView(section(R.string.settings_section_account,
            row(R.string.profile_edit) {
                startActivity(Intent(this, EditProfileActivity::class.java))
            },
            row(R.string.settings_account_info) { showAccountInfo() },
            row(R.string.settings_change_password) { confirmPasswordReset() },
            row(R.string.settings_delete_account, danger = true) { confirmDeleteAccount() }
        ))
        list.addView(section(R.string.settings_section_privacy,
            row(R.string.settings_privacy) {
                info(R.string.settings_privacy, getString(R.string.settings_privacy_message))
            }
        ))
        list.addView(section(R.string.settings_section_appearance,
            row(R.string.settings_theme, themeLabel(), isTheme = true) { chooseTheme() }
        ))
        list.addView(section(R.string.settings_section_other,
            row(R.string.settings_about) { showAbout() },
            row(R.string.profile_logout, danger = true) { confirmLogout() }
        ))

        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Bangunan UI
    // ------------------------------------------------------------------

    /** Judul bagian + satu kartu berisi baris-baris dengan pemisah. */
    private fun section(title: Int, vararg rows: View): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(TextView(this).apply {
            setText(title)
            setTextColor(getColor(R.color.secondary_text))
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20); bottomMargin = dp(8) })
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        rows.forEachIndexed { i, r ->
            if (i > 0) {
                card.addView(View(this).apply { setBackgroundColor(getColor(R.color.divider_color)) },
                    LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(12); marginEnd = dp(12) })
            }
            card.addView(r, LinearLayout.LayoutParams(-1, -2))
        }
        wrap.addView(card, LinearLayout.LayoutParams(-1, -2))
        return wrap
    }

    private fun row(
        title: Int,
        value: String? = null,
        danger: Boolean = false,
        isTheme: Boolean = false,
        onClick: () -> Unit
    ): View {
        val color = getColor(if (danger) R.color.error_color else R.color.primary_text)
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54)
            isClickable = true
            isFocusable = true
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { onClick() }
        }
        r.addView(TextView(this).apply {
            setText(title)
            setTextColor(color)
            textSize = 16f
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (value != null) {
            val tv = TextView(this).apply {
                text = value
                setTextColor(getColor(R.color.secondary_text))
                textSize = 14f
            }
            if (isTheme) themeValue = tv
            r.addView(tv, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        if (!danger) {
            r.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(getColor(R.color.secondary_text))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
        }
        return r
    }

    // ------------------------------------------------------------------
    // Aksi
    // ------------------------------------------------------------------

    private fun showAccountInfo() {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val unknown = getString(R.string.acct_unknown)
        val created = user.metadata?.creationTimestamp?.takeIf { it > 0 }?.let {
            DateFormat.getDateInstance(DateFormat.LONG).format(Date(it))
        } ?: unknown
        val msg = listOf(
            getString(R.string.acct_name) to (user.displayName?.takeIf { it.isNotBlank() }
                ?: getString(R.string.profile_default_name)),
            getString(R.string.acct_email) to (user.email ?: unknown),
            getString(R.string.acct_verified) to
                getString(if (user.isEmailVerified) R.string.acct_yes else R.string.acct_no),
            getString(R.string.acct_created) to created
        ).joinToString("\n\n") { "${it.first}\n${it.second}" }
        info(R.string.settings_account_info, msg)
    }

    private fun confirmPasswordReset() {
        val email = FirebaseAuth.getInstance().currentUser?.email
        if (email.isNullOrBlank()) {
            Toast.makeText(this, R.string.pw_no_email, Toast.LENGTH_SHORT).show()
            return
        }
        activeDialog = AlertDialog.Builder(this)
            .setTitle(R.string.pw_title)
            .setMessage(getString(R.string.pw_message, email))
            .setPositiveButton(R.string.pw_send) { _, _ ->
                FirebaseAuth.getInstance().sendPasswordResetEmail(email)
                    .addOnCompleteListener { task ->
                        val msg = if (task.isSuccessful) R.string.pw_sent else R.string.pw_failed
                        Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
                    }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAbout() {
        @Suppress("DEPRECATION")
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "-"
        } catch (e: Exception) {
            "-"
        }
        info(R.string.settings_about, getString(R.string.about_message, version))
    }

    private fun themeLabel(): String = getString(
        when (ThemeManager.mode(this)) {
            ThemeManager.LIGHT -> R.string.theme_value_light
            ThemeManager.DARK -> R.string.theme_value_dark
            else -> R.string.theme_value_system
        }
    )

    /** Pilihan tema: Light / Dark / System Default (yang aktif ditandai radio). */
    private fun chooseTheme() {
        val modes = intArrayOf(ThemeManager.LIGHT, ThemeManager.DARK, ThemeManager.SYSTEM)
        val labels = arrayOf(
            getString(R.string.theme_light),
            getString(R.string.theme_dark),
            getString(R.string.theme_system)
        )
        val current = modes.indexOf(ThemeManager.mode(this)).coerceAtLeast(0)
        activeDialog = AlertDialog.Builder(this)
            .setTitle(R.string.settings_theme)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                dialog.dismiss()
                if (modes[which] != ThemeManager.mode(this)) {
                    ThemeManager.setMode(this, modes[which]) // AppCompat membuat ulang halaman otomatis
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun info(title: Int, message: String) {
        activeDialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun confirmLogout() {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.logout_title)
            .setMessage(R.string.logout_message)
            .setPositiveButton(R.string.profile_logout) { _, _ ->
                FirebaseAuth.getInstance().signOut()
                goToAuth()
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        activeDialog = dialog
        dialog.show()
    }

    private fun confirmDeleteAccount() {
        val content = layoutInflater.inflate(R.layout.dialog_delete_account, null)
        val etPassword = content.findViewById<EditText>(R.id.etDeletePassword)
        val tvError = content.findViewById<TextView>(R.id.tvDeleteError)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.delete_account_title)
            .setView(content)
            .setPositiveButton(R.string.delete_account_confirm, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        activeDialog = dialog
        dialog.show()

        val confirmBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val cancelBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        confirmBtn.setTextColor(getColor(R.color.error_color))

        confirmBtn.setOnClickListener {
            val password = etPassword.text.toString()
            if (password.isEmpty()) {
                tvError.setText(R.string.err_password_required)
                tvError.visibility = View.VISIBLE
                return@setOnClickListener
            }
            tvError.visibility = View.GONE
            dialog.setCancelable(false)
            confirmBtn.isEnabled = false
            cancelBtn.isEnabled = false
            confirmBtn.setText(R.string.delete_account_loading)
            etPassword.isEnabled = false

            AccountDeletion.execute(this, password) { result ->
                if (isFinishing || isDestroyed) return@execute
                result.onSuccess {
                    dialog.dismiss()
                    Toast.makeText(applicationContext, R.string.delete_account_done, Toast.LENGTH_LONG).show()
                    goToAuth()
                }.onFailure { err ->
                    dialog.setCancelable(true)
                    confirmBtn.isEnabled = true
                    cancelBtn.isEnabled = true
                    confirmBtn.setText(R.string.delete_account_confirm)
                    etPassword.isEnabled = true
                    tvError.setText(AccountDeletion.errorMessageRes(err))
                    tvError.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun goToAuth() {
        startActivity(
            Intent(this, AuthActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}