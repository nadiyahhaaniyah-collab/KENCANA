# KENCANA

> *Capture moments, share your world, and discover colors together.*

**KENCANA** adalah aplikasi Android berbasis Kotlin untuk mengabadikan momen foto harian (1:1), mengelola koleksi momen secara persisten (lokal & cloud), serta bermain tantangan **Color Hunt** dan **Friends Hunt** secara kolaboratif maupun kompetitif bersama teman menggunakan Firebase.

Proyek ini dibuat untuk memenuhi **Ujian Akhir Semester (UAS) Mata Kuliah Mobile Programming**.

---

## Identitas Mahasiswa

| Keterangan | Detail |
| --- | --- |
| **Nama** | Nadiyah Haaniyah Hasibuan |
| **NIM** | 240170188 |
| **Nama Aplikasi** | KENCANA (`com.kencana.app`) |
| **Versi Rilis** | `1.0.4` (`versionCode: 5`) |
| **Repository GitHub** | https://github.com/nadiyahhaaniyah-collab/KENCANA |
| **Download Signed APK** | [Unduh KENCANA v1.0.4 (`app-release.apk`)](https://github.com/nadiyahhaaniyah-collab/KENCANA/releases/download/v1.0.4/app-release.apk) |

---

## Fitur Utama

1. **Autentikasi Pengguna (Firebase Authentication)**
   - Registrasi akun baru dengan validasi nama, format email, dan kata sandi.
   - Login dengan sesi tersimpan otomatis sehingga tidak perlu login ulang saat aplikasi dibuka kembali.
   - Fitur **Lupa kata sandi?** pada halaman Login serta **Ubah kata sandi**, **Keluar (Logout)**, dan **Hapus Akun** (dengan verifikasi ulang kata sandi serta pembersihan data lokal & cloud) di halaman Pengaturan.
   - Pesan error yang informatif untuk kesalahan input maupun kendala jaringan.

2. **Kamera & Pengelolaan Data Momen (CRUD + Penyimpanan Persisten)**
   - **Create:** Ambil foto persegi (1:1) menggunakan **CameraX** (dilengkapi flash, ganti kamera depan/belakang, dan runtime permission `CAMERA`), tambahkan caption, dan atur audiens (*Hanya Saya*, *Semua Teman*, atau *Teman Tertentu*).
   - **Read:** Daftar momen ditampilkan di tab **Collection** menggunakan `RecyclerView` grid.
   - **Update:** Edit caption dan ubah audiens momen langsung dari menu aksi.
   - **Delete:** Hapus momen dengan dialog konfirmasi.
   - **Persistensi:** Setiap momen (`Moment`) disimpan secara lokal di `files/moments/<uid>` (foto `.jpg` + metadata `.json`) dan dicadangkan/disinkronkan ke **Cloud Firestore**.

3. **Pencarian & Filter Koleksi (MVVM)**
   - Pencarian real-time (`SearchView`) berdasarkan caption, nama warna, maupun kode room.
   - Filter kategori (*Semua*, *Momen Kamera*, *Color Hunt*, *Friends Hunt*) serta filter warna.
   - State UI lengkap (*loading*, *empty state*, dan hasil pencarian tidak ditemukan) dikelola melalui `CollectionViewModel`.

4. **Navigasi & Halaman Detail**
   - Navigasi utama menggunakan `BottomNavigationView` dengan 3 tab (*Camera*, *Hunt*, *Collection*).
   - Halaman **Detail** menampilkan foto penuh atau grid hasil hunt, metadata lengkap, dukungan swipe ke momen berikutnya/sebelumnya, serta menjaga state saat rotasi layar.

5. **Color Hunt & Friends Hunt (Room Multiplayer Firestore)**
   - **Color Hunt:** Tantangan memotret 9 kategori warna (`Hitam`, `Putih`, `Merah`, `Hijau`, `Kuning`, `Biru`, `Pink`, `Ungu`, `Oranye`).
   - **Friends Hunt:** Buat atau gabung room dengan kode 6 karakter dalam mode **Solo** maupun **Team** (*Shared Grid*) secara real-time via Firestore, lengkap dengan statistik, papan peringkat peserta, dan fitur *like*.

6. **Pertemanan, Profil, & Tema (Light / Dark Mode)**
   - Cari teman berdasarkan username, kirim/terima/tolak permintaan pertemanan, hapus teman (*unfriend*), dan lihat momen teman.
   - Sinkronisasi daftar riwayat Hunt yang dihapus ke akun Firestore agar statistik tetap konsisten lintas instalasi.
   - Pengaturan tema **Terang**, **Gelap (Dark Mode)**, atau **Ikuti Sistem** dengan palet warna Material 3.

---

## Teknologi yang Digunakan

| Komponen | Teknologi |
| --- | --- |
| **Bahasa** | Kotlin (`2.4.21`) |
| **UI** | XML Layouts, Material Components (`1.12.0`), ConstraintLayout (`2.2.0`), ViewBinding |
| **Arsitektur** | MVVM (`CollectionViewModel` + `LiveData`) & Repository/Store pattern |
| **Kamera** | AndroidX CameraX (`1.4.1`: `camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`) |
| **Backend & Auth** | Firebase Authentication & Cloud Firestore (`firebase-bom:33.7.0`) |
| **Min / Target SDK** | `minSdk 24` (Android 7.0) / `targetSdk 35` |

---

## Struktur Data

### 1. Penyimpanan Lokal (`MomentStore`)
Setiap momen disimpan sebagai pasangan file foto (`.jpg`) dan metadata (`.json`) pada direktori internal aplikasi per pengguna (`files/moments/<uid>`), dengan atribut antara lain:
- `source` (`camera_moment`, `color_hunt`, `friends_hunt`)
- `caption`
- `audience` (`only_me`, `all_friends`, `specific_friends`)
- `createdAt`
- `colorKey` & `cellColors`
- `roomCode`, `gridPhotos`, `gridCells`
- `sharedToProfile`, `allowedFriendIds`, `cloudId`

### 2. Koleksi Cloud Firestore (`firestore.rules`)
- `users/{userId}` — Profil pengguna publik, daftar riwayat Hunt tersembunyi (`hiddenRoomCodes`), & subkoleksi backup `moments/{momentId}/photos/{photoId}`
- `usernames/{name}` — Indeks keunikan username
- `friendships/{pairId}` — Relasi permintaan & status pertemanan dua arah (`pending`, `accepted`, `rejected`)
- `rooms/{code}` — Data room Friends Hunt beserta subkoleksi `entries`, `photos`, dan `likes`
- `sharedMoments/{momentId}` — Momen yang dibagikan ke teman sesuai pengaturan audiens

---

## Cara Menjalankan Proyek

1. **Instalasi langsung di Android (Signed APK):**
   - Unduh `app-release.apk` dari halaman [GitHub Releases](https://github.com/nadiyahhaaniyah-collab/KENCANA/releases/latest) dan pasang pada perangkat Android (minimal Android 7.0 / API 24).
2. **Build dari Source Code:**
   - Clone repository ini:
     ```bash
     git clone https://github.com/nadiyahhaaniyah-collab/KENCANA.git
     cd KENCANA
     ```
   - Pastikan aturan Firestore pada `firestore.rules` sudah di-deploy ke proyek Firebase Anda dan fitur *Email/Password Sign-In* aktif di Firebase Authentication.
   - Jalankan build debug:
     ```bash
     ./gradlew assembleDebug
     ```
