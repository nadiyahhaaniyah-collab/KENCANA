package com.kencana.app

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import java.io.File

/**
 * Preview foto yang baru diambil, dengan dua pilihan:
 * - Ambil ulang: foto dihapus, kembali ke kamera.
 * - Lanjut: foto biasa dibuka di editor (caption, audiens);
 *   foto Color Hunt diberi caption (opsional) dan audiens ("Bagikan kepada"), lalu disimpan ke koleksi Color Hunt;
 *   foto Friends Hunt dikirim ke room sebagai penyelesaian kotak (tanpa pengecekan warna).
 */
class PreviewActivity : KencanaComponentActivity() {

    companion object {
        const val EXTRA_PHOTO_PATH = "extra_photo_path"
        const val EXTRA_COLOR_KEY = "extra_color_key" // hanya diisi untuk Color Hunt / Friends Hunt
        const val EXTRA_ROOM_CODE = "extra_room_code" // hanya diisi untuk Friends Hunt
        const val EXTRA_TILE_INDEX = "extra_tile_index" // hanya diisi untuk Friends Hunt
    }

    private lateinit var photoFile: File
    private var huntColor: HuntColor? = null
    private var roomCode: String? = null
    private var tileIndex = -1
    private var isBusy = false
    private var audience = ComposerActivity.AUDIENCE_ONLY_ME
    private var allowedFriendIds: List<String> = emptyList()
    private var audienceDialog: android.app.Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Validasi: foto harus ada dan berada di folder momen akun yang sedang login
        val path = intent.getStringExtra(EXTRA_PHOTO_PATH)
        val file = path?.let { File(it) }
        val momentsDir = MomentStore.dir(this).canonicalFile
        if (file == null || !file.exists() || file.canonicalFile.parentFile != momentsDir) {
            Toast.makeText(this, R.string.composer_photo_missing, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        photoFile = file

        // Mode Color Hunt / Friends Hunt: kunci warna harus salah satu dari sembilan kategori
        val colorKey = intent.getStringExtra(EXTRA_COLOR_KEY)
        if (colorKey != null) {
            val found = HuntColors.find(colorKey)
            if (found == null) {
                file.delete()
                finish()
                return
            }
            huntColor = found
        }
        roomCode = intent.getStringExtra(EXTRA_ROOM_CODE)
        tileIndex = intent.getIntExtra(EXTRA_TILE_INDEX, -1)
        savedInstanceState?.getString("key_audience")?.let { audience = it }
        savedInstanceState?.getStringArrayList("key_allowed")?.let { allowedFriendIds = it }

        setContentView(R.layout.activity_preview)

        // Status bar gelap seperti halaman kamera
        window.statusBarColor = getColor(R.color.cam_top)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false

        PhotoLoader.load(photoFile.absolutePath, 1080, findViewById<ImageView>(R.id.ivPreview))

        val hunt = huntColor
        if (hunt != null) {
            findViewById<View>(R.id.targetPill).visibility = View.VISIBLE
            findViewById<TextView>(R.id.tvTarget).text =
                getString(R.string.hunt_target_format, getString(hunt.name))

            val dot = getDrawable(R.drawable.bg_dot)!!.mutate() as GradientDrawable
            dot.setColor(getColor(hunt.color))
            findViewById<View>(R.id.targetDot).background = dot

            // Input caption untuk Color Hunt dan Friends Hunt (foto biasa memakai Composer)
            findViewById<View>(R.id.inputGroup).visibility = View.VISIBLE

            findViewById<TextView>(R.id.tvHint).setText(R.string.preview_hint_hunt)
            findViewById<TextView>(R.id.btnContinue).setText(
                if (isGameShot()) R.string.gm_send else R.string.preview_save
            )

            // Color Hunt biasa: pilih "Bagikan kepada" sebelum disimpan (Friends Hunt tidak memakainya)
            if (!isGameShot()) {
                findViewById<View>(R.id.rowAudience).apply {
                    visibility = View.VISIBLE
                    setOnClickListener {
                        audienceDialog?.dismiss()
                        audienceDialog = AudienceSheet.show(
                            this@PreviewActivity,
                            audience,
                            allowedFriendIds
                        ) { aud, ids ->
                            audience = aud
                            allowedFriendIds = ids
                            renderAudience()
                        }
                    }
                }
                renderAudience()
            }
        }

        findViewById<View>(R.id.btnClose).setOnClickListener { retake() }
        findViewById<View>(R.id.btnRetake).setOnClickListener { retake() }
        findViewById<View>(R.id.btnContinue).setOnClickListener { proceed() }

        // Tombol back = ambil ulang
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                retake()
            }
        })
    }

    private fun renderAudience() {
        findViewById<TextView>(R.id.tvAudience).setText(AudienceSheet.label(audience))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("key_audience", audience)
        outState.putStringArrayList("key_allowed", ArrayList(allowedFriendIds))
    }

    override fun onDestroy() {
        audienceDialog?.dismiss()
        audienceDialog = null
        super.onDestroy()
    }

    private fun isGameShot(): Boolean = huntColor != null && roomCode != null && tileIndex >= 0

    /** Buang foto ini dan kembali ke kamera. */
    private fun retake() {
        if (isBusy) return
        isBusy = true
        photoFile.delete()
        finish()
    }

    /** Lanjutkan: editor (foto biasa), simpan ke Color Hunt, atau kirim ke room (Friends Hunt). */
    private fun proceed() {
        if (isBusy) return

        val hunt = huntColor
        if (hunt != null) {
            val caption = findViewById<EditText>(R.id.etPreviewCaption).text.toString().trim()
            val code = roomCode

            if (code != null && tileIndex >= 0) {
                submitToRoom(hunt, code, caption)
            } else {
                saveColorHunt(hunt, caption)
            }
        } else {
            isBusy = true
            startActivity(
                Intent(this, ComposerActivity::class.java)
                    .putExtra(ComposerActivity.EXTRA_PHOTO_PATH, photoFile.absolutePath)
            )
            finish()
        }
    }

    private fun saveColorHunt(hunt: HuntColor, caption: String) {
        val createdAt = System.currentTimeMillis()
        fun saveLocal(cloudId: String) {
            if (MomentStore.saveColorHuntMeta(
                    photoFile, hunt.key, caption, audience, allowedFriendIds, cloudId, createdAt
                )
            ) {
                MomentCloudBackup.backupPhoto(photoFile)
                Toast.makeText(
                    this,
                    getString(R.string.hunt_saved_format, getString(hunt.name)),
                    Toast.LENGTH_SHORT
                ).show()
                finish()
            } else {
                isBusy = false
                findViewById<TextView>(R.id.btnContinue).apply {
                    setText(R.string.preview_save)
                    alpha = 1f
                }
                Toast.makeText(this, R.string.photo_save_failed, Toast.LENGTH_SHORT).show()
            }
        }

        if (audience == ComposerActivity.AUDIENCE_ONLY_ME) {
            isBusy = true
            saveLocal("")
            return
        }

        isBusy = true
        findViewById<TextView>(R.id.btnContinue).apply {
            setText(R.string.composer_saving)
            alpha = 0.6f
        }
        SharedMomentRepository.syncAudience(
            photo = photoFile,
            caption = caption,
            audience = audience,
            allowed = allowedFriendIds,
            createdAt = createdAt,
            alreadyShared = false
        ) { result ->
            if (isDestroyed) return@syncAudience
            result.onSuccess { cloudId ->
                saveLocal(cloudId)
            }.onFailure { err ->
                isBusy = false
                findViewById<TextView>(R.id.btnContinue).apply {
                    setText(R.string.preview_save)
                    alpha = 1f
                }
                val msg = if (err is IllegalArgumentException) {
                    R.string.friend_picker_none_selected
                } else {
                    R.string.composer_share_failed
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    // ------------------------------------------------------------------
    // Friends Hunt: kompres -> kirim ke room -> simpan salinan lokal
    // ------------------------------------------------------------------

    private fun submitToRoom(hunt: HuntColor, code: String, caption: String) {
        isBusy = true
        showProgress(R.string.gm_sending)

        val path = photoFile.absolutePath

        // Tanpa pengecekan warna: foto langsung dikecilkan lalu dikirim
        Thread {
            val bytes = PhotoCodec.compress(path)

            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (bytes == null) {
                    fail(getString(R.string.gm_error_photo))
                } else {
                    RoomRepository.submitEntry(code, tileIndex, bytes) { result ->
                        if (isDestroyed) return@submitEntry
                        result.onSuccess { entryId -> onSubmitted(hunt, code, entryId, caption) }
                            .onFailure { fail(getString(submitErrorRes(it))) }
                    }
                }
            }
        }.start()
    }

    private fun submitErrorRes(t: Throwable): Int {
        val error = (t as? RoomException)?.error
        return if (error == RoomError.PERMISSION) R.string.gm_error_submit_denied
        else RoomRepository.errorMessage(t)
    }

    /** Kotak sudah tersimpan di server: simpan salinan foto di Collection (milik akun ini). */
    private fun onSubmitted(hunt: HuntColor, code: String, entryId: String, caption: String) {
        val target = File(photoFile.parentFile, "FH_${code}_$entryId.jpg")
        val finalFile = if (photoFile.renameTo(target)) target else photoFile
        MomentStore.saveFriendsHuntMeta(finalFile, hunt.key, code, caption)

        Toast.makeText(
            this,
            getString(R.string.gm_sent_format, getString(hunt.name)),
            Toast.LENGTH_SHORT
        ).show()
        finish()
    }

    private fun showProgress(resId: Int) {
        val button = findViewById<TextView>(R.id.btnContinue)
        button.setText(resId)
        button.alpha = 0.6f
        findViewById<TextView>(R.id.tvHint).setText(R.string.preview_hint_hunt)
    }

    /** Gagal: tampilkan alasannya di bawah foto dan izinkan mencoba lagi atau ambil ulang. */
    private fun fail(message: String) {
        isBusy = false
        val button = findViewById<TextView>(R.id.btnContinue)
        button.setText(R.string.gm_send)
        button.alpha = 1f

        val hint = findViewById<TextView>(R.id.tvHint)
        hint.text = message
        hint.setTextColor(getColor(R.color.dusty_rose))
    }
}