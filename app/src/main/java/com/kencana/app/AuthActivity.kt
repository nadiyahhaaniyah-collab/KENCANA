package com.kencana.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.Patterns
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.UserProfileChangeRequest

class AuthActivity : KencanaActivity() {

    private companion object {
        const val KEY_REGISTER = "key_register"
    }

    private lateinit var auth: FirebaseAuth
    private lateinit var tabLogin: TextView
    private lateinit var tabRegister: TextView
    private lateinit var layoutName: View
    private lateinit var etName: EditText
    private lateinit var etEmail: EditText
    private lateinit var etPassword: EditText
    private lateinit var tvNameError: TextView
    private lateinit var tvEmailError: TextView
    private lateinit var tvPasswordError: TextView
    private lateinit var tvForgotPassword: TextView
    private lateinit var tvFormError: TextView
    private lateinit var btnSubmit: TextView

    private var activeDialog: Dialog? = null
    private var isRegister = false
    private var isLoading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Sesi tersimpan otomatis oleh Firebase: jika sudah login, langsung ke aplikasi
        auth = FirebaseAuth.getInstance()
        if (auth.currentUser != null) {
            goToMain()
            return
        }

        setContentView(R.layout.activity_auth)

        tabLogin = findViewById(R.id.tabLogin)
        tabRegister = findViewById(R.id.tabRegister)
        layoutName = findViewById(R.id.layoutName)
        etName = findViewById(R.id.etName)
        etEmail = findViewById(R.id.etEmail)
        etPassword = findViewById(R.id.etPassword)
        tvNameError = findViewById(R.id.tvNameError)
        tvEmailError = findViewById(R.id.tvEmailError)
        tvPasswordError = findViewById(R.id.tvPasswordError)
        tvForgotPassword = findViewById(R.id.tvForgotPassword)
        tvFormError = findViewById(R.id.tvFormError)
        btnSubmit = findViewById(R.id.btnSubmit)

        isRegister = savedInstanceState?.getBoolean(KEY_REGISTER, false) ?: false

