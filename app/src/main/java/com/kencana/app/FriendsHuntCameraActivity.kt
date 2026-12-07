package com.kencana.app

import android.Manifest
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import java.io.File

/**
 * Kamera Friends Hunt. Kamera tetap terbuka: setiap foto otomatis mengisi kotak aktif, lalu
 * pindah ke kotak kosong berikutnya, dengan indikator Kotak 4/9. Saat semua kotak terisi,
 * Preview grid terbuka. Dengan EXTRA_RETAKE_CELL, kamera hanya mengganti satu kotak lalu kembali.
 */
class FriendsHuntCameraActivity : KencanaComponentActivity() {

    companion object {
        const val EXTRA_ROOM_CODE = "extra_room_code"
        const val EXTRA_START_CELL = "extra_start_cell" // kotak awal (opsional)
        const val EXTRA_RETAKE_CELL = "extra_retake_cell" // ambil ulang satu kotak (dari Preview)
        private const val KEY_LENS = "key_lens"
        private const val KEY_FLASH = "key_flash"
        private const val KEY_CELL = "key_cell"
    }

    private lateinit var code: String
    private var uid = ""
    private var retakeCell = -1

    private var room: Room? = null
    private var entries: List<Entry> = emptyList()
    private var grid: LocalGrid? = null
    private var current = -1
    private var startCell = -1
    private var restoredCell = -1
    private var previewOpened = false
    private var roomListener: ListenerRegistration? = null
    private var entriesListener: ListenerRegistration? = null

    private lateinit var previewView: PreviewView
    private lateinit var cameraMessage: TextView
    private lateinit var cellScroll: HorizontalScrollView
    private lateinit var cellStrip: LinearLayout

    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashOn = false
    private var hasFlash = false
    private var isCapturing = false
    private var isReplacing = false
    private var activeDialog: Dialog? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else showMessage(R.string.hunt_camera_permission_needed)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val user = FirebaseAuth.getInstance().currentUser
        val extra = RoomRepository.normalizeCode(intent.getStringExtra(EXTRA_ROOM_CODE).orEmpty())
        if (user == null || !RoomRepository.isValidCode(extra)) {
            finish()
            return
        }
        code = extra
        uid = user.uid
        retakeCell = intent.getIntExtra(EXTRA_RETAKE_CELL, -1)
        startCell = intent.getIntExtra(EXTRA_START_CELL, -1)
        restoredCell = savedInstanceState?.getInt(KEY_CELL, -1) ?: -1

        setContentView(R.layout.activity_friends_camera)

        // Status bar gelap tetap di Light & Dark Mode
        window.statusBarColor = getColor(R.color.cam_bottom)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false

        lensFacing = savedInstanceState?.getInt(KEY_LENS, CameraSelector.LENS_FACING_BACK)
            ?: CameraSelector.LENS_FACING_BACK
        flashOn = savedInstanceState?.getBoolean(KEY_FLASH, false) ?: false

        previewView = findViewById(R.id.previewView)
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        cameraMessage = findViewById(R.id.tvCameraMessage)
        cellScroll = findViewById(R.id.cellScroll)
        cellStrip = findViewById(R.id.cellStrip)
        cellScroll.visibility = if (retakeCell >= 0) View.GONE else View.VISIBLE

        findViewById<TextView>(R.id.tvProgress).setText(R.string.fh_loading)
        findViewById<TextView>(R.id.tvHint).setText(R.string.fh_loading)
        renderFlash()

