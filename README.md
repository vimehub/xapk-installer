# XAPK Installer

Aplikasi Android untuk memasang file **.xapk** (ZIP berisi APK + file OBB game)
di HP. Tanpa iklan, tanpa internet, tanpa analytics.

- Paket: `id.vimehub.xapkinstaller`
- v1.6 (versionCode 7), minSdk 26 (Android 8.0), targetSdk 34
- Repo publik: https://github.com/vimehub/xapk-installer
- Bahasa Indonesia
- Build tanpa Gradle: `build.sh` (aapt2 → javac → d8 → zipalign → apksigner,
  debug keystore), pola yang sama dengan PDF Viewer.

## Download

- **v1.6 (terbaru):** `releases/XAPKInstaller-v1.6.apk` —
  SHA-256 `3a8ecc07abddda6629d4907e70242694fd7ddfeb549353be8e781ee338111a19`
- v1.5 (versi sebelumnya): `releases/XAPKInstaller-v1.5.apk`

## Perubahan v1.6 — belajar dari VInstall (open-source, GPLv3)

Referensi: https://github.com/vinstall/VInstall — dipelajari dari source
(clone di `~/workspace/vinstall-ref/`, HANYA referensi; pola ditulis ulang
sendiri, bukan salinan blok kode). Catatan studi lengkap:
`VINSTALL_STUDY.md`. Latar: user bilang "di github tuh banyak" — benar,
VInstall sudah jadi dan terbukti membaca XAPK yang sama (Racing Master
v0.32.0) dalam <5 menit. Yang diadopsi dari VInstall:

- **APK utama dipilih dari manifest, bukan yang terbesar.** v1.4/v1.5
  memakai APK terbesar sebagai base — padahal entri terbesar (mis.
  `patchassets.apk`) belum tentu APK utama dan belum tentu bisa dibaca
  PackageManager. v1.6 memilih base seperti `SplitInstaller.validateBaseApk`:
  manifest `split_apks` id `"base"` → entri `base.apk` → entri pertama
  yang bisa dibaca `getPackageArchiveInfo` → terbesar (fallback terakhir).
  Alasan pilihan ditampilkan di layar info. **Koreksi atribusi v1.5:**
  kegagalan v1.4 (`getPackageArchiveInfo` null tanpa exception) lebih
  mungkin disebabkan pemilihan base yang salah ini, BUKAN (hanya) jalur
  cache privat — VInstall memanggil `getPackageArchiveInfo` pada file di
  `cacheDir` internal dan jalan di HP user. Ekstraksi tetap di external
  cache (juga bisa dibaca sistem); perbaikan v1.6 berlaku di kedua
  hipotesis.
- **Manifest dibaca lengkap:** `split_apks` (urutan + base), `expansions`
  (tujuan salin OBB), `icon`, `name`; BOM di awal JSON dibuang dulu
  (VInstall: `trimStart('\uFEFF')`) supaya manifest tidak hilang diam-diam.
- **Urutan pasang: base dulu**, lalu urutan manifest, lalu sisanya
  (VInstall mengurutkan split base dulu).
- **Ikon aplikasi** ditampilkan di layar info — dari entri `icon` di
  manifest, fallback `icon.png`/`icon.webp` di XAPK.
- **Sesi PackageInstaller:** `setInstallReason(INSTALL_REASON_USER)`
  (API 26+), `session.setStagingProgress()` selama menulis,
  `session.abandon()` kalau ada error (tidak ada sesi yatim).
- **Cek minSdk** sebelum pasang (VInstall `validateBaseApk`): APK yang
  butuh Android lebih baru ditolak dengan pesan jelas.
- **Buffer salin 256 KB** (VInstall `FileUtil.BUFFER_SIZE`), bukan 64 KB.
- **OBB pakai `install_path` dari manifest** bila ada (VInstall);
  fallback tetap `Android/obb/<paket>/`.
- **Bersih-bersih:** file basi `apk-*.apk` dari run yang crash dihapus di
  awal scan (VInstall menghapus direktori ekstrak di awal).
- **Pesan error install diterjemahkan** dari kode `INSTALL_*` ke bahasa
  Indonesia (VInstall `parseInstallError`).
