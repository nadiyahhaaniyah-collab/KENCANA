package com.kencana.app

import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import java.io.File

class ComposerActivity : KencanaActivity() {

    companion object {
        const val EXTRA_PHOTO_PATH = "extra_photo_path"

        const val AUDIENCE_ALL = "all_friends"
        const val AUDIENCE_SPECIFIC = "specific_friends"
        const val AUDIENCE_ONLY_ME = "only_me"

        private const val KEY_AUDIENCE = "key_audience"
        private const val KEY_ALLOWED = "key_allowed"
    }

    private lateinit var photoFile: File
    private lateinit var etCaption: EditText
    private lateinit var tvAudience: TextView
    private lateinit var btnSave: TextView

    private var audience = AUDIENCE_ONLY_ME
    private var allowedFriendIds: List<String> = emptyList()
    private var isSaving = false
    private var activeDialog: Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Validasi foto: harus ada dan harus berada di folder momen akun yang sedang login
        val path = intent.getStringExtra(EXTRA_PHOTO_PATH)
        val file = path?.let { File(it) }
        val momentsDir = MomentStore.dir(this).canonicalFile
        if (file == null || !file.exists() || file.canonicalFile.parentFile != momentsDir) {
            Toast.makeText(this, R.string.composer_photo_missing, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        photoFile = file

        setContentView(R.layout.activity_composer)

        etCaption = findViewById(R.id.etCaption)
        tvAudience = findViewById(R.id.tvAudience)
        btnSave = findViewById(R.id.btnSave)

        if (savedInstanceState != null) {
            audience = savedInstanceState.getString(KEY_AUDIENCE, AUDIENCE_ONLY_ME)
            allowedFriendIds = savedInstanceState.getStringArrayList(KEY_ALLOWED).orEmpty()
        }

        findViewById<View>(R.id.btnBack).setOnClickListener { confirmDiscard() }
        findViewById<View>(R.id.rowAudience).setOnClickListener { showAudienceDialog() }
        btnSave.setOnClickListener { saveMoment() }

        renderAudience()
        loadPhoto()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_AUDIENCE, audience)
        outState.putStringArrayList(KEY_ALLOWED, ArrayList(allowedFriendIds))
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        confirmDiscard()
    }

    // ------------------------------------------------------------------
    // Foto
    // ------------------------------------------------------------------

    private fun loadPhoto() {
        val imageView = findViewById<ImageView>(R.id.photoPreview)
        val path = photoFile.absolutePath
        Thread {
            val bitmap = loadBitmap(path, 1080)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (bitmap != null) {
                    imageView.setImageBitmap(bitmap)
                } else {
                    Toast.makeText(this, R.string.composer_load_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** Decode hemat memori + hormati orientasi EXIF dari CameraX. */
    private fun loadBitmap(path: String, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide &&
            bounds.outHeight / (sample * 2) >= maxSide
        ) {
            sample *= 2
        }
        val bitmap = BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null

        val orientation = try {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (e: OutOfMemoryError) {
            bitmap
        }
    }

    // ------------------------------------------------------------------
    // Render baris audiens
    // ------------------------------------------------------------------

    private fun renderAudience() {
        tvAudience.setText(
            when (audience) {
                AUDIENCE_ALL -> R.string.audience_all
                AUDIENCE_SPECIFIC -> R.string.audience_specific
                else -> R.string.audience_only_me
            }
        )
    }

    // ------------------------------------------------------------------
    // Bottom sheet audiens
    // ------------------------------------------------------------------

    private fun showAudienceDialog() {
        activeDialog?.dismiss()
        activeDialog = AudienceSheet.show(
            this,
            audience,
            allowedFriendIds,
            R.string.audience_sheet_title
        ) { newAudience, newIds ->
            audience = newAudience
            allowedFriendIds = newIds
            renderAudience()
        }
    }

    // ------------------------------------------------------------------
    // Simpan dan buang
    // ------------------------------------------------------------------

    private fun saveMoment() {
        if (isSaving) return
        val caption = etCaption.text.toString().trim()
        val createdAt = System.currentTimeMillis()

        fun finishSave(cloudId: String) {
            if (MomentStore.saveCameraMomentMeta(photoFile, caption, audience, allowedFriendIds, cloudId, createdAt)) {
                MomentCloudBackup.backupPhoto(photoFile)
                Toast.makeText(this, R.string.composer_saved, Toast.LENGTH_SHORT).show()
                finish()
            } else {
                isSaving = false
                btnSave.isEnabled = true
                btnSave.alpha = 1f
                btnSave.setText(R.string.composer_save)
                Toast.makeText(this, R.string.composer_save_failed, Toast.LENGTH_SHORT).show()
            }
        }

        if (audience == AUDIENCE_ONLY_ME) {
            isSaving = true
            btnSave.isEnabled = false
            finishSave("")
            return
        }

        isSaving = true
        btnSave.isEnabled = false
        btnSave.alpha = 0.6f
        btnSave.setText(R.string.composer_saving)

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
                finishSave(cloudId)
            }.onFailure { err ->
                isSaving = false
                btnSave.isEnabled = true
                btnSave.alpha = 1f
                btnSave.setText(R.string.composer_save)
                val msg = if (err is IllegalArgumentException) {
                    R.string.friend_picker_none_selected
                } else {
                    R.string.composer_share_failed
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirmDiscard() {
        if (isSaving) return
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.composer_discard_title)
            .setMessage(R.string.composer_discard_message)
            .setPositiveButton(R.string.composer_discard) { _, _ ->
                photoFile.delete()
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        activeDialog = dialog
        dialog.show()
    }
}