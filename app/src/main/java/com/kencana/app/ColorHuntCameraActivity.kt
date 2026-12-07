package com.kencana.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.ImageView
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Kamera Colour Hunt: satu target warna, satu foto, lalu Preview (Ambil ulang / Simpan).
 * Tidak ada grid. Kamera Friends Hunt ada di FriendsHuntCameraActivity.
 */
class ColorHuntCameraActivity : KencanaComponentActivity() {

    companion object {
        const val EXTRA_COLOR_KEY = "extra_color_key"
        private const val KEY_LENS = "key_lens"
        private const val KEY_FLASH = "key_flash"
    }

    private lateinit var previewView: PreviewView
    private lateinit var cameraMessage: TextView
    private lateinit var target: HuntColor

    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashOn = false
    private var hasFlash = false
    private var isCapturing = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else showMessage(R.string.hunt_camera_permission_needed)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val hunt = HuntColors.find(intent.getStringExtra(EXTRA_COLOR_KEY))
        if (hunt == null) {
            finish()
            return
        }
        target = hunt

        setContentView(R.layout.activity_color_hunt_camera)

        // Status bar gelap tetap di Light & Dark Mode
        window.statusBarColor = getColor(R.color.cam_bottom)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false

        lensFacing = savedInstanceState?.getInt(KEY_LENS, CameraSelector.LENS_FACING_BACK)
            ?: CameraSelector.LENS_FACING_BACK
        flashOn = savedInstanceState?.getBoolean(KEY_FLASH, false) ?: false

        previewView = findViewById(R.id.previewView)
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        cameraMessage = findViewById(R.id.tvCameraMessage)

        bindTarget()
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

    override fun onResume() {
        super.onResume()
        // Kembali dari background: terapkan lagi status flash ke kamera
        renderFlash()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_LENS, lensFacing)
        outState.putBoolean(KEY_FLASH, flashOn)
    }

    private fun bindTarget() {
        val name = getString(target.name)
        findViewById<TextView>(R.id.tvTarget).text = getString(R.string.hunt_target_format, name)
        findViewById<TextView>(R.id.tvHint).text =
            getString(R.string.hunt_hint_format, name.lowercase())

        val dot = findViewById<View>(R.id.targetDot)
        val bg = ContextCompat.getDrawable(this, R.drawable.bg_dot)!!.mutate() as GradientDrawable
        bg.setColor(getColor(target.color))
        dot.background = bg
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

        // Tunggu layout selesai agar ViewPort (1:1) sudah punya ukuran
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
    // Ambil foto, lalu tampilkan preview (Ambil ulang / Simpan)
    // ------------------------------------------------------------------

    private fun takePhoto() {
        val capture = imageCapture
        if (capture == null) {
            Toast.makeText(this, R.string.camera_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        if (isCapturing) return
        isCapturing = true

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmssSSS", Locale.US).format(Date())
        val file = File(MomentStore.dir(this), "HUNT_${target.key}_$stamp.jpg")

        // Kamera depan disimpan ter-mirror, seperti kamera utama
        val metadata = ImageCapture.Metadata().apply {
            isReversedHorizontal = lensFacing == CameraSelector.LENS_FACING_FRONT
        }
        val options = ImageCapture.OutputFileOptions.Builder(file)
            .setMetadata(metadata)
            .build()

        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    isCapturing = false
                    startActivity(
                        Intent(this@ColorHuntCameraActivity, PreviewActivity::class.java)
                            .putExtra(PreviewActivity.EXTRA_PHOTO_PATH, file.absolutePath)
                            .putExtra(PreviewActivity.EXTRA_COLOR_KEY, target.key)
                    )
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturing = false
                    file.delete()
                    Toast.makeText(
                        this@ColorHuntCameraActivity,
                        R.string.photo_save_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    private fun showMessage(resId: Int) {
        cameraMessage.setText(resId)
        cameraMessage.visibility = View.VISIBLE
    }
}