package com.kencana.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SearchView
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.firebase.auth.FirebaseAuth
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : KencanaComponentActivity() {

    companion object {
        /** Dikirim setelah hasil Friends Hunt disimpan: buka tab Collection (filter Friends Hunt). */
        const val EXTRA_OPEN_COLLECTION = "extra_open_collection"

        private const val TAB_CAMERA = 0
        private const val TAB_HUNT = 1
        private const val TAB_COLLECTION = 2

        private const val KEY_TAB = "key_tab"
        private const val KEY_LENS = "key_lens"
        private const val KEY_FLASH = "key_flash"
    }

    private lateinit var rootLayout: LinearLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var collectionViewModel: CollectionViewModel

    private var currentTab = TAB_CAMERA
    private var isSyncingNav = false
    private var joinDialog: android.app.Dialog? = null
    private var huntDashboard: HuntDashboard? = null // [Dashboard Hunt]

    // --- State kamera ---
    private var cameraPage: View? = null
    private var friendMomentsStrip: FriendMomentsStrip? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var flashOn = false
    private var hasFlash = false
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var isCapturing = false
    private val ioExecutor = Executors.newSingleThreadExecutor()

    // --- State Collection ---
    private var collectionPage: View? = null
    private var shownMoments: List<Moment> = emptyList()
    private var refreshOnResume = false
    private var lastBuiltFilter = -1
    private var lastBuiltUsedColors: Set<String>? = null

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val page = cameraPage ?: return@registerForActivityResult
            if (currentTab != TAB_CAMERA) return@registerForActivityResult
            if (granted) startCamera(page) else showPermissionDenied(page)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Belum login: arahkan ke halaman masuk
        if (FirebaseAuth.getInstance().currentUser == null) {
            startActivity(Intent(this, AuthActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)

        rootLayout = findViewById(R.id.rootLayout)
        contentContainer = findViewById(R.id.contentContainer)
        bottomNav = findViewById(R.id.bottomNavigation)
        collectionViewModel = ViewModelProvider(this)[CollectionViewModel::class.java]

        // Pulihkan state saat layar diputar
        currentTab = savedInstanceState?.getInt(KEY_TAB, TAB_CAMERA) ?: TAB_CAMERA
        lensFacing = savedInstanceState?.getInt(KEY_LENS, CameraSelector.LENS_FACING_BACK)
            ?: CameraSelector.LENS_FACING_BACK
        flashOn = savedInstanceState?.getBoolean(KEY_FLASH, false) ?: false

        // Dibuka dari hasil Friends Hunt yang baru disimpan: langsung ke Collection
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_OPEN_COLLECTION, false)) {
            currentTab = TAB_COLLECTION
            collectionViewModel.setFilter(3)
            collectionViewModel.setColorKey(null)
        }

        collectionViewModel.uiState.observe(this) { state ->
            val page = collectionPage ?: return@observe
            if (currentTab == TAB_COLLECTION) {
                renderCollectionState(page, state)
            }
        }

        // Menu navigasi bawah (BottomNavigationView)
        bottomNav.setOnItemSelectedListener { item ->
            if (isSyncingNav) return@setOnItemSelectedListener true
            when (item.itemId) {
                R.id.nav_camera -> showTab(TAB_CAMERA)
                R.id.nav_hunt -> showTab(TAB_HUNT)
                R.id.nav_collection -> showTab(TAB_COLLECTION)
                else -> return@setOnItemSelectedListener false
            }
            true
        }

        showTab(currentTab)
    }

    override fun onResume() {
        super.onResume()
        huntDashboard?.start() // [Dashboard Hunt]
        // Kembali dari Composer: perbarui foto terakhir di thumbnail atas
        if (currentTab == TAB_CAMERA) {
            cameraPage?.let { loadLastThumb(it) }
            friendMomentsStrip?.start()
            renderFlash()
        }
        // Kembali dari halaman detail: muat ulang grid (foto mungkin dihapus / caption diubah)
        if (refreshOnResume) {
            refreshOnResume = false
            if (currentTab == TAB_COLLECTION) {
                collectionViewModel.load()
            }
        }
    }

    // [Dashboard Hunt]
    override fun onPause() {
        huntDashboard?.stop()
        friendMomentsStrip?.stop()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, currentTab)
        outState.putInt(KEY_LENS, lensFacing)
        outState.putBoolean(KEY_FLASH, flashOn)
    }

    override fun onDestroy() {
        huntDashboard?.stop() // [Dashboard Hunt]
        friendMomentsStrip?.stop()
        friendMomentsStrip = null
        joinDialog?.dismiss()
        joinDialog = null
        ioExecutor.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Navigasi
    // ------------------------------------------------------------------

    private fun showTab(tab: Int) {
        currentTab = tab

        // Lepas kamera saat meninggalkan tab Camera
        if (tab != TAB_CAMERA) releaseCamera()
        collectionPage = null
        lastBuiltFilter = -1
        lastBuiltUsedColors = null
        huntDashboard?.stop() // [Dashboard Hunt]
        huntDashboard = null

        contentContainer.removeAllViews()

        val layoutId = when (tab) {
            TAB_HUNT -> R.layout.page_hunt
            TAB_COLLECTION -> R.layout.page_collection
            else -> R.layout.page_camera
        }
        val page = LayoutInflater.from(this).inflate(layoutId, contentContainer, false)
        contentContainer.addView(page)

        val isCamera = tab == TAB_CAMERA
        rootLayout.setBackgroundResource(
            if (isCamera) R.drawable.cam_bg_gradient else R.drawable.bg_screen
        )
        applySystemBars(darkTop = isCamera)

        when (tab) {
            TAB_HUNT -> bindHunt(page)
            TAB_COLLECTION -> bindCollection(page)
            else -> bindCameraPage(page)
        }

        updateNavigation(tab)
    }

    /** Sinkronkan tab yang tersorot di menu bawah (tanpa memicu pemuatan halaman lagi). */
    private fun updateNavigation(selected: Int) {
        val itemId = when (selected) {
            TAB_HUNT -> R.id.nav_hunt
            TAB_COLLECTION -> R.id.nav_collection
            else -> R.id.nav_camera
        }
        if (bottomNav.selectedItemId != itemId) {
            isSyncingNav = true
            bottomNav.selectedItemId = itemId
            isSyncingNav = false
        }
    }

    // ------------------------------------------------------------------
    // Halaman Camera
    // ------------------------------------------------------------------

    private fun bindCameraPage(page: View) {
        cameraPage = page

        // Tombol Colour Hunt di kanan atas -> layar pilih warna Color Hunt
        page.findViewById<View>(R.id.btnColorHunt).setOnClickListener {
            startActivity(Intent(this, ColorHuntActivity::class.java))
        }

        // Ikon profil di kiri atas -> halaman Profil
        page.findViewById<View>(R.id.btnProfile).setOnClickListener {
            startActivity(Intent(this, ProfileActivity::class.java))
        }

        // Thumbnail di bagian atas: tampilkan foto terakhir, ketuk untuk membuka Collection
        page.findViewById<View>(R.id.btnGallery).setOnClickListener {
            bottomNav.selectedItemId = R.id.nav_collection
        }
        loadLastThumb(page)

        page.findViewById<View>(R.id.btnFlash).setOnClickListener { toggleFlash() }
        renderFlash()

        page.findViewById<View>(R.id.btnShutter).setOnClickListener { takePhoto() }
        page.findViewById<View>(R.id.btnSwitchCamera).setOnClickListener { flipCamera(page) }

        if (hasCameraPermission()) {
            startCamera(page)
        } else {
            showPermissionNeeded(page)
        }
        friendMomentsStrip?.stop()
        friendMomentsStrip = FriendMomentsStrip(this, page).also { it.start() }
    }

    /** Tampilkan foto terakhir di thumbnail; jika belum ada, tampilkan ikon galeri. */
    private fun loadLastThumb(page: View) {
        val thumb = page.findViewById<ImageView>(R.id.ivGalleryThumb)
        val icon = page.findViewById<View>(R.id.ivGalleryIcon)
        ioExecutor.execute {
            val latest = MomentStore.loadAll(this).firstOrNull()
            runOnUiThread {
                if (isDestroyed || cameraPage !== page) return@runOnUiThread
                if (latest != null) {
                    icon.visibility = View.GONE
                    thumb.visibility = View.VISIBLE
                    PhotoLoader.load(latest.photo.absolutePath, 160, thumb)
                } else {
                    thumb.visibility = View.GONE
                    icon.visibility = View.VISIBLE
                    MomentCloudBackup.restoreIfEmpty(this) { restored ->
                        if (restored && !isDestroyed && cameraPage === page) {
                            loadLastThumb(page)
                        }
                    }
                }
            }
        }
    }

    private fun hasCameraPermission(): Boolean =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    // --- Placeholder di dalam bingkai (izin / error) ---

    private fun showPlaceholder(
        page: View,
        titleRes: Int,
        descRes: Int,
        actionRes: Int? = null,
        onAction: (() -> Unit)? = null
    ) {
        page.findViewById<View>(R.id.cameraPlaceholder).visibility = View.VISIBLE
        page.findViewById<TextView>(R.id.placeholderTitle).setText(titleRes)
        page.findViewById<TextView>(R.id.placeholderDesc).setText(descRes)

        val action = page.findViewById<TextView>(R.id.btnPlaceholderAction)
        if (actionRes != null && onAction != null) {
            action.setText(actionRes)
            action.setOnClickListener { onAction() }
            action.visibility = View.VISIBLE
        } else {
            action.visibility = View.GONE
        }
    }

    private fun showPermissionNeeded(page: View) {
        showPlaceholder(
            page,
            R.string.camera_permission_title,
            R.string.camera_permission_desc,
            R.string.camera_allow
        ) { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) }
    }

    private fun showPermissionDenied(page: View) {
        // Jika sistem tidak lagi menampilkan dialog, arahkan ke pengaturan aplikasi
        val permanentlyDenied = !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        if (permanentlyDenied) {
            showPlaceholder(
                page,
                R.string.camera_permission_title,
                R.string.camera_permission_denied_desc,
                R.string.camera_open_settings
            ) { openAppSettings() }
        } else {
            showPermissionNeeded(page)
        }
    }

    private fun showCameraUnavailable(page: View) {
        showPlaceholder(page, R.string.camera_unavailable_title, R.string.camera_unavailable_desc)
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
        )
    }

    // --- CameraX ---

    private fun startCamera(page: View) {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            if (cameraPage !== page) return@addListener // halaman sudah diganti

            val provider = try {
                providerFuture.get()
            } catch (e: Exception) {
                showCameraUnavailable(page)
                return@addListener
            }
            cameraProvider = provider
            bindCameraUseCases(page, provider)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases(page: View, provider: ProcessCameraProvider) {
        val previewView = page.findViewById<PreviewView>(R.id.previewView)
        // COMPATIBLE (TextureView) agar sudut membulat ikut terpotong
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE

        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val available = try {
            provider.hasCamera(selector)
        } catch (e: Exception) {
            false
        }
        if (!available) {
            showCameraUnavailable(page)
            return
        }

        // Tunggu layout selesai agar ViewPort (1:1) sudah punya ukuran
        previewView.post {
            if (cameraPage !== page || !page.isAttachedToWindow) return@post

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
                provider.unbindAll()
                val bound = provider.bindToLifecycle(this, selector, group)
                imageCapture = capture
                camera = bound
                hasFlash = CameraFlash.isSupported(bound)
                renderFlash()
                // Terapkan lagi flash setiap kamera selesai dibuka (mis. kembali dari background)
                CameraFlash.watch(this, bound) { renderFlash() }
                page.findViewById<View>(R.id.cameraPlaceholder).visibility = View.GONE
            } catch (e: Exception) {
                imageCapture = null
                camera = null
                hasFlash = false
                renderFlash()
                showCameraUnavailable(page)
            }
        }
    }

    private fun flipCamera(page: View) {
        val provider = cameraProvider
        if (provider == null || !hasCameraPermission()) {
            Toast.makeText(this, R.string.camera_not_ready, Toast.LENGTH_SHORT).show()
            return
        }

        val newFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        val newSelector = CameraSelector.Builder().requireLensFacing(newFacing).build()
        val available = try {
            provider.hasCamera(newSelector)
        } catch (e: Exception) {
            false
        }

        if (!available) {
            Toast.makeText(this, R.string.camera_flip_unavailable, Toast.LENGTH_SHORT).show()
            return
        }

        lensFacing = newFacing
        bindCameraUseCases(page, provider)
    }

    private fun takePhoto() {
        val capture = imageCapture
        if (capture == null) {
            Toast.makeText(this, R.string.camera_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        if (isCapturing) return
        isCapturing = true

        // Foto disimpan di folder milik akun yang sedang login
        val dir = MomentStore.dir(this)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmssSSS", Locale.US).format(Date())
        val file = File(dir, "IMG_$stamp.jpg")

        // Kamera depan disimpan ter-mirror, seperti aplikasi kamera sosial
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
                    // Buka Photo Composer untuk foto yang baru diambil
                    startActivity(
                        Intent(this@MainActivity, ComposerActivity::class.java)
                            .putExtra(ComposerActivity.EXTRA_PHOTO_PATH, file.absolutePath)
                    )
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturing = false
                    file.delete()
                    Toast.makeText(this@MainActivity, R.string.photo_save_failed, Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun toggleFlash() {
        if (!hasFlash) {
            Toast.makeText(this, R.string.hg_flash_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        flashOn = !flashOn
        renderFlash()
    }

    /** Terapkan status flash ke kamera (lampu saat membidik + flash saat foto) dan ke ikon. */
    private fun renderFlash() {
        val active = CameraFlash.apply(camera, imageCapture, flashOn)
        val page = cameraPage ?: return
        page.findViewById<ImageView>(R.id.ivFlash)
            .setImageResource(if (active) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
        val button = page.findViewById<View>(R.id.btnFlash)
        button.alpha = if (hasFlash) 1f else 0.4f
        button.contentDescription =
            getString(if (active) R.string.hg_cd_flash_on else R.string.hg_cd_flash_off)
    }

    private fun releaseCamera() {
        friendMomentsStrip?.stop()
        friendMomentsStrip = null
        CameraFlash.unwatch(this, camera)
        camera = null
        hasFlash = false
        cameraProvider?.unbindAll()
        imageCapture = null
        cameraPage = null
        isCapturing = false
    }

    // ------------------------------------------------------------------
    // Halaman Hunt
    // ------------------------------------------------------------------

    private fun bindHunt(page: View) {
        // Sembilan warna kategori Color Hunt (warna tetap, tidak ikut tema)
        val dots = page.findViewById<LinearLayout>(R.id.colorDots)
        HuntColors.all.forEach { hunt ->
            val dot = View(this)
            val bg = getDrawable(R.drawable.bg_dot)!!.mutate() as GradientDrawable
            bg.setColor(getColor(hunt.color))
            dot.background = bg
            dot.layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(8)
            }
            dots.addView(dot)
        }

        // Kartu Color Hunt -> layar pilih warna
        page.findViewById<View>(R.id.cardColorHunt).setOnClickListener {
            startActivity(Intent(this, ColorHuntActivity::class.java))
        }

        // Kartu Friends Hunt -> layar Friends Hunt
        page.findViewById<View>(R.id.cardFriendsHunt).setOnClickListener {
            startActivity(Intent(this, FriendsHuntActivity::class.java))
        }

        // Create Room langsung ke pengaturan room
        page.findViewById<View>(R.id.btnCreateRoom).setOnClickListener {
            startActivity(Intent(this, RoomSetupActivity::class.java))
        }

        // Join Room langsung ke dialog kode room
        page.findViewById<View>(R.id.btnJoinRoom).setOnClickListener {
            joinDialog?.dismiss()
            joinDialog = JoinRoomDialog.show(this) { code ->
                startActivity(
                    Intent(this, RoomActivity::class.java)
                        .putExtra(RoomActivity.EXTRA_ROOM_CODE, code)
                )
            }
        }

        // [Dashboard Hunt] Empty state "belum ada Hunt aktif": pakai aksi Create/Join yang sama
        page.findViewById<View>(R.id.btnEmptyCreate).setOnClickListener {
            page.findViewById<View>(R.id.btnCreateRoom).performClick()
        }
        page.findViewById<View>(R.id.btnEmptyJoin).setOnClickListener {
            page.findViewById<View>(R.id.btnJoinRoom).performClick()
        }

        // [Dashboard Hunt] Hunt aktif, riwayat, ranking & statistik
        huntDashboard = HuntDashboard(this, page).also { it.start() }
    }

    // ------------------------------------------------------------------
    // Halaman Collection (MVVM + SearchView)
    // ------------------------------------------------------------------

    private fun bindCollection(page: View) {
        collectionPage = page

        val chips = listOf(
            page.findViewById<TextView>(R.id.chipAll),
            page.findViewById<TextView>(R.id.chipMoments),
            page.findViewById<TextView>(R.id.chipColorHunt),
            page.findViewById<TextView>(R.id.chipFriendsHunt)
        )
        chips.forEachIndexed { index, chip ->
            chip.setOnClickListener { collectionViewModel.setFilter(index) }
        }

        val searchView = page.findViewById<SearchView>(R.id.svCollection)
        val savedQuery = collectionViewModel.uiState.value?.searchQuery.orEmpty()
        if (searchView.query.toString() != savedQuery) {
            searchView.setQuery(savedQuery, false)
        }
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                collectionViewModel.setSearchQuery(query.orEmpty())
                searchView.clearFocus()
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                collectionViewModel.setSearchQuery(newText.orEmpty())
                return true
            }
        })

        val recycler = page.findViewById<RecyclerView>(R.id.rvMoments)
        recycler.layoutManager = GridLayoutManager(this, 3)
        recycler.adapter = MomentAdapter(
            onClick = { moment -> openDetail(moment) },
            onMore = { moment, anchor ->
                MomentActions.showMenu(this, anchor, moment) { collectionViewModel.load() }
            }
        )

        collectionViewModel.uiState.value?.let { renderCollectionState(page, it) }
        collectionViewModel.load()
    }

    private fun renderCollectionState(page: View, state: CollectionUiState) {
        val chips = listOf(
            page.findViewById<TextView>(R.id.chipAll),
            page.findViewById<TextView>(R.id.chipMoments),
            page.findViewById<TextView>(R.id.chipColorHunt),
            page.findViewById<TextView>(R.id.chipFriendsHunt)
        )
        chips.forEachIndexed { index, chip ->
            val selected = index == state.filter
            chip.setBackgroundResource(
                if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip
            )
            chip.setTextColor(
                getColor(if (selected) R.color.soft_white else R.color.primary_text)
            )
            chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }

        if (lastBuiltFilter != state.filter || lastBuiltUsedColors != state.usedColors) {
            buildColorFilterRow(page, state.filter, state.usedColors)
            lastBuiltFilter = state.filter
            lastBuiltUsedColors = state.usedColors
        }
        renderColorFilterRow(page, state.colorKey)
        page.findViewById<View>(R.id.colorFilterScroll).visibility =
            if (state.filter == 2 || state.filter == 3) View.VISIBLE else View.GONE

        page.findViewById<View>(R.id.collectionProgress).visibility =
            if (state.loaded) View.GONE else View.VISIBLE
        if (!state.loaded) return

        val recycler = page.findViewById<RecyclerView>(R.id.rvMoments)
        val emptyState = page.findViewById<View>(R.id.emptyState)
        shownMoments = state.filteredMoments
        (recycler.adapter as MomentAdapter).submit(state.filteredMoments)

        if (state.filteredMoments.isEmpty()) {
            val noPhotosAtAll = state.allMoments.isEmpty()
            val hasSearch = state.searchQuery.isNotBlank()
            page.findViewById<TextView>(R.id.tvEmptyTitle).setText(
                when {
                    noPhotosAtAll -> R.string.collection_empty_title
                    hasSearch -> R.string.collection_empty_search_title
                    else -> R.string.collection_empty_filter_title
                }
            )
            page.findViewById<TextView>(R.id.tvEmptyDesc).setText(
                when {
                    noPhotosAtAll -> R.string.collection_empty_desc
                    hasSearch -> R.string.collection_empty_search_desc
                    else -> R.string.collection_empty_filter_desc
                }
            )
            emptyState.visibility = View.VISIBLE
            recycler.visibility = View.GONE
        } else {
            emptyState.visibility = View.GONE
            recycler.visibility = View.VISIBLE
        }
    }

    /** Deretan pilihan warna untuk menyaring Collection: "Semua" + titik warna yang dipakai. */
    private fun buildColorFilterRow(page: View, filter: Int, used: Set<String>) {
        val row = page.findViewById<LinearLayout>(R.id.colorFilterRow)
        row.removeAllViews()

        if (filter == 2 || filter == 3) {
            val all = TextView(this).apply {
                tag = ""
                text = getString(R.string.filter_color_all)
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(16), 0, dp(16), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)
                ).apply { marginEnd = dp(10) }
                isClickable = true
                isFocusable = true
                setOnClickListener { collectionViewModel.setColorKey(null) }
            }
            row.addView(all)
        }

        HuntColors.all.filter { it.key in used }.forEach { hunt ->
            val dot = View(this).apply {
                tag = hunt.key
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                    marginEnd = dp(10)
                }
                contentDescription = getString(R.string.cd_color_tile, getString(hunt.name))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val current = collectionViewModel.uiState.value?.colorKey
                    collectionViewModel.setColorKey(if (current == hunt.key) null else hunt.key)
                }
            }
            row.addView(dot)
        }
    }

    private fun renderColorFilterRow(page: View, selectedColorKey: String?) {
        val row = page.findViewById<LinearLayout>(R.id.colorFilterRow)
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            val key = child.tag as? String ?: continue
            if (key.isEmpty()) {
                val selected = selectedColorKey == null
                child.setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
                (child as? TextView)?.apply {
                    setTextColor(getColor(if (selected) R.color.soft_white else R.color.primary_text))
                    setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                }
            } else {
                val hunt = HuntColors.find(key) ?: continue
                child.background = colorDot(hunt.color, key == selectedColorKey)
            }
        }
    }

    private fun colorDot(colorRes: Int, selected: Boolean): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(getColor(colorRes))
            setStroke(
                dp(if (selected) 3 else 1),
                getColor(if (selected) R.color.deep_forest else R.color.divider_color)
            )
        }

    private fun openDetail(moment: Moment) {
        refreshOnResume = true
        startActivity(
            Intent(this, DetailActivity::class.java)
                .putExtra(DetailActivity.EXTRA_PHOTO_PATH, moment.photo.absolutePath)
                .putExtra(
                    DetailActivity.EXTRA_PHOTO_PATHS,
                    shownMoments.map { it.photo.absolutePath }.toTypedArray()
                )
        )
    }

    // ------------------------------------------------------------------
    // Util
    // ------------------------------------------------------------------

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun applySystemBars(darkTop: Boolean) {
        window.statusBarColor = getColor(if (darkTop) R.color.cam_top else R.color.surface_light)
        window.navigationBarColor = getColor(R.color.card_surface)
        val night = ThemeManager.isNight(this)

        if (Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController ?: return
            val lightStatus = if (darkTop || night) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            controller.setSystemBarsAppearance(
                lightStatus, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            )
            val lightNav = if (night) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            controller.setSystemBarsAppearance(
                lightNav, WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        } else {
            applyLegacyFlags(darkTop)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyLegacyFlags(darkTop: Boolean) {
        var flags = window.decorView.systemUiVisibility
        val night = ThemeManager.isNight(this)
        flags = if (darkTop || night) {
            flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        } else {
            flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        if (Build.VERSION.SDK_INT >= 26) {
            flags = if (night) {
                flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            } else {
                flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
        window.decorView.systemUiVisibility = flags
    }
}