        findViewById<View>(R.id.btnClose).setOnClickListener { finish() }
        findViewById<View>(R.id.btnShutter).setOnClickListener { takePhoto() }
        findViewById<View>(R.id.btnSwitchCamera).setOnClickListener { flipCamera() }
        findViewById<View>(R.id.btnFlash).setOnClickListener { toggleFlash() }

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::code.isInitialized) return

        roomListener = RoomRepository.listen(
            code,
            onRoom = { r -> if (!isDestroyed) onRoom(r) },
            onError = { }
        )
        entriesListener = RoomRepository.listenEntries(
            code,
            onEntries = { list ->
                if (isDestroyed) return@listenEntries
                entries = list
                FriendsGridSync.updateEntries(code, list)
                onProgressChanged()
            },
            onError = { }
        )
    }

    override fun onResume() {
        super.onResume()
        // Kembali dari kamera ambil ulang / background: segarkan foto kotak dan terapkan lagi flash
        reloadGrid()
        render()
        renderFlash()
    }

    override fun onStop() {
        roomListener?.remove()
        roomListener = null
        entriesListener?.remove()
        entriesListener = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_LENS, lensFacing)
        outState.putBoolean(KEY_FLASH, flashOn)
        outState.putInt(KEY_CELL, current)
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Room dan progres
    // ------------------------------------------------------------------

    private fun onRoom(r: Room?) {
        when {
            r == null || r.status == RoomStatus.CANCELLED -> {
                Toast.makeText(this, R.string.rm_room_cancelled, Toast.LENGTH_LONG).show()
                finish()
                return
            }
            r.members.none { it.uid == uid } -> {
                finish()
                return
            }
            r.status == RoomStatus.COMPLETED -> {
                // Host mengakhiri permainan (atau waktu habis). Foto yang sudah tersimpan tidak dihapus.
                Toast.makeText(this, R.string.fh_game_ended, Toast.LENGTH_LONG).show()
                finish()
                return
            }
            r.status == RoomStatus.WAITING -> {
                Toast.makeText(this, R.string.fh_not_started, Toast.LENGTH_SHORT).show()
                finish()
                return
            }
        }
        val first = room == null
        room = r
        if (first) {
            val g = FriendsGridStore.load(this, code, r.size, r.mode.name)
            grid = g
            FriendsGridSync.retryPending(this, r, uid)
            current = when {
                retakeCell in 0 until r.size -> retakeCell
                restoredCell in 0 until r.size -> restoredCell
                startCell in 0 until r.size -> startCell
                else -> -1
            }
        }
        onProgressChanged()
    }

    private fun reloadGrid() {
        val r = room ?: return
        grid = FriendsGridStore.load(this, code, r.size, r.mode.name)
    }

    private fun remoteFilled(): Set<Int> {
        val r = room ?: return emptySet()
        return FriendsGridSync.remoteFilled(r, entries, uid)
    }

    private fun isFilled(index: Int): Boolean =
        grid?.hasPhoto(index) == true || index in remoteFilled()

    private fun filledCount(): Int {
        val r = room ?: return 0
        return (0 until r.size).count { isFilled(it) }
    }

    private fun nextEmpty(after: Int): Int {
        val r = room ?: return -1
        for (step in 1..r.size) {
            val i = (after + step + r.size) % r.size
            if (!isFilled(i)) return i
        }
        return -1
    }

    /** Dipanggil saat room, entry, atau grid lokal berubah: perbarui kotak aktif dan tampilan. */
    private fun onProgressChanged() {
        val r = room ?: return
        if (retakeCell < 0) {
            if (filledCount() >= r.size) {
                openPreview()
                return
            }
            if (current !in 0 until r.size || isFilled(current)) {
                current = nextEmpty(if (current in 0 until r.size) current else -1)
            }
        }
        render()
    }

    private fun openPreview() {
        if (previewOpened) return
        previewOpened = true
        Toast.makeText(this, R.string.fh_grid_full, Toast.LENGTH_SHORT).show()
        startActivity(
            Intent(this, GridPreviewActivity::class.java)
                .putExtra(GridPreviewActivity.EXTRA_ROOM_CODE, code)
        )
        finish()
    }

    // ------------------------------------------------------------------
    // Tampilan: progres, petunjuk, deretan kotak
    // ------------------------------------------------------------------

    /** Warna yang harus dicari untuk kotak [index] (ditentukan Host saat membuat room). */
    private fun targetOf(r: Room, index: Int): HuntColor? =
        r.tiles.getOrNull(index)?.let { HuntColors.find(it) }

    /** Tampilkan petunjuk dengan nama warna target dan titik warna di sampingnya. */
    private fun showTargetHint(r: Room, index: Int, retake: Boolean) {
        val tvHint = findViewById<TextView>(R.id.tvHint)
        val hunt = targetOf(r, index)
        if (hunt == null) {
            tvHint.text = getString(
                if (retake) R.string.fh_hint_retake_format else R.string.fh_hint_cell_format, index + 1
            )
            tvHint.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null)
            return
        }
        val name = getString(hunt.name)
        tvHint.text = getString(
            if (retake) R.string.fh_hint_retake_target_format else R.string.fh_hint_target_format,
            index + 1, name
        )
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(getColor(hunt.color))
            setStroke(dp(1), getColor(R.color.divider_color))
            setSize(dp(16), dp(16))
        }
        tvHint.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
        tvHint.compoundDrawablePadding = dp(8)
    }

    private fun render() {
        val r = room ?: return
        val tvProgress = findViewById<TextView>(R.id.tvProgress)
        val tvFilled = findViewById<TextView>(R.id.tvFilled)

        if (retakeCell >= 0) {
            tvProgress.text = getString(R.string.fh_progress_format, retakeCell + 1, r.size)
            tvFilled.text = ""
            showTargetHint(r, retakeCell, true)
            return
        }
        val shown = if (current in 0 until r.size) current + 1 else r.size
        tvProgress.text = getString(R.string.fh_progress_format, shown, r.size)
        tvFilled.text = getString(R.string.fh_filled_format, filledCount())
        showTargetHint(r, current, false)
        renderStrip(r)
    }

    private fun renderStrip(r: Room) {
        cellStrip.removeAllViews()
        val g = grid
        val remote = remoteFilled()
        val side = dp(44)

        for (i in 0 until r.size) {
            val photo = g?.let { FriendsGridStore.photoFile(this, code, it, i) }
            val filled = photo != null || i in remote
            val target = targetOf(r, i)

            val bg = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                // Kotak kosong memakai warna target-nya, supaya jelas warna apa yang dicari
                setColor(
                    getColor(
                        when {
                            filled -> R.color.forest_soft
                            target != null -> target.color
                            else -> R.color.surface_secondary
                        }
                    )
                )
                if (i == this@FriendsHuntCameraActivity.current) setStroke(dp(3), getColor(R.color.soft_white))
            }
            val cell = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(side, side).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
                background = bg
                clipToOutline = true
                alpha = if (i == current) 1f else 0.85f
                isClickable = true
                isFocusable = true
                contentDescription = target?.let {
                    getString(R.string.fh_cell_target_format, i + 1, getString(it.name))
                } ?: getString(R.string.hg_cd_cell_format, i + 1)
                setOnClickListener { selectCell(i) }
            }
            if (photo != null) {
                val thumb = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(side, side)
                }
                PhotoLoader.load(photo.absolutePath, 120, thumb)
                cell.addView(thumb)
            }
            cell.addView(TextView(this).apply {
                text = (i + 1).toString()
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(
                    getColor(
                        when {
                            filled -> R.color.soft_white
                            target != null -> if (target.darkText) R.color.hunt_dark_text else R.color.soft_white
                            else -> R.color.primary_text
                        }
                    )
                )
                if (photo != null) setBackgroundColor(0x66000000)
                setPadding(dp(5), dp(1), dp(5), dp(1))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.START
                )
            })
            cellStrip.addView(cell)
        }
        cellScroll.post {
            val x = (current * (side + dp(8))) - dp(80)
            cellScroll.smoothScrollTo(x.coerceAtLeast(0), 0)
        }
    }

    private fun selectCell(index: Int) {
        if (retakeCell >= 0 || index == current) return
        if (isFilled(index)) {
            // Kotak milik sendiri yang sudah terisi: tawarkan ambil ulang
            val r = room
            if (r != null && r.status == RoomStatus.ACTIVE && grid?.hasPhoto(index) == true) {
                confirmRetake(r, index)
            } else {
                Toast.makeText(this, R.string.fh_cell_filled, Toast.LENGTH_SHORT).show()
            }
            return
        }
        current = index
        render()
    }

    /** Ambil ulang satu kotak: kamera ambil-ulang dibuka di atas kamera ini, lalu kembali ke sini. */
    private fun confirmRetake(r: Room, index: Int) {
        val hunt = targetOf(r, index)
        val title = if (hunt != null) {
            getString(R.string.fh_cell_target_format, index + 1, getString(hunt.name))
        } else {
            getString(R.string.fh_cell_title_format, index + 1)
        }
        activeDialog?.dismiss()
        activeDialog = RetakeDialog.show(this, title) {
            startActivity(
                Intent(this, FriendsHuntCameraActivity::class.java)
                    .putExtra(EXTRA_ROOM_CODE, code)
                    .putExtra(EXTRA_RETAKE_CELL, index)
            )
        }
    }

    // ------------------------------------------------------------------
    // Flash
    // ------------------------------------------------------------------

    private fun toggleFlash() {
        if (!hasFlash) {
            Toast.makeText(this, R.string.hg_flash_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        flashOn = !flashOn
        renderFlash()
    }

    /**
     * Terapkan status flash ke kamera (lampu menyala saat membidik + flash saat foto) dan ke ikon.
     * Ikon redup jika kamera ini tidak punya flash.
     */
    private fun renderFlash() {
        val active = CameraFlash.apply(camera, imageCapture, flashOn)

        val icon = findViewById<ImageView>(R.id.ivFlash)
        icon.setImageResource(if (active) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
        icon.setColorFilter(getColor(if (active) R.color.dusty_rose else R.color.soft_white))

        val button = findViewById<View>(R.id.btnFlash)
        button.alpha = if (hasFlash) 1f else 0.4f
        button.contentDescription =
            getString(if (active) R.string.hg_cd_flash_on else R.string.hg_cd_flash_off)
    }

    // ------------------------------------------------------------------
    // CameraX
    // ------------------------------------------------------------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val p = try {
                future.get()
            } catch (e: Exception) {
                showMessage(R.string.camera_unavailable_desc)
                return@addListener
            }
            provider = p
            bindUseCases(p)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindUseCases(p: ProcessCameraProvider) {
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val available = try {
            p.hasCamera(selector)
        } catch (e: Exception) {
            false
        }
        if (!available) {
            showMessage(R.string.camera_unavailable_desc)
            return
        }

        previewView.post {
            if (isDestroyed || isFinishing) return@post

            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)

            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetRotation(previewView.display.rotation)
                .build()

            val group = UseCaseGroup.Builder()
                .addUseCase(preview)
                .addUseCase(capture)
                .apply { previewView.viewPort?.let { setViewPort(it) } } // hasil foto = 1:1
                .build()

            try {
                CameraFlash.unwatch(this, camera)
                p.unbindAll()
                val bound = p.bindToLifecycle(this, selector, group)
                camera = bound
                imageCapture = capture
                hasFlash = CameraFlash.isSupported(bound)
                renderFlash()
                // Terapkan lagi flash setiap kamera selesai dibuka (mis. setelah kembali dari background)
                CameraFlash.watch(this, bound) { renderFlash() }
                cameraMessage.visibility = View.GONE
            } catch (e: Exception) {
                imageCapture = null
                camera = null
                hasFlash = false
                renderFlash()
                showMessage(R.string.camera_unavailable_desc)
            }
        }
    }

    private fun flipCamera() {
        val p = provider
        if (p == null) {
            Toast.makeText(this, R.string.camera_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        val newFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        val available = try {
            p.hasCamera(CameraSelector.Builder().requireLensFacing(newFacing).build())
        } catch (e: Exception) {
            false
        }
        if (!available) {
            Toast.makeText(this, R.string.camera_flip_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        lensFacing = newFacing
        bindUseCases(p)
    }

    // ------------------------------------------------------------------
    // Ambil foto
    // ------------------------------------------------------------------

    private fun timeIsUp(r: Room): Boolean {
        if (!r.hasTimer) return false
        val start = r.startedAtMillis ?: return false
        return System.currentTimeMillis() - start >= r.durationMinutes * 60_000L
    }

    private fun takePhoto() {
        val r = room
        if (r == null) {
            Toast.makeText(this, R.string.fh_loading, Toast.LENGTH_SHORT).show()
            return
        }
        val capture = imageCapture
        if (capture == null) {
            Toast.makeText(this, R.string.camera_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        if (isCapturing || isReplacing) return
        if (timeIsUp(r)) {
            Toast.makeText(this, R.string.gm_tile_time_up, Toast.LENGTH_SHORT).show()
            return
        }
        val cell = current
        if (cell !in 0 until r.size) return
        if (retakeCell < 0 && isFilled(cell)) {
            onProgressChanged()
            return
        }
        isCapturing = true

        val file = FriendsGridStore.newPhotoFile(this, code, cell)
        val metadata = ImageCapture.Metadata().apply {
            isReversedHorizontal = lensFacing == CameraSelector.LENS_FACING_FRONT
        }
        val options = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()

        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    isCapturing = false
                    if (retakeCell >= 0) onRetakeShot(r, cell, file) else onShot(r, cell, file)
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturing = false
                    file.delete()
                    Toast.makeText(
                        this@FriendsHuntCameraActivity, R.string.photo_save_failed, Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    /** Foto baru: simpan ke kotak aktif, kirim di latar belakang, lalu langsung ke kotak berikutnya. */
    private fun onShot(r: Room, cell: Int, file: File) {
        val base = grid ?: FriendsGridStore.load(this, code, r.size, r.mode.name)
        val saved = FriendsGridStore.setCell(this, code, base, cell, file, false)
        if (saved == null) {
            file.delete()
            Toast.makeText(this, R.string.photo_save_failed, Toast.LENGTH_SHORT).show()
            return
        }
        grid = saved
        Toast.makeText(
            this, getString(R.string.fh_cell_saved_format, cell + 1), Toast.LENGTH_SHORT
        ).show()

        sendInBackground(r, cell)
        current = nextEmpty(cell)
        onProgressChanged()
    }

    private fun sendInBackground(r: Room, cell: Int) {
        val app = applicationContext
        FriendsGridSync.upload(app, r, uid, cell) { result ->
            when (result) {
                is SyncResult.Sent -> if (result.moved && !isDestroyed) {
                    Toast.makeText(
                        app, getString(R.string.fh_moved_format, result.cell + 1), Toast.LENGTH_LONG
                    ).show()
                }
                is SyncResult.NoFreeCell -> Toast.makeText(app, R.string.fh_no_free, Toast.LENGTH_LONG).show()
                is SyncResult.Ended -> Toast.makeText(app, R.string.fh_game_ended, Toast.LENGTH_LONG).show()
                is SyncResult.Pending -> Toast.makeText(app, R.string.fh_queued, Toast.LENGTH_SHORT).show()
            }
            if (!isDestroyed) {
                reloadGrid()
                onProgressChanged()
            }
        }
    }

    /** Retake satu kotak: foto lama tetap dipertahankan sampai foto baru berhasil dikirim. */
    private fun onRetakeShot(r: Room, cell: Int, file: File) {
        val entryId = RoomRepository.entryIdFor(r.mode, uid, cell)
        if (entries.none { it.id == entryId }) {
            // Foto lama belum pernah terkirim: perlakukan sebagai foto biasa untuk kotak ini
            val base = grid ?: FriendsGridStore.load(this, code, r.size, r.mode.name)
            val saved = FriendsGridStore.setCell(this, code, base, cell, file, false)
            if (saved == null) {
                file.delete()
                Toast.makeText(this, R.string.photo_save_failed, Toast.LENGTH_SHORT).show()
                return
            }
            grid = saved
            sendInBackground(r, cell)
            Toast.makeText(
                this, getString(R.string.fh_retake_done_format, cell + 1), Toast.LENGTH_SHORT
            ).show()
            finish()
            return
        }

        isReplacing = true
        Toast.makeText(this, R.string.fh_retaking, Toast.LENGTH_SHORT).show()
        FriendsGridSync.replace(this, r, cell, file) { result ->
            isReplacing = false
            if (isDestroyed) return@replace
            result.onSuccess {
                Toast.makeText(
                    this, getString(R.string.fh_retake_done_format, cell + 1), Toast.LENGTH_SHORT
                ).show()
                finish()
            }.onFailure {
                Toast.makeText(this, R.string.fh_retake_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun showMessage(resId: Int) {
        cameraMessage.setText(resId)
        cameraMessage.visibility = View.VISIBLE
    }
}