        tabLogin.setOnClickListener { if (!isLoading) { isRegister = false; renderMode() } }
        tabRegister.setOnClickListener { if (!isLoading) { isRegister = true; renderMode() } }
        tvForgotPassword.setOnClickListener { if (!isLoading) showForgotPasswordDialog() }
        btnSubmit.setOnClickListener { submit() }
        etPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }

        renderMode()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_REGISTER, isRegister)
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Tampilan
    // ------------------------------------------------------------------

    private fun renderMode() {
        styleTab(tabLogin, !isRegister)
        styleTab(tabRegister, isRegister)
        layoutName.visibility = if (isRegister) View.VISIBLE else View.GONE
        tvForgotPassword.visibility = if (isRegister) View.GONE else View.VISIBLE
        btnSubmit.setText(if (isRegister) R.string.auth_submit_register else R.string.auth_submit_login)
        clearErrors()
    }

    private fun styleTab(tab: TextView, selected: Boolean) {
        tab.setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
        tab.setTextColor(getColor(if (selected) R.color.soft_white else R.color.primary_text))
        tab.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun setLoading(loading: Boolean) {
        isLoading = loading
        btnSubmit.isEnabled = !loading
        btnSubmit.alpha = if (loading) 0.6f else 1f
        if (loading) {
            btnSubmit.setText(R.string.auth_loading)
        } else {
            btnSubmit.setText(if (isRegister) R.string.auth_submit_register else R.string.auth_submit_login)
        }
        listOf(etName, etEmail, etPassword, tvForgotPassword).forEach { it.isEnabled = !loading }
    }

    private fun showForgotPasswordDialog() {
        val content = layoutInflater.inflate(R.layout.dialog_forgot_password, null)
        val etResetEmail = content.findViewById<EditText>(R.id.etResetEmail)
        val tvResetError = content.findViewById<TextView>(R.id.tvResetError)

        val currentEmail = etEmail.text.toString().trim()
        if (currentEmail.isNotEmpty()) {
            etResetEmail.setText(currentEmail)
            etResetEmail.setSelection(currentEmail.length)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.auth_forgot_title)
            .setView(content)
            .setPositiveButton(R.string.pw_send, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        activeDialog = dialog
        dialog.show()

        // Tahan dialog tetap terbuka bila input/kirim gagal agar pesan error terlihat
        val sendBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        sendBtn.setOnClickListener {
            val email = etResetEmail.text.toString().trim()
            if (email.isEmpty()) {
                showError(tvResetError, R.string.err_email_required)
                return@setOnClickListener
            }
            if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                showError(tvResetError, R.string.err_email_invalid)
                return@setOnClickListener
            }

            tvResetError.visibility = View.GONE
            sendBtn.isEnabled = false
            sendBtn.setText(R.string.auth_loading)
            etResetEmail.isEnabled = false

            auth.sendPasswordResetEmail(email).addOnCompleteListener { task ->
                if (isFinishing || isDestroyed) return@addOnCompleteListener
                if (task.isSuccessful) {
                    dialog.dismiss()
                    Toast.makeText(this, R.string.pw_sent, Toast.LENGTH_LONG).show()
                } else {
                    sendBtn.isEnabled = true
                    sendBtn.setText(R.string.pw_send)
                    etResetEmail.isEnabled = true
                    showError(tvResetError, errorMessage(task.exception))
                }
            }
        }
    }

    private fun showError(view: TextView, messageRes: Int) {
        view.setText(messageRes)
        view.visibility = View.VISIBLE
    }

    private fun clearErrors() {
        listOf(tvNameError, tvEmailError, tvPasswordError, tvFormError).forEach {
            it.visibility = View.GONE
        }
    }

    // ------------------------------------------------------------------
    // Validasi dan kirim
    // ------------------------------------------------------------------

    private fun submit() {
        if (isLoading) return
        clearErrors()

        val name = etName.text.toString().trim()
        val email = etEmail.text.toString().trim()
        val password = etPassword.text.toString()

        var valid = true

        if (isRegister) {
            if (name.isEmpty()) {
                showError(tvNameError, R.string.err_name_required)
                valid = false
            } else if (name.length < 2) {
                showError(tvNameError, R.string.err_name_short)
                valid = false
            }
        }

        if (email.isEmpty()) {
            showError(tvEmailError, R.string.err_email_required)
            valid = false
        } else if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            showError(tvEmailError, R.string.err_email_invalid)
            valid = false
        }

        if (password.isEmpty()) {
            showError(tvPasswordError, R.string.err_password_required)
            valid = false
        } else if (isRegister && password.length < 6) {
            showError(tvPasswordError, R.string.err_password_short)
            valid = false
        }

        if (!valid) return

        setLoading(true)
        if (isRegister) register(name, email, password) else login(email, password)
    }

    private fun login(email: String, password: String) {
        auth.signInWithEmailAndPassword(email, password).addOnCompleteListener { task ->
            if (task.isSuccessful) {
                ensurePublicProfile()
                onAuthSuccess()
            } else {
                onAuthFailure(task.exception)
            }
        }
    }

    private fun register(name: String, email: String, password: String) {
        auth.createUserWithEmailAndPassword(email, password).addOnCompleteListener { task ->
            if (task.isSuccessful) {
                val user = task.result?.user
                if (user != null) {
                    // Simpan nama tampilan di Auth dan dokumen publik users/{uid}
                    val request = UserProfileChangeRequest.Builder().setDisplayName(name).build()
                    user.updateProfile(request).addOnCompleteListener {
                        UserDirectory.saveProfile(name, null) { onAuthSuccess() }
                    }
                } else {
                    onAuthSuccess()
                }
            } else {
                onAuthFailure(task.exception)
            }
        }
    }

    private fun ensurePublicProfile() {
        val user = auth.currentUser ?: return
        val name = user.displayName.orEmpty().trim()
        if (name.isEmpty()) return
        UserDirectory.fetch(user.uid) { result ->
            if (result.isSuccess && result.getOrNull()?.name.isNullOrBlank()) {
                UserDirectory.saveProfile(name, null) { }
            }
        }
    }

    private fun onAuthSuccess() {
        if (isFinishing || isDestroyed) return
        goToMain()
    }

    private fun onAuthFailure(e: Exception?) {
        if (isFinishing || isDestroyed) return
        setLoading(false)
        showError(tvFormError, errorMessage(e))
    }

    /** Terjemahkan error Firebase menjadi pesan yang jelas untuk pengguna. */
    private fun errorMessage(e: Exception?): Int = when (e) {
        is FirebaseNetworkException -> R.string.err_auth_network
        is FirebaseTooManyRequestsException -> R.string.err_auth_too_many
        is FirebaseAuthException -> when (e.errorCode) {
            "ERROR_EMAIL_ALREADY_IN_USE" -> R.string.err_auth_email_in_use
            "ERROR_WEAK_PASSWORD" -> R.string.err_auth_weak_password
            "ERROR_INVALID_EMAIL" -> R.string.err_email_invalid
            "ERROR_INVALID_CREDENTIAL", "ERROR_WRONG_PASSWORD" -> R.string.err_auth_invalid_credential
            "ERROR_USER_NOT_FOUND" -> R.string.err_auth_user_not_found
            "ERROR_USER_DISABLED" -> R.string.err_auth_user_disabled
            "ERROR_TOO_MANY_REQUESTS" -> R.string.err_auth_too_many
            "ERROR_NETWORK_REQUEST_FAILED" -> R.string.err_auth_network
            "ERROR_OPERATION_NOT_ALLOWED" -> R.string.err_auth_not_enabled
            else -> R.string.err_auth_unknown
        }
        else -> R.string.err_auth_unknown
    }

    private fun goToMain() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }
}
