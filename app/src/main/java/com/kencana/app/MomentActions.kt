package com.kencana.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.Toast
import java.io.File

/**
 * Menu tiga titik (⋮) untuk satu item Collection / Detail: Edit Caption, Hapus Caption, Hapus Foto,
 * Download ke Galeri, dan (khusus Friends Hunt) Bagikan ke Profile / Hapus dari Profile
 * serta Lihat Hasil Peserta.
 * Memakai MomentStore, dialog edit, dan dialog konfirmasi hapus yang sudah ada.
 * [onChanged] dipanggil dengan momen terbaru, atau null jika fotonya dihapus.
 */
object MomentActions {

    private const val PERM_REQUEST = 4711

    fun showMenu(activity: Activity, anchor: View, moment: Moment, onChanged: (Moment?) -> Unit) {
        val menu = PopupMenu(activity, anchor)
        menu.menu.add(0, 1, 0, R.string.menu_edit_caption)
        menu.menu.add(0, 2, 1, R.string.menu_delete_caption)
        menu.menu.add(0, 3, 2, R.string.menu_delete_photo)
        menu.menu.add(0, 4, 3, R.string.menu_download)
        if (!moment.isGrid && (moment.source == MomentStore.SOURCE_CAMERA ||
                moment.source == MomentStore.SOURCE_COLOR_HUNT)
        ) {
            menu.menu.add(0, 7, 4, R.string.menu_change_audience)
        }
        if (moment.source == MomentStore.SOURCE_FRIENDS_HUNT) {
            menu.menu.add(
                0, 5, 4,
                if (moment.sharedToProfile) R.string.menu_unshare_profile else R.string.menu_share_profile
            )
            if (moment.roomCode.isNotBlank()) menu.menu.add(0, 6, 5, R.string.detail_view_results)
        }
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> editCaption(activity, moment, onChanged)
                2 -> deleteCaption(activity, moment, onChanged)
                3 -> confirmDelete(activity, moment, onChanged)
                4 -> download(activity, moment)
                5 -> toggleProfile(activity, moment, onChanged)
                6 -> activity.startActivity(
                    android.content.Intent(activity, HuntResultsActivity::class.java)
                        .putExtra(HuntResultsActivity.EXTRA_ROOM_CODE, moment.roomCode)
                )
                7 -> changeAudience(activity, moment, onChanged)
            }
            true
        }
        menu.show()
    }

    // ------------------------------------------------------------------
    // Caption
    // ------------------------------------------------------------------

    private fun editCaption(activity: Activity, moment: Moment, onChanged: (Moment?) -> Unit) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_edit_moment)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

        val etCaption = dialog.findViewById<EditText>(R.id.etEditCaption)
        etCaption.setText(moment.caption)

        dialog.findViewById<View>(R.id.btnEditCancel).setOnClickListener { dialog.dismiss() }
        dialog.findViewById<View>(R.id.btnEditSave).setOnClickListener {
            val newCaption = etCaption.text.toString().trim()
            if (MomentStore.updateCaption(moment, newCaption)) {
                resolvedCloudId(moment)?.let { SharedMomentRepository.updateCaption(it, newCaption) }
                MomentCloudBackup.updateCaption(moment, newCaption)
                Toast.makeText(activity, R.string.edit_saved, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                onChanged(moment.copy(caption = newCaption))
            } else {
                Toast.makeText(activity, R.string.edit_failed, Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
    }

    private fun deleteCaption(activity: Activity, moment: Moment, onChanged: (Moment?) -> Unit) {
        if (moment.caption.isBlank()) {
            Toast.makeText(activity, R.string.menu_caption_none, Toast.LENGTH_SHORT).show()
            return
        }
        if (MomentStore.updateCaption(moment, "")) {
            resolvedCloudId(moment)?.let { SharedMomentRepository.updateCaption(it, "") }
            MomentCloudBackup.updateCaption(moment, "")
            Toast.makeText(activity, R.string.menu_caption_deleted, Toast.LENGTH_SHORT).show()
            onChanged(moment.copy(caption = ""))
        } else {
            Toast.makeText(activity, R.string.edit_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------
    // Hapus foto (dengan konfirmasi)
    // ------------------------------------------------------------------

    private fun confirmDelete(activity: Activity, moment: Moment, onChanged: (Moment?) -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.detail_delete_title)
            .setMessage(R.string.detail_delete_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                if (MomentStore.delete(moment)) {
                    resolvedCloudId(moment)?.let { SharedMomentRepository.remove(it) }
                    MomentCloudBackup.delete(moment)
                    Toast.makeText(activity, R.string.detail_deleted, Toast.LENGTH_SHORT).show()
                    onChanged(null)
                } else {
                    Toast.makeText(activity, R.string.detail_delete_failed, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun resolvedCloudId(moment: Moment): String? =
        moment.cloudId.takeIf { it.isNotEmpty() }
            ?: if (moment.audience != ComposerActivity.AUDIENCE_ONLY_ME && !moment.isGrid) {
                SharedMomentRepository.cloudId(moment.photo)
            } else {
                null
            }

    private fun changeAudience(activity: Activity, moment: Moment, onChanged: (Moment?) -> Unit) {
        var chosenAudience = moment.audience
        var chosenIds = moment.allowedFriendIds
        var cancelled = false
        val dialog = AudienceSheet.show(
            activity,
            moment.audience,
            moment.allowedFriendIds,
            R.string.audience_sheet_title
        ) { aud, ids ->
            chosenAudience = aud
            chosenIds = ids
        }
        dialog.setOnCancelListener { cancelled = true }
        dialog.setOnDismissListener {
            if (cancelled || activity.isDestroyed) return@setOnDismissListener
            if (chosenAudience == moment.audience && chosenIds == moment.allowedFriendIds) {
                return@setOnDismissListener
            }

            val existingCloudId = resolvedCloudId(moment).orEmpty()
            SharedMomentRepository.syncAudience(
                photo = moment.photo,
                caption = moment.caption,
                audience = chosenAudience,
                allowed = chosenIds,
                createdAt = moment.createdAt,
                alreadyShared = existingCloudId.isNotEmpty()
            ) { result ->
                if (activity.isDestroyed) return@syncAudience
                result.onSuccess { newCloudId ->
                    MomentStore.updateSharing(moment, chosenAudience, chosenIds, newCloudId)
                    MomentCloudBackup.updateSharing(moment, chosenAudience, chosenIds, newCloudId)
                    Toast.makeText(activity, R.string.audience_updated, Toast.LENGTH_SHORT).show()
                    onChanged(
                        moment.copy(
                            audience = chosenAudience,
                            allowedFriendIds = chosenIds,
                            cloudId = newCloudId
                        )
                    )
                }.onFailure { err ->
                    val msg = if (err is IllegalArgumentException) {
                        R.string.friend_picker_none_selected
                    } else {
                        R.string.audience_update_failed
                    }
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Profile (khusus Friends Hunt)
    // ------------------------------------------------------------------

    private fun toggleProfile(activity: Activity, moment: Moment, onChanged: (Moment?) -> Unit) {
        val target = !moment.sharedToProfile
        if (MomentStore.setSharedToProfile(moment, target)) {
            MomentCloudBackup.updateSharedToProfile(moment, target)
            Toast.makeText(
                activity,
                if (target) R.string.menu_profile_shared else R.string.menu_profile_removed,
                Toast.LENGTH_SHORT
            ).show()
            onChanged(moment.copy(sharedToProfile = target))
        } else {
            Toast.makeText(activity, R.string.share_to_profile_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------
    // Download ke galeri (MediaStore; hasil grid = SATU gambar grid)
    // ------------------------------------------------------------------

    private fun download(activity: Activity, moment: Moment) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            activity.requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), PERM_REQUEST)
            Toast.makeText(activity, R.string.download_permission, Toast.LENGTH_LONG).show()
            return
        }
        val app = activity.applicationContext
        Thread {
            val stamp = System.currentTimeMillis()
            var saved = false
            if (moment.isGrid) {
                // Hasil Friends Hunt: satu gambar grid (bukan foto terpisah)
                val composed = composeGrid(app, moment)
                if (composed != null) {
                    saved = saveToGallery(app, composed, "KENCANA_Grid_$stamp.jpg")
                    composed.delete()
                }
            } else {
                saved = saveToGallery(app, moment.photo, "KENCANA_$stamp.jpg")
            }
            activity.runOnUiThread {
                Toast.makeText(
                    activity,
                    if (saved) (if (moment.isGrid) R.string.download_saved_grid else R.string.download_saved_one)
                    else R.string.download_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }.start()
    }

    /**
     * Susun semua foto hasil Friends Hunt menjadi SATU gambar dengan susunan yang sama seperti di aplikasi:
     * kolom mengikuti ukuran board (9 = 3x3, 12 = 3x4, 15 = 3x5), tiap foto 1:1 (di-crop tengah),
     * dengan jarak antar foto yang sama seperti tampilan grid. Tidak ada garis atau teks tambahan.
     * Kotak yang kosong digambar dengan warna kotak kosong di aplikasi. Hasil: file JPEG sementara.
     */
    private fun composeGrid(context: android.content.Context, moment: Moment): File? {
        val photos = moment.gridPhotos
        if (photos.isEmpty()) return null
        val cols = moment.gridColumns.coerceAtLeast(1)
        val rows = (photos.size + cols - 1) / cols
        val cell = 720
        val gap = 36
        return try {
            val out = Bitmap.createBitmap(
                cols * cell + (cols - 1) * gap,
                rows * cell + (rows - 1) * gap,
                Bitmap.Config.ARGB_8888
            )
            val canvas = Canvas(out)
            canvas.drawColor(context.getColor(R.color.surface_light))
            val emptyPaint = Paint().apply { color = context.getColor(R.color.surface_secondary) }
            val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)

            photos.forEachIndexed { i, file ->
                val left = (i % cols) * (cell + gap)
                val top = (i / cols) * (cell + gap)
                val dst = Rect(left, top, left + cell, top + cell)
                val src = file?.takeIf { it.exists() }?.let { decodeSampled(it, cell) }
                if (src == null) {
                    canvas.drawRect(dst, emptyPaint)
                } else {
                    val side = minOf(src.width, src.height)
                    val x = (src.width - side) / 2
                    val y = (src.height - side) / 2
                    canvas.drawBitmap(src, Rect(x, y, x + side, y + side), dst, bmpPaint)
                    src.recycle()
                }
            }

            val tmp = File(context.cacheDir, "grid_${System.currentTimeMillis()}.jpg")
            val ok = tmp.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            out.recycle()
            if (ok) tmp else null
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    private fun decodeSampled(file: File, target: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    private fun saveToGallery(context: android.content.Context, src: File, name: String): Boolean {
        if (!src.exists()) return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/KENCANA")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
                val ok = resolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { it.copyTo(out) }
                    true
                } ?: false
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                if (!ok) resolver.delete(uri, null, null)
                ok
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "KENCANA")
                dir.mkdirs()
                val dest = File(dir, name)
                src.copyTo(dest, overwrite = true)
                MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf("image/jpeg"), null)
                true
            }
        } catch (e: Exception) {
            false
        }
    }
}