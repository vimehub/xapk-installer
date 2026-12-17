# XAPK Installer

Aplikasi Android untuk memasang file **.xapk** (ZIP berisi APK + file OBB game)
di HP. Tanpa iklan, tanpa internet, tanpa analytics.

- Paket: `id.vimehub.xapkinstaller`
- v1.5 (versionCode 6), minSdk 26 (Android 8.0), targetSdk 34
- Bahasa Indonesia
- Build tanpa Gradle: `build.sh` (aapt2 → javac → d8 → zipalign → apksigner,
  debug keystore), pola yang sama dengan PDF Viewer.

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

1. Install `XAPKInstaller-v1.5.apk` di HP.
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
# output: ~/workspace/your_files/xapk-installer/XAPKInstaller-v1.5.apk
```
## Download

- APK siap pakai: [releases/XAPKInstaller-v1.5.apk](releases/XAPKInstaller-v1.5.apk)
- SHA-256: `be5032eb6a1af692204467bec53c09bb6b058fccc4b253ad28cd79622a6c8b5e`
