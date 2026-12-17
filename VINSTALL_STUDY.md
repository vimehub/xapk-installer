# Studi VInstall — referensi untuk XAPK Installer v1.6

Sumber: https://github.com/vinstall/VInstall (clone `~/workspace/vinstall-ref/`,
commit HEAD saat clone 18 Des 2026). Lisensi: **GNU GPL v3** — pola/ide yang
diadopsi di sini ditulis ulang sendiri (bukan salinan blok kode mentah);
file ini + komentar kode menyebut sumbernya.

## 1. Baca/urai XAPK + ekstrak split APK

- `installer/XapkInstaller.kt` — `install()` → `extractWithZipFile()`:
  salin Uri SAF ke file temp `cacheDir/xapk_extract_<nano>.xapk`, lalu
  `java.util.zip.ZipFile` (central directory). Entri `.apk`/`.obb`
  diekstrak ke `cacheDir/xapk_extract/` (**cache internal**). Buffer
  256 KB (`util/FileUtil.kt`, `BUFFER_SIZE = 256 * 1024`). TIDAK ada
  verifikasi magic/CRC — sekadar `copyTo`.
- `installer/XapkInstaller.kt` — `listSplits()`: cara yang sama (temp +
  `ZipFile`) untuk daftar split.
- `parser/XapkManifest.kt` — `XapkManifest` + `XapkManifestDeserializer`
  (Gson): `xapk_version`, `package_name`, `name`, `version_code`,
  `version_name`, `min_sdk_version`, `target_sdk_version`,
  `split_apks: [{file, id}]`, `expansions: [{file, install_path}]`,
  `icon`. Deserializer tahan angka-atau-string dan BOM.
- Manifest dibaca dengan `trimStart('\uFEFF')` (VInstall membuang BOM
  sebelum parse JSON — `XapkInstaller.kt` + `MetaDataReader.kt`).

## 2. Nama paket / versi / ikon

- `util/MetaDataReader.kt` — `readFromXapk()`: paket/versi/label dari
  **manifest.json dulu**; ikon dari entri `icon` di manifest (atau
  `icon.png`/`icon.webp`), fallback: ekstrak ikon dari APK utama via ZIP,
  fallback: ikon dari PackageManager.
- `util/MetaDataReader.kt` — `readApkFile()`: `getPackageArchiveInfo`
  dipanggil pada file APK hasil ekstraksi di **cacheDir internal**
  (`meta_xapk_base_*.apk`, `meta_*.apk`) — dan VInstall terbukti jalan di
  HP user. Ini melemahkan hipotesis v1.5 (cache privat tidak bisa dibaca
  system_server).
- `installer/SplitInstaller.kt` — `validateBaseApk()`: base = file bernama
  `base.apk`, kalau tidak ada = file pertama yang `getPackageArchiveInfo`
  -nya tidak null, kalau tidak ada = file pertama. Parse base HARUS
  berhasil; cek `minSdkVersion > device SDK` → error jelas.

## 3. Sesi PackageInstaller untuk split APK

- `installer/SplitInstaller.kt` — `installViaSession()`:
  `MODE_FULL_INSTALL`, `setInstallReason(INSTALL_REASON_USER)` (API 26+),
  tulis tiap APK `session.openWrite(nama, 0, len)` + `session.fsync(out)`,
  `session.setStagingProgress()` selama menulis, `SessionCallback`
  terdaftar untuk progres, PendingIntent `FLAG_UPDATE_CURRENT |
  FLAG_MUTABLE` ke `InstallResultReceiver`, `session.abandon()` kalau
  error, `commit()` → `close()`.
- `installer/XapkInstaller.kt` — urutan split: manifest `split_apks`
  diurutkan base dulu (`sortedBy { id == "base" ? 0 : 1 }`).
- Mode Root/Shizuku (`installViaRoot` / `installViaShizuku`, `pm
  install-create/write/commit`) TIDAK diadopsi — di luar scope (aplikasi
  ini mode Normal saja).

## 4. Lainnya

- `installer/SplitInstaller.kt` — `parseInstallError()`: memetakan kode
  `INSTALL_*` ke pesan yang ramah.
- `installer/XapkInstaller.kt` — bersih-bersih: direktori `xapk_extract`
  dihapus (`deleteRecursively()`) di awal install; file temp XAPK dihapus
  di `finally`.
- `installer/XapkInstaller.kt` — OBB/expansions: dari manifest, salin ke
  `Environment.getExternalStorageDirectory() + installPath` (bukan selalu
  `Android/obb/<paket>/`).
- `util/FileUtil.kt` — `openStream()` = `contentResolver.openInputStream`;
  `extractToCache()`; `getFileName`/`getFileSize` via `OpenableColumns`.

## Gap v1.5 vs VInstall (yang diperbaiki di v1.6)

| # | v1.5 | VInstall | v1.6 |
|---|---|---|---|
| 1 | APK utama = yang **terbesar** | APK utama dari manifest `split_apks` id `base` → `base.apk` → pertama yang bisa di-parse PM → pertama | Adopsi VInstall |
| 2 | `getPackageArchiveInfo` hanya pada APK terbesar; kalau null → peringatan | Validasi hanya base APK (+ cek minSdk) | Adopsi; tambah cek minSdk |
| 3 | Urutan pasang = urutan enumerasi ZipFile | Base dulu (urutan manifest) | Adopsi |
| 4 | Manifest: hanya paket/versi; `split_apks`/`expansions`/`icon` diabaikan; BOM tidak dibuang | Manifest lengkap + BOM dibuang | Adopsi |
| 5 | Tidak ada ikon aplikasi di layar | Ikon dari entri `icon` manifest | Adopsi |
| 6 | Tanpa `setInstallReason`, tanpa `setStagingProgress`, tanpa `session.abandon()` | Ada ketiganya | Adopsi |
| 7 | Buffer 64 KB | Buffer 256 KB | Adopsi |
| 8 | OBB selalu ke `Android/obb/<paket>/` | OBB pakai `install_path` manifest bila ada | Adopsi |
| 9 | File basi `apk-*.apk` dari run crash tidak dibersihkan | Direktori ekstrak dihapus di awal | Adopsi |
| 10 | Pesan error install mentah dari sistem | Kode `INSTALL_*` dipetakan ke pesan ramah | Adopsi (diterjemahkan) |
| — | Verifikasi magic/ukuran/CRC per APK (lebih ketat dari VInstall) | Tidak ada | DIPERTAHANKAN |
| — | Ekstrak ke external cache (hipotesis jalur v1.5) | Ekstrak ke cache internal | DIPERTAHANKAN (external cache tetap bisa dibaca PM; perbaikan utama v1.6 adalah pemilihan base, yang berlaku di kedua hipotesis) |
| — | PASANG tetap aktif + peringatan bila PM null | Hard-fail bila base tidak bisa di-parse | DIPERTAHANKAN (lebih lunak; vonis akhir dari installer sistem) |
