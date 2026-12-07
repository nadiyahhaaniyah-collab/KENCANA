package com.kencana.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min

/**
 * Foto profil. Disimpan lokal per akun: files/profile/<uid>.jpg (persegi 512px).
 * Project belum memakai Firebase Storage, jadi foto ini hanya ada di perangkat ini
 * dan tidak ikut berpindah ke perangkat lain. Memakai picker sistem (tanpa izin).
 */
object ProfilePhoto {
    const val REQUEST_PICK = 4101
    private const val SIZE = 512

    private fun file(context: Context): File? {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return null
        return File(File(context.filesDir, "profile"), "$uid.jpg")
    }

    fun has(context: Context): Boolean = file(context)?.exists() == true

    /** Tampilkan foto jika ada, jika tidak tampilkan avatar huruf awal. */
    fun bind(context: Context, image: ImageView, initial: TextView) {
        val f = file(context)
        val bmp = if (f != null && f.exists()) BitmapFactory.decodeFile(f.path) else null
        if (bmp != null) {
            image.setImageBitmap(bmp)
            image.visibility = View.VISIBLE
            initial.visibility = View.GONE
        } else {
            image.setImageDrawable(null)
            image.visibility = View.GONE
            initial.visibility = View.VISIBLE
        }
    }

    /** Pilihan: Tambah / Ganti / Hapus foto profil. */
    fun showOptions(activity: Activity, onChanged: () -> Unit): Dialog {
        val hasPhoto = has(activity)
        val items = if (hasPhoto) {
            arrayOf(
                activity.getString(R.string.photo_change),
                activity.getString(R.string.photo_remove)
            )
        } else {
            arrayOf(activity.getString(R.string.photo_add))
        }
        return AlertDialog.Builder(activity)
            .setTitle(R.string.photo_title)
            .setItems(items) { _, which ->
                if (!hasPhoto || which == 0) pick(activity) else confirmRemove(activity, onChanged)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun pick(activity: Activity) {
        val intent = Intent(Intent.ACTION_GET_CONTENT)
            .setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, REQUEST_PICK)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.photo_no_picker, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmRemove(activity: Activity, onChanged: () -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.photo_remove_title)
            .setMessage(R.string.photo_remove_message)
            .setPositiveButton(R.string.photo_remove_confirm) { _, _ ->
                file(activity)?.delete()
                onChanged()
                Toast.makeText(activity, R.string.photo_removed, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Panggil dari onActivityResult. True jika hasilnya milik picker foto profil. */
    fun handleResult(
        activity: Activity, requestCode: Int, resultCode: Int, data: Intent?, onChanged: () -> Unit
    ): Boolean {
        if (requestCode != REQUEST_PICK) return false
        if (resultCode != Activity.RESULT_OK) return true
        val uri = data?.data
        val target = file(activity)
        if (uri == null || target == null) {
            Toast.makeText(activity, R.string.photo_failed, Toast.LENGTH_SHORT).show()
            return true
        }
        Thread {
            val ok = try { save(activity, uri, target) } catch (e: Exception) { false }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                if (ok) {
                    onChanged()
                    Toast.makeText(activity, R.string.profile_photo_saved, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(activity, R.string.photo_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
        return true
    }

    /** Foto lama baru diganti setelah foto baru berhasil ditulis. */
    private fun save(context: Context, uri: android.net.Uri, target: File): Boolean {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= SIZE && bounds.outHeight / (sample * 2) >= SIZE) {
            sample *= 2
        }
        val decoded = cr.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return false

        val rotation = try {
            cr.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (e: Exception) {
            0f
        }
        val upright = if (rotation != 0f) {
            Bitmap.createBitmap(
                decoded, 0, 0, decoded.width, decoded.height,
                Matrix().apply { postRotate(rotation) }, true
            )
        } else decoded

        val side = min(upright.width, upright.height)
        val square = Bitmap.createBitmap(
            upright, (upright.width - side) / 2, (upright.height - side) / 2, side, side
        )
        val out = if (side > SIZE) Bitmap.createScaledBitmap(square, SIZE, SIZE, true) else square

        val dir = target.parentFile ?: return false
        dir.mkdirs()
        val tmp = File(dir, target.name + ".tmp")
        FileOutputStream(tmp).use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) return false
        }
        return true
    }
}