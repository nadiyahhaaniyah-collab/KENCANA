package com.kencana.app

import androidx.camera.core.Camera
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer

/**
 * Pengendali Flash bersama untuk semua kamera yang punya tombol Flash.
 * Flash ON = lampu senter menyala saat membidik (torch) DAN flash menyala saat foto diambil.
 * Flash OFF = keduanya mati. Jika kamera tidak punya lampu flash (mis. kamera depan),
 * semuanya diabaikan dengan aman tanpa error.
 */
object CameraFlash {

    /** True jika kamera yang sedang aktif punya unit flash. */
    fun isSupported(camera: Camera?): Boolean = try {
        camera?.cameraInfo?.hasFlashUnit() == true
    } catch (e: Exception) {
        false
    }

    /** Terapkan status flash. Mengembalikan true jika flash benar-benar aktif. */
    fun apply(camera: Camera?, capture: ImageCapture?, wantOn: Boolean): Boolean {
        val active = wantOn && isSupported(camera)
        try {
            capture?.flashMode = if (active) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        } catch (e: Exception) {
            // Abaikan: kamera sedang berganti
        }
        try {
            // Hasilnya (future) sengaja diabaikan; gagal berarti kamera belum/tidak aktif
            camera?.cameraControl?.enableTorch(active)
        } catch (e: Exception) {
            // Perangkat tidak mendukung torch
        }
        return active
    }

    /** Panggil [onOpen] setiap kamera selesai dibuka (termasuk setelah kembali dari background). */
    fun watch(owner: LifecycleOwner, camera: Camera, onOpen: () -> Unit) {
        try {
            camera.cameraInfo.cameraState.observe(owner, Observer<CameraState> { state ->
                if (state.type == CameraState.Type.OPEN) onOpen()
            })
        } catch (e: Exception) {
            // Tanpa pemantauan, flash tetap diterapkan saat dinyalakan
        }
    }

    fun unwatch(owner: LifecycleOwner, camera: Camera?) {
        try {
            camera?.cameraInfo?.cameraState?.removeObservers(owner)
        } catch (e: Exception) {
            // Abaikan
        }
    }
}