- Yang DIPERTAHANKAN dari v1.5 (lebih kuat dari VInstall): verifikasi
  magic/ukuran/CRC tiap APK; PASANG tetap aktif + peringatan bila
  `getPackageArchiveInfo` tetap null; ekstrak ke external cache.
- Harness VM `/tmp/xapk-test-v16/Harness.java`: 20/20 lolos (BOM, pilih
  base dari manifest, urutan pasang, minSdk, terjemahan error).
  `getPackageArchiveInfo` + sesi install tetap hanya bisa dibuktikan
  dari tes HP user.

## Perubahan v1.5 — APK diekstrak ke external cache + PASANG tidak lagi hard-block

- Penyebab kegagalan v1.4: `getPackageArchiveInfo` jalan di system_server,
  dan system_server TIDAK bisa membaca file di direktori privat aplikasi
  (`getCacheDir()` = /data/data/.../cache) — jadi PackageManager
  mengembalikan null tanpa exception untuk APK yang sebenarnya valid
  (terbukti: Vinstall membaca file XAPK yang sama dengan baik, Racing
  Master v0.32.0 + split APK). Mulai v1.5, APK hasil ekstraksi ditulis
  ke `getExternalCacheDir()` (penyimpanan eksternal khusus aplikasi,
  bisa dibaca sistem, tanpa izin storage); kalau external cache tidak
  tersedia, fallback ke cache internal dengan catatan di layar.
  `xapk-temp.xapk` tetap di cache internal (ZipFile bekerja dari mana
  saja — yang penting hanya APK yang dibaca PackageManager).
- Diagnostik di layar info sekarang lengkap: SEMUA entri APK (nama entri
  asli + ukuran + tersalin + magic + CRC, APK terbesar ditandai),
  lokasi ekstraksi, path yang dipakai `getPackageArchiveInfo`, dan
  hasilnya (OK / null tanpa exception / exception + pesan) — supaya satu
  screenshot menjawab masalah jalur atau memang file-nya.
- Kalau `getPackageArchiveInfo` tetap null di salinan external cache:
  TIDAK lagi hard-block. Tombol PASANG tetap aktif dengan baris
  peringatan ("versi tidak terbaca — coba pasang, kalau file-nya rusak
  installer sistem akan menolak"); nama paket diambil dari
  manifest.json / fallback nama file untuk OBB + hasil install.
  Alasannya: PackageInstaller membaca data sesi dari staging milik
  sistem, jadi kalau masalahnya cuma jalur, install akan berhasil;
  kalau file-nya memang rusak, installer menolak dengan kode parse
  yang jelas.
- Logika pemilihan direktori + format baris diagnostik diuji di VM
  (harness `/tmp/xapk-test-v15/Harness.java`, 7/7 lolos; cabang
  read-only tidak bisa diuji karena VM jalan sebagai root).
  `getPackageArchiveInfo` sendiri tidak bisa dibuktikan dari VM —
  tes HP yang menentukan.

## Perubahan v1.4 — perbaikan akar masalah

- Pembacaan ZIP diganti dari `ZipInputStream` (sequential) ke `ZipFile`
  (central directory). Terbukti di harness VM: entri STORED yang
  ukurannya hanya ada di central directory/descriptor dibaca 0 byte
  oleh `ZipInputStream` (itulah penyebab `INSTALL_PARSE_FAILED_NOT_APK`
  dan "Versi: -" di v1.0–v1.3), sedangkan `ZipFile` membaca semua
  varian (STORED+descriptor, STORED tanpa descriptor, Zip64, DEFLATED)
  penuh dengan ukuran/CRC/magic yang cocok — termasuk entri 64 MB.
- Karena `ZipFile` butuh `File`, XAPK disalin dulu dari SAF ke file
  temp di cache (dengan progres + cek ruang kosong; butuh ruang
  sekitar 2× ukuran file karena salinan XAPK + APK hasil ekstraksi).
  File temp dihapus setelah pemasangan + salin OBB selesai, atau saat
  file baru dipilih / scan gagal.
- Salin OBB juga pindah ke `ZipFile` (tujuan, waktu, dan izin tidak
  berubah) karena bug yang sama bisa membuat OBB 0 byte.
- Yang tidak berubah: PendingIntent status tetap `FLAG_MUTABLE`,
  penanganan "tidak ada status dari sistem", alur izin, UI bahasa
  Indonesia.

## Perubahan v1.3

- Diagnostik magic gagal: saat hasil ekstraksi bukan ZIP/APK, pesan
  sekarang memuat hex 16 byte pertama, method entri (STORED/DEFLATED),
  ukuran entri vs tersalin, CRC harapan vs terhitung, dan hasil pencarian
  signature `PK` di 4KB pertama (offset ketemu / tidak ditemukan) — supaya
  satu screenshot menjawab apakah isi entri memang bukan ZIP atau
  pembacaan stream yang meleset. Tetap berhenti, tidak mencoba skip byte.

## Perubahan v1.2

- APK diekstrak ke file temp + diverifikasi dulu (magic ZIP `PK`, ukuran
  tersalin vs ukuran entri, CRC, lalu `getPackageArchiveInfo`) sebelum
  dipasang; kalau tidak cocok, pemasangan berhenti dengan pesan yang
  menyebut angkanya (mis. "APK tersalin 1,2 GB dari 3,3 GB").
- Install mengalirkan file temp yang sudah terverifikasi ke sesi
  PackageInstaller dengan panjang asli (bukan -1) — tidak baca ulang
  stream SAF.
- Info file menampilkan blok verifikasi (ukuran entri, tersalin, magic,
  CRC, PackageManager); kalau versi tidak terdeteksi, alasannya
  ditampilkan, bukan "-".

## Perubahan v1.1

- PendingIntent status diganti `FLAG_MUTABLE` (sebelumnya `FLAG_IMMUTABLE`
  membuat sistem tidak bisa menempelkan EXTRA_STATUS, sehingga hasil
  install terbaca -999 dan dialog konfirmasi tidak muncul).

## Cara pakai di HP

1. Install `XAPKInstaller-v1.6.apk` di HP (dari `releases/`, atau dari halaman Releases).
2. Saat pertama dibuka, ketuk **Periksa Izin** dan aktifkan:
   - **Install aplikasi tak dikenal** — untuk XAPK Installer, supaya bisa
     memasang APK. (Wajib, kalau tidak, pemasangan tidak bisa jalan.)
   - **Akses semua file** — supaya bisa menyalin file OBB ke
     `Android/obb/<paket>/`. (Hanya dibutuhkan kalau XAPK berisi OBB;
     kalau XAPK tidak ada OBB, izin ini tidak diminta.)
3. Ketuk **Pilih File XAPK**, pilih file `.xapk` dari HP.
4. Aplikasi menampilkan info: nama paket, versi, daftar APK (utama + split)
   dan daftar OBB.
5. Ketuk **Pasang** → dialog konfirmasi pemasangan sistem Android muncul
   (normal, seperti memasang APK biasa) → ketuk **Pasang**.
6. Kalau pemasangan sukses dan ada OBB, OBB otomatis disalin ke
   `/sdcard/Android/obb/<paket>/`, lalu aplikasi bisa dibuka dari launcher.

## Catatan

- File XAPK disalin dulu ke cache sebagai file temp (karena `ZipFile`
  butuh `File`, bukan Uri SAF) — butuh ruang kosong sekitar 2× ukuran
  file (salinan XAPK + APK hasil ekstraksi). Aplikasi mengecek ruang
  kosong sebelum menyalin/mengekstrak dan memberi pesan jelas kalau
  kurang. File temp dihapus setelah pemasangan + salin OBB selesai.
- Nama paket diambil dari `manifest.json` di dalam XAPK (kalau ada), lalu
  dari nama file OBB, lalu dari info APK utama.
- APK split (base + split) dipasang dalam satu sesi PackageInstaller.
- Kalau izin "Akses semua file" ditolak padahal XAPK berisi OBB, aplikasi
  menawarkan pilihan "Lanjut Tanpa OBB" — tapi game yang butuh OBB tidak
  akan jalan sampai OBB disalin manual.
- Hasil pemasangan diterima lewat BroadcastReceiver (`InstallReceiver`);
  kalau pemasangan butuh konfirmasi user, receiver menjalankan Intent
  sistem (`STATUS_PENDING_USER_ACTION`).

## Build

```bash
cd ~/workspace/xapk-installer
./build.sh
# output: ~/workspace/your_files/xapk-installer/XAPKInstaller-v1.6.apk
```
