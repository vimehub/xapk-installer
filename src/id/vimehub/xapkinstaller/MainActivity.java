package id.vimehub.xapkinstaller;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * XAPK Installer — tanpa iklan, tanpa internet.
 * Pilih file .xapk (ZIP berisi APK + OBB), pasang APK-nya lewat
 * PackageInstaller bawaan Android, lalu salin file OBB ke
 * /sdcard/Android/obb/&lt;paket&gt;/.
 *
 * Alur: pilih file -> baca isi (pass 1) -> pasang APK (pass 2) ->
 * kalau pemasangan sukses, salin OBB (pass 3).
 */
public class MainActivity extends Activity {
    public static final String ACTION_INSTALL_RESULT =
            "id.vimehub.xapkinstaller.INSTALL_RESULT";
    public static final String ACTION_INSTALL_STATUS =
            "id.vimehub.xapkinstaller.INSTALL_STATUS";

    private static final int REQ_PICK = 1;
    private static final int REQ_UNKNOWN_SOURCES = 2;
    private static final int REQ_ALL_FILES = 3;
    private static final int REQ_WRITE_STORAGE = 4;
    private static final String PREFS = "xapkinstaller";
    private static final Pattern OBB_NAME =
            Pattern.compile("(main|patch)\\.(\\d+)\\.([\\w.]+)\\.obb",
                    Pattern.CASE_INSENSITIVE);
    // Buffer salin (pola VInstall, FileUtil.BUFFER_SIZE): 256 KB, bukan
    // 64 KB — file 3 GB jauh lebih cepat disalin dengan syscall lebih
    // sedikit.
    private static final int BUFFER_SIZE = 256 * 1024;

    private TextView permStatus;
    private TextView infoText;
    private TextView statusText;
    private ProgressBar progress;
    private Button btnInstall;
    private View emptyState;
    private View scrollInfo;
    private ImageView iconView;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Uri currentUri;
    private String currentName = "";
    private long currentSize = -1;
    // Salinan XAPK di cache — ZipFile butuh File, bukan Uri SAF.
    // Dibuat saat scan, dipakai sampai install + salin OBB selesai.
    private File xapkTempFile;
    private final List<EntryInfo> apkEntries = new ArrayList<EntryInfo>();
    private final List<EntryInfo> obbEntries = new ArrayList<EntryInfo>();
    private String packageName = "";
    private String versionName = "";
    private String appLabel = "";
    private long versionCode = -1;
    private boolean installing = false;
    // APK yang sudah diekstrak ke cache + terverifikasi (dipakai ulang
    // saat install, supaya tidak baca ulang stream SAF yang bisa
    // terpotong pada pembacaan kedua).
    private final List<VerifiedApk> verifiedApks = new ArrayList<VerifiedApk>();
    private String verifySummary = "";
    private String versionNote = "";
    // Hasil getPackageArchiveInfo (diagnostik v1.5): PackageManager
    // jalan di system_server dan tidak bisa membaca APK dari cache
    // internal privat — hasilnya dibedakan (null vs exception) supaya
    // screenshot menjawab masalah jalur atau memang file-nya.
    // CATATAN v1.6: hipotesis jalur ini belum terbukti — VInstall
    // memanggil getPackageArchiveInfo pada file di cacheDir internal
    // dan jalan di HP user (lihat VINSTALL_STUDY.md). Penyebab v1.4
    // yang lebih mungkin: APK utama dipilih dari yang TERBESAR,
    // padahal entri terbesar (mis. patchassets.apk) belum tentu APK
    // utama yang bisa dibaca PackageManager. v1.6 memperbaiki
    // pemilihan APK utama (manifest id "base" dulu) dan tetap memakai
    // external cache — perbaikan ini berlaku di kedua hipotesis.
    private String pmResultText = "";
    private String pmPathText = "";
    private boolean pmUnreadable = false;
    private String apkExtractDirLabel = "";
    // Manifest XAPK (pola VInstall, parser/XapkManifest.kt):
    // split_apks [{file, id}] — id "base" = APK utama; expansions
    // [{file, install_path}]; icon = nama entri ikon. Kosong bila
    // manifest tidak punya ketiganya.
    private final List<SplitEntry> manifestSplits = new ArrayList<SplitEntry>();
    private final List<ExpansionEntry> manifestExpansions = new ArrayList<ExpansionEntry>();
    private String manifestIcon = "";
    // APK utama yang dipilih + alasan pemilihannya (diagnostik).
    private String baseEntryName = "";
    private String baseSelectReason = "";
    private Bitmap appIconBitmap;

    private static class EntryInfo {
        final String name;
        final long size;
        EntryInfo(String name, long size) {
            this.name = name;
            this.size = size;
        }
    }

    /** Satu entri split_apks di manifest.json: {file, id}. */
    private static class SplitEntry {
        final String file;
        final String id;
        SplitEntry(String file, String id) {
            this.file = file;
            this.id = id;
        }
    }

    /** Satu entri expansions di manifest.json: {file, install_path}. */
    private static class ExpansionEntry {
        final String file;
        final String installPath;
        ExpansionEntry(String file, String installPath) {
            this.file = file;
            this.installPath = installPath;
        }
    }

    /** Satu file APK hasil ekstraksi + verifikasi. */
    private static class VerifiedApk {
        final String entryName;
        final File file;
        final long expectedSize; // ukuran entri, -1 bila tidak diketahui
        final long copied;       // byte yang benar-benar tersalin
        final Boolean crcOk;     // true/false, null bila CRC tidak tersedia
        final boolean magicOk;
        VerifiedApk(String entryName, File file, long expectedSize, long copied,
                Boolean crcOk, boolean magicOk) {
            this.entryName = entryName;
            this.file = file;
            this.expectedSize = expectedSize;
            this.copied = copied;
            this.crcOk = crcOk;
            this.magicOk = magicOk;
        }
    }

    private interface ProgressListener {
        void onProgress(long done, long total);
    }

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent.getBooleanExtra("no_status", false)) {
                installing = false;
                showProgress(false);
                btnInstall.setEnabled(true);
                setStatus(getString(R.string.install_no_status));
                return;
            }
            int status = intent.getIntExtra("status", -999);
            String msg = intent.getStringExtra("msg");
            handleInstallStatus(status, msg == null ? "" : msg);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        permStatus = findViewById(R.id.perm_status);
        infoText = findViewById(R.id.info_text);
        statusText = findViewById(R.id.status_text);
        progress = findViewById(R.id.progress);
        btnInstall = findViewById(R.id.btn_install);
        emptyState = findViewById(R.id.empty_state);
        scrollInfo = findViewById(R.id.scroll_info);
        iconView = findViewById(R.id.app_icon);

        View.OnClickListener pick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickXapk();
            }
        };
        findViewById(R.id.btn_pick).setOnClickListener(pick);
        findViewById(R.id.btn_pick_empty).setOnClickListener(pick);
        findViewById(R.id.btn_perm).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkPermissions(true);
            }
        });
        btnInstall.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onInstallClicked();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(statusReceiver, new IntentFilter(ACTION_INSTALL_STATUS));
        refreshPermStatus();
        consumePendingResult();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(statusReceiver);
        } catch (IllegalArgumentException ignored) {
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null
                && data.getData() != null) {
            scanXapk(data.getData());
        } else if (requestCode == REQ_UNKNOWN_SOURCES
                || requestCode == REQ_ALL_FILES) {
            refreshPermStatus();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
            int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_WRITE_STORAGE) {
            refreshPermStatus();
        }
    }

    // ---------- pemilihan file ----------

    private void pickXapk() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/zip", "application/octet-stream",
                "application/x-xapk", "application/vnd.android.package-archive"
        });
        startActivityForResult(Intent.createChooser(intent, getString(R.string.pick_xapk)),
                REQ_PICK);
    }

    // ---------- baca isi XAPK ----------

    private void scanXapk(final Uri uri) {
        setStatus(getString(R.string.scanning));
        showProgress(true);
        btnInstall.setEnabled(false);
        appIconBitmap = null;
        if (iconView != null) {
            iconView.setImageBitmap(null);
            iconView.setVisibility(View.GONE);
        }
        bg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    doScan(uri);
                } catch (final Exception e) {
                    cleanupTempFiles();
                    postStatus(getString(R.string.err_open, e.getMessage()));
                    postProgressVisible(false);
                }
            }
        });
    }

    private void doScan(Uri uri) throws Exception {
        currentUri = uri;
        apkEntries.clear();
        obbEntries.clear();
        manifestSplits.clear();
        manifestExpansions.clear();
        manifestIcon = "";
        baseEntryName = "";
        baseSelectReason = "";
        appIconBitmap = null;
        cleanupTempFiles();
        verifySummary = "";
        versionNote = "";
        packageName = "";
        versionName = "";
        appLabel = "";
        versionCode = -1;

        // Nama + ukuran file dari SAF.
        ContentResolver cr = getContentResolver();
        Cursor c = cr.query(uri, null, null, null, null);
        if (c != null) {
            try {
                int nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIdx = c.getColumnIndex(OpenableColumns.SIZE);
                if (c.moveToFirst()) {
                    if (nameIdx >= 0) currentName = c.getString(nameIdx);
                    if (sizeIdx >= 0) currentSize = c.getLong(sizeIdx);
                }
            } finally {
                c.close();
            }
        }
        if (currentName == null || currentName.isEmpty()) {
            currentName = uri.getLastPathSegment();
        }

        // Pass 1: daftar isi ZIP dari central directory. ZipInputStream
        // TIDAK dipakai lagi: dia percaya ukuran di local header, dan
        // untuk entri STORED yang ukurannya hanya ada di central
        // directory/descriptor dia membaca 0 byte (bug v1.0-v1.3).
        // ZipFile membaca ukuran/CRC dari central directory — benar
        // untuk STORED+descriptor maupun Zip64.
        String manifestJson = null;
        File xapk = ensureTempXapk();
        ZipFile zip = new ZipFile(xapk);
        try {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                long size = e.getSize();
                String lower = name.toLowerCase();
                if (lower.endsWith(".apk")) {
                    apkEntries.add(new EntryInfo(name, size));
                } else if (lower.endsWith(".obb")) {
                    obbEntries.add(new EntryInfo(name, size));
                } else if (name.endsWith("manifest.json")) {
                    InputStream is = zip.getInputStream(e);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    try {
                        copyStream(is, bos, null, 0);
                    } finally {
                        is.close();
                    }
                    manifestJson = bos.toString("UTF-8");
                }
            }
        } finally {
            zip.close();
        }

        // Ikon dari manifest (pola VInstall, MetaDataReader.readFromXapk):
        // entri icon yang disebut manifest, kalau tidak ada cari
        // icon.png / icon.webp di mana saja di XAPK. Kalau tidak ketemu,
        // biarkan kosong — label tetap dari PackageManager.
        {
            ZipFile zipIcon = new ZipFile(xapk);
            try {
                ZipEntry iconEntry = null;
                if (!manifestIcon.isEmpty()) {
                    iconEntry = zipIcon.getEntry(manifestIcon);
                    if (iconEntry == null) {
                        iconEntry = zipIcon.getEntry(baseName(manifestIcon));
                    }
                }
                if (iconEntry == null) {
                    Enumeration<? extends ZipEntry> en2 = zipIcon.entries();
                    while (en2.hasMoreElements()) {
                        ZipEntry e2 = en2.nextElement();
                        String n2 = e2.getName().toLowerCase();
                        if (!e2.isDirectory() && (n2.equals("icon.png")
                                || n2.equals("icon.webp")
                                || n2.endsWith("/icon.png")
                                || n2.endsWith("/icon.webp"))) {
                            iconEntry = e2;
                            break;
                        }
                    }
                }
                if (iconEntry != null) {
                    InputStream is = zipIcon.getInputStream(iconEntry);
                    try {
                        ByteArrayOutputStream bos =
                                new ByteArrayOutputStream();
                        copyStream(is, bos, null, 0);
                        byte[] bytes = bos.toByteArray();
                        appIconBitmap = BitmapFactory.decodeByteArray(
                                bytes, 0, bytes.length);
                    } finally {
                        is.close();
                    }
                }
            } catch (Exception ignored) {
            } finally {
                zipIcon.close();
            }
        }

        if (apkEntries.isEmpty()) {
            throw new IOException(getString(R.string.err_not_xapk));
        }

        // manifest.json APKPure: paket + versi paling bisa dipercaya.
        // Pola VInstall (parser/XapkManifest.kt): manifest bisa diawali
        // BOM — buang dulu, kalau tidak JSONObject gagal dan seluruh
        // manifest (paket/versi/split) hilang diam-diam. Selain paket
        // + versi, baca juga split_apks (urutan + APK utama),
        // expansions (tujuan salin OBB), icon, dan nama aplikasi.
        if (manifestJson != null) {
            manifestJson = stripBom(manifestJson);
            try {
                JSONObject j = new JSONObject(manifestJson);
                packageName = j.optString("package_name", "");
                if (packageName.isEmpty()) packageName = j.optString("packageName", "");
                versionName = j.optString("version_name", "");
                if (versionName.isEmpty()) versionName = j.optString("versionName", "");
                if (versionName.isEmpty()) versionName = j.optString("version", "");
                if (versionName.isEmpty()) versionName = j.optString("ver", "");
                if (j.has("version_code")) {
                    versionCode = j.optLong("version_code", -1);
                } else if (j.has("versionCode")) {
                    versionCode = j.optLong("versionCode", -1);
                }
                if (appLabel.isEmpty()) appLabel = j.optString("name", "");
                JSONArray splits = j.optJSONArray("split_apks");
                if (splits != null) {
                    for (int i = 0; i < splits.length(); i++) {
                        JSONObject s = splits.optJSONObject(i);
                        if (s == null) continue;
                        String f = s.optString("file", "");
                        String id = s.optString("id", "");
                        if (!f.isEmpty()) manifestSplits.add(new SplitEntry(f, id));
                    }
                }
                JSONArray exps = j.optJSONArray("expansions");
                if (exps != null) {
                    for (int i = 0; i < exps.length(); i++) {
                        JSONObject s = exps.optJSONObject(i);
                        if (s == null) continue;
                        String f = s.optString("file", "");
                        String p = s.optString("install_path", "");
                        if (p.isEmpty()) p = s.optString("installPath", "");
                        if (!f.isEmpty()) {
                            manifestExpansions.add(new ExpansionEntry(f, p));
                        }
                    }
                }
                manifestIcon = j.optString("icon", "");
            } catch (Exception ignored) {
            }
        }

        // Paket dari nama file OBB, kalau manifest tidak ada.
        if (packageName.isEmpty()) {
            for (EntryInfo o : obbEntries) {
                String p = parseObbPackage(o.name);
                if (p != null) {
                    packageName = p;
                    break;
                }
            }
        }

        // Pass 1b: ekstrak SEMUA APK ke file temp + verifikasi (magic,
        // ukuran, CRC, PackageManager). Kalau ada yang tidak cocok,
        // berhenti di sini dengan pesan yang menyebut angkanya — jangan
        // lanjut ke install dengan file yang rusak.
        List<VerifiedApk> verified = extractAndVerifyApks();
        verifiedApks.clear();
        verifiedApks.addAll(verified);
        if (verifiedApks.isEmpty()) {
            throw new IOException(getString(R.string.err_not_xapk));
        }
        // Pilih APK utama (base) — pola VInstall
        // (SplitInstaller.validateBaseApk). JANGAN pakai yang terbesar:
        // v1.4 gagal karena APK terbesar (mis. patchassets.apk) belum
        // tentu APK utama dan belum tentu bisa dibaca PackageManager,
        // padahal base APK-nya valid. Urutan: manifest id "base" ->
        // bernama base.apk -> pertama yang bisa dibaca PackageManager
        // -> terbesar (fallback terakhir).
        VerifiedApk baseApk = selectBaseApk(verifiedApks);
        baseEntryName = baseApk.entryName;
        EntryInfo base = null;
        for (EntryInfo a : apkEntries) {
            if (a.name.equals(baseApk.entryName)) { base = a; break; }
        }
        if (base == null) base = apkEntries.get(0);

        boolean manifestHasVersion = !versionName.isEmpty();
        PackageInfo pi = null;
        String pmError = "";
        String pmPath = baseApk.file.getAbsolutePath();
        try {
            pi = getPackageManager().getPackageArchiveInfo(pmPath, 0);
            if (pi == null) {
                pi = getPackageManager().getPackageArchiveInfo(
                        pmPath, PackageManager.GET_META_DATA);
            }
        } catch (Exception ex) {
            pmError = ex.getMessage() == null ? ex.toString() : ex.getMessage();
        }
        pmPathText = pmPath;
        if (pi != null) {
            pmUnreadable = false;
            pmResultText = "OK";
            if (packageName.isEmpty()) packageName = pi.packageName;
            if (versionName.isEmpty() && pi.versionName != null) {
                versionName = pi.versionName;
            }
            if (versionCode < 0) versionCode = pi.versionCode;
            if (pi.applicationInfo != null) {
                pi.applicationInfo.sourceDir = baseApk.file.getAbsolutePath();
                pi.applicationInfo.publicSourceDir = baseApk.file.getAbsolutePath();
                CharSequence label = pi.applicationInfo.loadLabel(getPackageManager());
                if (label != null) appLabel = label.toString();
                // Cek minSdk (pola VInstall, validateBaseApk): APK yang
                // butuh Android lebih baru dari HP ini tidak akan bisa
                // dipasang — beri tahu langsung, jangan sampai ke sesi.
                int minSdk = pi.applicationInfo.minSdkVersion;
                if (minSdkBlocks(minSdk, Build.VERSION.SDK_INT)) {
                    throw new IOException(getString(R.string.err_minsdk,
                            minSdk, Build.VERSION.SDK_INT));
                }
            }
        } else {
            // v1.5: JANGAN hard-block. APK lolos verifikasi ZIP tapi
            // PackageManager mengembalikan null — penyebabnya bisa
            // jalur (system_server tidak bisa membaca cache privat)
            // atau memang APK-nya bukan APK valid. Biarkan tombol
            // PASANG aktif dengan peringatan: PackageInstaller
            // membaca data sesi dari staging milik sistem, jadi kalau
            // masalahnya cuma jalur, install akan berhasil; kalau
            // file-nya memang rusak, installer akan menolak dengan
            // kode parse yang jelas — itu vonis yang kita butuhkan.
            pmUnreadable = true;
            pmResultText = pmError.isEmpty()
                    ? "null (tanpa exception)"
                    : "exception: " + pmError;
        }
        if (versionName.isEmpty()) {
            versionNote = manifestHasVersion
                    ? "PackageManager tidak mengembalikan versi"
                    : "manifest.json tidak berisi versi dan PackageManager "
                            + "tidak mengembalikan versi";
        } else {
            versionNote = "";
        }
        verifySummary = buildVerifySummary(verifiedApks, baseApk);
        if (packageName.isEmpty()) {
            String b = baseName(base.name);
            if (b.toLowerCase().endsWith(".apk")) b = b.substring(0, b.length() - 4);
            packageName = b;
        }

        final String info = buildInfoText(base);
        ui.post(new Runnable() {
            @Override
            public void run() {
                infoText.setText(info);
                if (appIconBitmap != null && iconView != null) {
                    iconView.setImageBitmap(appIconBitmap);
                    iconView.setVisibility(View.VISIBLE);
                }
                emptyState.setVisibility(View.GONE);
                scrollInfo.setVisibility(View.VISIBLE);
                btnInstall.setEnabled(true);
                setStatus("");
                showProgress(false);
                refreshPermStatus();
            }
        });
    }

    /**
     * Salin XAPK dari Uri SAF ke file temp di cache. ZipFile butuh File,
     * bukan Uri — dan salinan lokal ini yang membuat pembacaan ZIP
     * (central directory) bisa dipakai. Cek ruang kosong dulu; hapus
     * salinan sebagian bila gagal.
     */
    private File copyToTempFile(Uri uri) throws IOException {
        File tmp = new File(getCacheDir(), "xapk-temp.xapk");
        if (currentSize > 0) {
            long usable = getCacheDir().getUsableSpace();
            long need = currentSize + 100L * 1024 * 1024;
            if (usable < need) {
                throw new IOException(getString(R.string.err_no_space,
                        fmtSize(need), fmtSize(usable)));
            }
        }
        postStatus(getString(R.string.copying_xapk));
        setProgressPct(0);
        ContentResolver cr = getContentResolver();
        InputStream in = new BufferedInputStream(cr.openInputStream(uri));
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[BUFFER_SIZE];
                long done = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                    done += n;
                    if (currentSize > 0) {
                        setProgressPct((int) (done * 100 / currentSize));
                    }
                }
                if (currentSize > 0 && done != currentSize) {
                    throw new IOException("File XAPK tersalin "
                            + fmtSize(done) + " dari " + fmtSize(currentSize)
                            + " — file mungkin tidak lengkap.");
                }
            } finally {
                fos.close();
            }
        } catch (IOException ex) {
            tmp.delete();
            throw ex;
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
        return tmp;
    }

    /** Pastikan salinan temp XAPK ada (salin ulang dari SAF bila hilang). */
    private File ensureTempXapk() throws IOException {
        if (xapkTempFile != null && xapkTempFile.exists()
                && (currentSize < 0
                        || xapkTempFile.length() == currentSize)) {
            return xapkTempFile;
        }
        if (currentUri == null) {
            throw new IOException(getString(R.string.err_temp_lost));
        }
        xapkTempFile = copyToTempFile(currentUri);
        return xapkTempFile;
    }

    /** Hapus salinan temp XAPK + file APK temp hasil ekstraksi. */
    private void cleanupTempFiles() {
        if (xapkTempFile != null) {
            xapkTempFile.delete();
            xapkTempFile = null;
        }
        for (VerifiedApk v : verifiedApks) {
            if (v.file != null) v.file.delete();
        }
        verifiedApks.clear();
        // Bersihkan juga file sisa dari run sebelumnya yang crash
        // (pola VInstall: direktori ekstrak dihapus di awal) — supaya
        // file basi tidak dikira hasil scan baru.
        File dir = getApkExtractDir();
        File[] stale = dir.listFiles();
        if (stale != null) {
            for (File f : stale) {
                if (f.getName().startsWith("apk-")
                        && f.getName().endsWith(".apk")) {
                    f.delete();
                }
            }
        }
        new File(getCacheDir(), "xapk-temp.xapk").delete();
    }

    /**
     * Pilih direktori ekstraksi APK. getPackageArchiveInfo jalan di
     * system_server, dan system_server TIDAK bisa membaca file di
     * direktori privat aplikasi (/data/data/.../cache) — karena itu
     * v1.4 gagal membaca APK dari cache internal. External cache
     * (penyimpanan eksternal khusus aplikasi, tidak butuh izin
     * storage) bisa dibaca sistem. Kalau tidak tersedia, fallback ke
     * cache internal. Dipisah jadi static supaya logikanya bisa diuji
     * di VM.
     */
    private static File chooseExtractDir(File extCache, File internalCache) {
        if (extCache != null) {
            if (!extCache.exists()) extCache.mkdirs();
            if (extCache.exists() && extCache.canWrite()) return extCache;
        }
        return internalCache;
    }

    /** Direktori ekstraksi APK + label untuk diagnostik di layar. */
    private File getApkExtractDir() {
        File ext = getExternalCacheDir();
        File chosen = chooseExtractDir(ext, getCacheDir());
        if (ext != null && chosen == ext) {
            apkExtractDirLabel = "external cache (" + chosen.getAbsolutePath()
                    + ")";
        } else {
            apkExtractDirLabel = "cache internal ("
                    + chosen.getAbsolutePath()
                    + ") — fallback, external cache tidak tersedia";
        }
        return chosen;
    }

    /**
     * Ekstrak semua entri .apk dari XAPK ke file temp di external cache
     * (fallback cache internal), dengan verifikasi tiap file: magic
     * ZIP, ukuran tersalin vs ukuran entri, dan CRC bila tersedia.
     * Lempar IOException dengan angka yang jelas bila ada yang tidak
     * cocok — pemanggil harus berhenti, bukan lanjut memasang file
     * yang rusak.
     */
    private List<VerifiedApk> extractAndVerifyApks() throws Exception {
        List<VerifiedApk> out = new ArrayList<VerifiedApk>();
        File xapk = ensureTempXapk();
        ZipFile zip = new ZipFile(xapk);
        try {
            // Cek ruang untuk ekstraksi APK (jumlah ukuran entri APK).
            long needExtract = 0;
            Enumeration<? extends ZipEntry> en0 = zip.entries();
            while (en0.hasMoreElements()) {
                ZipEntry e0 = en0.nextElement();
                if (e0.getName().toLowerCase().endsWith(".apk")
                        && e0.getSize() > 0) {
                    needExtract += e0.getSize();
                }
            }
            File extractDir = getApkExtractDir();
            if (needExtract > 0) {
                long usable = extractDir.getUsableSpace();
                long need = needExtract + 50L * 1024 * 1024;
                if (usable < need) {
                    throw new IOException(getString(R.string.err_no_space_extract,
                            fmtSize(need), fmtSize(usable)));
                }
            }
            int idx = 0;
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (!name.toLowerCase().endsWith(".apk")) continue;
                final String entryName = name;
                long sizeBefore = e.getSize();
                long crcBefore = e.getCrc();
                File tmp = new File(extractDir, "apk-" + idx + ".apk");
                postStatus(getString(R.string.verify_apk, baseName(entryName)));
                CopyResult copyRes;
                InputStream is = null;
                try {
                    is = zip.getInputStream(e);
                    FileOutputStream fos = new FileOutputStream(tmp);
                    try {
                        copyRes = copyStreamVerified(is, fos, e,
                                new ProgressListener() {
                                    @Override
                                    public void onProgress(long d, long t) {
                                        if (t > 0) {
                                            setProgressPct((int) (d * 100 / t));
                                        }
                                    }
                                });
                    } finally {
                        fos.close();
                    }
                } catch (IOException ex) {
                    throw new IOException("[" + baseName(entryName) + "] "
                            + ex.getMessage());
                } finally {
                    if (is != null) {
                        try {
                            is.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
                long copied = copyRes.copied;
                long crcComputed = copyRes.crc;
                // Nilai ukuran/CRC sesudah entri selesai dibaca (untuk
                // entri dengan data descriptor, nilainya baru ada di
                // sini); copyStreamVerified sudah memeriksa keduanya.
                // Dengan ZipFile nilainya sudah benar dari central
                // directory sejak awal.
                long sizeAfter = e.getSize();
                long crcAfter = e.getCrc();
                long expectedSize = sizeAfter >= 0 ? sizeAfter
                        : (sizeBefore >= 0 ? sizeBefore : -1);
                long expectedCrc = crcAfter >= 0 ? crcAfter : crcBefore;
                Boolean crcOk = (crcAfter >= 0 || crcBefore >= 0)
                        ? Boolean.TRUE : null;
                checkZipMagicDiag(tmp, e, expectedSize, expectedCrc,
                        copied, crcComputed);
                out.add(new VerifiedApk(entryName, tmp, expectedSize,
                        copied, crcOk, true));
                idx++;
            }
        } finally {
            zip.close();
        }
        return out;
    }

    // ---------- pola VInstall (lihat VINSTALL_STUDY.md) ----------

    /** Buang BOM di awal teks (VInstall: trimStart('\uFEFF')). */
    static String stripBom(String s) {
        if (s == null) return "";
        return s.startsWith("\uFEFF") ? s.substring(1) : s;
    }

    /** File entri split_apks dengan id "base", atau null. */
    static String findManifestBaseFile(List<SplitEntry> splits) {
        for (SplitEntry s : splits) {
            if ("base".equalsIgnoreCase(s.id)) return s.file;
        }
        return null;
    }

    /** Urutan split dari manifest, base dulu (VInstall: sortedBy base=0). */
    static List<String> manifestSplitOrder(List<SplitEntry> splits) {
        List<String> order = new ArrayList<String>();
        String base = findManifestBaseFile(splits);
        if (base != null) order.add(baseName(base));
        for (SplitEntry s : splits) {
            String b = baseName(s.file);
            if (!order.contains(b)) order.add(b);
        }
        return order;
    }

    /** Urutan pasang: APK utama dulu, lalu urutan manifest, lalu sisanya. */
    static List<String> orderInstallNames(List<String> entryBasenames,
            List<String> manifestOrder, String baseBasename) {
        List<String> out = new ArrayList<String>();
        if (baseBasename != null && entryBasenames.contains(baseBasename)) {
            out.add(baseBasename);
        }
        for (String m : manifestOrder) {
            if (entryBasenames.contains(m) && !out.contains(m)) out.add(m);
        }
        for (String n : entryBasenames) {
            if (!out.contains(n)) out.add(n);
        }
        return out;
    }

    /** minSdk APK melebihi Android HP ini. */
    static boolean minSdkBlocks(int minSdk, int deviceSdk) {
        return minSdk > 0 && minSdk > deviceSdk;
    }

    /**
     * Petakan kode error INSTALL_* dari sistem ke bahasa Indonesia
     * (pola VInstall, SplitInstaller.parseInstallError — diterjemahkan
     * dan dipangkas ke kode yang umum dari PackageInstaller).
     */
    static String friendlyInstallError(String msg) {
        if (msg == null) return "";
        if (msg.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")) {
            return "Ruang penyimpanan HP tidak cukup.";
        }
        if (msg.contains("INSTALL_FAILED_VERSION_DOWNGRADE")) {
            return "Versi ini lebih lama dari aplikasi yang sudah terpasang.";
        }
        if (msg.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) {
            return "Tanda tangan APK berbeda dengan aplikasi yang sudah terpasang — copot dulu yang lama.";
        }
        if (msg.contains("INSTALL_FAILED_ALREADY_EXISTS")) {
            return "Aplikasi sudah terpasang dengan tanda tangan berbeda.";
        }
        if (msg.contains("INSTALL_PARSE_FAILED_NO_CERTIFICATES")) {
            return "APK tidak ditandatangani.";
        }
        if (msg.contains("INSTALL_PARSE_FAILED_NOT_APK")) {
            return "File bukan APK yang valid.";
        }
        if (msg.contains("INSTALL_FAILED_INVALID_APK")) {
            return "APK tidak valid / rusak.";
        }
        if (msg.contains("INSTALL_FAILED_NO_MATCHING_ABIS")
                || msg.contains("INSTALL_FAILED_CPU_ABI_INCOMPATIBLE")) {
            return "APK tidak cocok dengan CPU HP ini.";
        }
        if (msg.contains("INSTALL_FAILED_TEST_ONLY")) {
            return "APK test-only, tidak bisa dipasang biasa.";
        }
        if (msg.contains("INSTALL_FAILED_CONFLICTING_PROVIDER")) {
            return "Bentrok provider dengan aplikasi lain.";
        }
        if (msg.contains("INSTALL_FAILED_DEXOPT")) {
            return "APK gagal dioptimasi (mungkin ABI tidak cocok).";
        }
        return msg;
    }

    /** Cari APK terverifikasi berdasarkan nama file (basename). */
    private static VerifiedApk findVerifiedByBasename(List<VerifiedApk> list,
            String file) {
        String want = baseName(file);
        for (VerifiedApk v : list) {
            if (baseName(v.entryName).equalsIgnoreCase(want)) return v;
        }
        return null;
    }

    /** Coba baca satu APK dengan PackageManager (tanpa exception). */
    private boolean pmCanParse(File apkFile) {
        try {
            return getPackageManager().getPackageArchiveInfo(
                    apkFile.getAbsolutePath(), 0) != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Pilih APK utama (base) — pola VInstall
     * (SplitInstaller.validateBaseApk). Alasan pilihan disimpan di
     * baseSelectReason untuk diagnostik di layar.
     */
    private VerifiedApk selectBaseApk(List<VerifiedApk> list) {
        String baseFile = findManifestBaseFile(manifestSplits);
        VerifiedApk v = baseFile == null ? null
                : findVerifiedByBasename(list, baseFile);
        if (v != null) {
            baseSelectReason = "manifest (id=base)";
            return v;
        }
        v = findVerifiedByBasename(list, "base.apk");
        if (v != null) {
            baseSelectReason = "base.apk";
            return v;
        }
        for (VerifiedApk cand : list) {
            if (pmCanParse(cand.file)) {
                baseSelectReason = "pertama yang bisa dibaca PackageManager";
                return cand;
            }
        }
        VerifiedApk largest = null;
        for (VerifiedApk cand : list) {
            if (largest == null || cand.copied > largest.copied) {
                largest = cand;
            }
        }
        baseSelectReason = "terbesar (fallback)";
        return largest;
    }

    /**
     * Urutkan APK untuk dipasang: utama dulu, lalu urutan manifest,
     * lalu sisanya (pola VInstall — split diurutkan base dulu).
     */
    private List<VerifiedApk> orderedForInstall(List<VerifiedApk> list) {
        List<String> names = new ArrayList<String>();
        for (VerifiedApk v : list) names.add(baseName(v.entryName));
        List<String> order = orderInstallNames(names,
                manifestSplitOrder(manifestSplits), baseName(baseEntryName));
        List<VerifiedApk> out = new ArrayList<VerifiedApk>();
        for (String n : order) {
            VerifiedApk v = findVerifiedByBasename(list, n);
            if (v != null && !out.contains(v)) out.add(v);
        }
        for (VerifiedApk v : list) {
            if (!out.contains(v)) out.add(v);
        }
        return out;
    }

    /** Hasil salin terverifikasi: byte tersalin + CRC32 terhitung. */
    private static class CopyResult {
        final long copied;
        final long crc;
        CopyResult(long copied, long crc) {
            this.copied = copied;
            this.crc = crc;
        }
    }

    /**
     * Salin stream entri ZIP dengan verifikasi: hitung CRC32 sambil
     * menyalin, lalu bandingkan byte tersalin vs ukuran entri dan CRC
     * hasil hitung vs CRC entri (nilai sesudah-baca dipakai dulu; nilai
     * sebelum-baca dipakai bila sesudah-baca -1). Kembalikan jumlah byte
     * tersalin + CRC terhitung. Lempar IOException bila tidak cocok —
     * supaya file terpotong/rusak ketahuan di sini, bukan di
     * PackageInstaller.
     */
    private static CopyResult copyStreamVerified(InputStream in, OutputStream out,
            ZipEntry e, ProgressListener listener) throws IOException {
        long sizeBefore = e.getSize();
        long crcBefore = e.getCrc();
        byte[] buf = new byte[BUFFER_SIZE];
        long total = 0;
        CRC32 crc = new CRC32();
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            crc.update(buf, 0, n);
            total += n;
            if (listener != null) listener.onProgress(total, sizeBefore);
        }
        long size = e.getSize() >= 0 ? e.getSize() : sizeBefore;
        long crcExpected = e.getCrc() >= 0 ? e.getCrc() : crcBefore;
        if (size >= 0 && total != size) {
            throw new IOException("APK tersalin " + fmtSize(total) + " dari "
                    + fmtSize(size) + " — file XAPK mungkin tidak lengkap "
                    + "atau rusak.");
        }
        if (crcExpected >= 0 && crc.getValue() != crcExpected) {
            throw new IOException("CRC APK tidak cocok — file XAPK mungkin rusak.");
        }
        return new CopyResult(total, crc.getValue());
    }

    /**
     * File APK harus diawali magic ZIP "PK\x03\x04". Kalau tidak cocok,
     * lempar IOException yang memuat semua data diagnostik supaya satu
     * screenshot menjawab apakah isi entri memang bukan ZIP atau
     * pembacaan stream yang meleset: hex 16 byte pertama, method entri,
     * ukuran entri vs tersalin, CRC harapan vs terhitung, dan hasil
     * pencarian signature PK\x03\x04 di 4KB pertama. TIDAK mencoba
     * "menyelamatkan" dengan skip byte — hanya melaporkan offset PK
     * bila ketemu. Verifikasi lain tidak diubah; tetap berhenti di sini.
     */
    private static void checkZipMagicDiag(File f, ZipEntry e,
            long expectedSize, long expectedCrc, long copied,
            long crcComputed) throws IOException {
        byte[] head = new byte[4096];
        int headLen = 0;
        FileInputStream fis = new FileInputStream(f);
        try {
            int r;
            while (headLen < head.length
                    && (r = fis.read(head, headLen, head.length - headLen)) >= 0) {
                headLen += r;
            }
        } finally {
            fis.close();
        }
        boolean ok = headLen >= 4 && head[0] == 0x50 && head[1] == 0x4B
                && head[2] == 0x03 && head[3] == 0x04;
        if (ok) return;
        StringBuilder hex = new StringBuilder();
        int show = Math.min(16, headLen);
        for (int i = 0; i < show; i++) {
            if (i > 0) hex.append(' ');
            hex.append(String.format("%02X", head[i] & 0xFF));
        }
        if (show == 0) hex.append("(file kosong)");
        int pkOffset = -1;
        for (int i = 0; i + 3 < headLen; i++) {
            if (head[i] == 0x50 && head[i + 1] == 0x4B
                    && head[i + 2] == 0x03 && head[i + 3] == 0x04) {
                pkOffset = i;
                break;
            }
        }
        int method = e.getMethod();
        String methodStr = method == 0 ? "0 (STORED)"
                : method == 8 ? "8 (DEFLATED)"
                : method + " (lainnya)";
        StringBuilder sb = new StringBuilder();
        sb.append("File hasil ekstraksi bukan file ZIP/APK yang valid "
                + "(magic tidak cocok).");
        sb.append("\nMethod entri: ").append(methodStr);
        sb.append("\nUkuran entri: ").append(fmtSizeOrUnknown(expectedSize))
                .append(", tersalin: ").append(fmtSize(copied));
        sb.append("\nCRC harapan: ").append(crcToHex(expectedCrc))
                .append(", CRC terhitung: ").append(crcToHex(crcComputed));
        sb.append("\n16 byte pertama: ").append(hex);
        sb.append("\nSignature PK di 4KB pertama: ")
                .append(pkOffset >= 0 ? "ketemu di offset " + pkOffset
                        : "tidak ditemukan");
        throw new IOException(sb.toString());
    }

    private static String fmtSizeOrUnknown(long bytes) {
        return bytes < 0 ? "tidak diketahui" : fmtSize(bytes);
    }

    private static String crcToHex(long crc) {
        return crc < 0 ? "tidak diketahui"
                : String.format("%08X", crc & 0xFFFFFFFFL);
    }

    /** Satu baris diagnostik per APK terverifikasi: nama entri asli,
     * ukuran entri, tersalin, magic, CRC; APK terbesar ditandai.
     * Dipisah static supaya bisa diuji di VM. */
    private static String verifiedApkLine(VerifiedApk v, boolean isBase) {
        return verifiedApkLine(v.entryName, v.expectedSize, v.copied,
                v.crcOk, v.magicOk, isBase);
    }

    private static String verifiedApkLine(String entryName, long expectedSize,
            long copied, Boolean crcOk, boolean magicOk, boolean isBase) {
        StringBuilder sb = new StringBuilder();
        sb.append("• ").append(baseName(entryName));
        if (isBase) sb.append(" [utama]");
        sb.append(" — ukuran ")
                .append(expectedSize >= 0 ? fmtSize(expectedSize)
                        : "tidak diketahui");
        sb.append(", tersalin ").append(fmtSize(copied));
        sb.append(", magic ").append(magicOk ? "OK" : "GAGAL");
        sb.append(", CRC ").append(crcOk == null ? "n/a"
                : (crcOk ? "OK" : "GAGAL"));
        return sb.toString();
    }

    /** Blok verifikasi untuk layar info: SEMUA entri APK (bukan cuma
     * yang utama), lokasi ekstraksi, path + hasil
     * getPackageArchiveInfo — supaya satu screenshot menjawab masalah
     * jalur atau memang file-nya. */
    private String buildVerifySummary(List<VerifiedApk> list, VerifiedApk baseApk) {
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.verify_title)).append("\n");
        for (VerifiedApk v : list) {
            sb.append(verifiedApkLine(v, v == baseApk)).append("\n");
        }
        sb.append("• APK utama: ").append(baseName(baseApk.entryName))
                .append(" (").append(baseSelectReason).append(")\n");
        sb.append("• Lokasi ekstraksi: ").append(apkExtractDirLabel).append("\n");
        sb.append("• ").append(getString(R.string.verify_pm, pmResultText))
                .append("\n");
        sb.append("• Path PackageManager: ").append(pmPathText);
        return sb.toString();
    }

    private String buildInfoText(EntryInfo base) {
        StringBuilder sb = new StringBuilder();
        sb.append("File: ").append(currentName);
        if (currentSize > 0) sb.append(" (").append(fmtSize(currentSize)).append(")");
        sb.append("\n");
        if (!appLabel.isEmpty()) sb.append("Aplikasi: ").append(appLabel).append("\n");
        sb.append("Paket: ").append(packageName).append("\n");
        sb.append("Versi: ");
        if (versionName.isEmpty()) {
            sb.append(getString(R.string.version_unknown));
            if (!versionNote.isEmpty()) sb.append(" (").append(versionNote).append(")");
        } else {
            sb.append(versionName);
        }
        if (versionCode >= 0) sb.append(" (").append(versionCode).append(")");
        sb.append("\n");
        if (pmUnreadable) {
            sb.append("Peringatan: versi tidak terbaca — coba pasang, "
                    + "kalau file-nya rusak installer sistem akan menolak.\n");
        }
        sb.append("\nAPK (").append(apkEntries.size()).append("):\n");
        for (EntryInfo a : apkEntries) {
            sb.append("  • ").append(baseName(a.name));
            if (a == base) sb.append(" [utama]");
            if (a.size > 0) sb.append(" — ").append(fmtSize(a.size));
            sb.append("\n");
        }
        sb.append("\nOBB (").append(obbEntries.size()).append("):\n");
        if (obbEntries.isEmpty()) {
            sb.append("  — tidak ada\n");
        } else {
            for (EntryInfo o : obbEntries) {
                sb.append("  • ").append(baseName(o.name));
                if (o.size > 0) sb.append(" — ").append(fmtSize(o.size));
                sb.append("\n");
            }
            sb.append("Tujuan: /sdcard/Android/obb/").append(packageName).append("/\n");
        }
        if (!verifySummary.isEmpty()) {
            sb.append("\n").append(verifySummary).append("\n");
        }
        return sb.toString();
    }

    // ---------- izin ----------

    private boolean hasInstallPermission() {
        return getPackageManager().canRequestPackageInstalls();
    }

    private boolean hasObbAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void refreshPermStatus() {
        boolean okInstall = hasInstallPermission();
        boolean needObb = !obbEntries.isEmpty();
        boolean okObb = !needObb || hasObbAccess();
        if (okInstall && okObb) {
            permStatus.setText(R.string.perm_ok);
            permStatus.setTextColor(0xFF2E7D32);
            permStatus.setBackgroundColor(0xFFE8F5E9);
        } else {
            permStatus.setText(R.string.perm_missing);
            permStatus.setTextColor(0xFFC62828);
            permStatus.setBackgroundColor(0xFFFFF3E0);
        }
    }

    /** Cek izin; kalau showDialog, tampilkan panduan ke Pengaturan. */
    private void checkPermissions(boolean showDialog) {
        if (!hasInstallPermission()) {
            if (!showDialog) return;
            new AlertDialog.Builder(this)
                    .setTitle(R.string.check_perm)
                    .setMessage(R.string.need_unknown_sources)
                    .setPositiveButton(R.string.open_settings,
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int w) {
                                    openUnknownSourcesSettings();
                                }
                            })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        if (!obbEntries.isEmpty() && !hasObbAccess()) {
            if (!showDialog) return;
            new AlertDialog.Builder(this)
                    .setTitle(R.string.check_perm)
                    .setMessage(R.string.need_all_files)
                    .setPositiveButton(R.string.open_settings,
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int w) {
                                    openAllFilesSettings();
                                }
                            })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        }
    }

    private void openUnknownSourcesSettings() {
        Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + getPackageName()));
        startActivityForResult(i, REQ_UNKNOWN_SOURCES);
    }

    private void openAllFilesSettings() {
        Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        if (i.resolveActivity(getPackageManager()) != null) {
            startActivityForResult(i, REQ_ALL_FILES);
        } else {
            Intent f = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
            startActivityForResult(f, REQ_ALL_FILES);
        }
    }

    // ---------- pemasangan ----------

    private void onInstallClicked() {
        if (installing || currentUri == null) return;
        if (!hasInstallPermission()) {
            checkPermissions(true);
            return;
        }
        if (!obbEntries.isEmpty() && !hasObbAccess()) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.check_perm)
                    .setMessage(R.string.need_all_files)
                    .setPositiveButton(R.string.open_settings,
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int w) {
                                    openAllFilesSettings();
                                }
                            })
                    .setNegativeButton("Lanjut Tanpa OBB",
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int w) {
                                    obbEntries.clear();
                                    refreshPermStatus();
                                    startInstall();
                                }
                            })
                    .show();
            return;
        }
        startInstall();
    }

    private void startInstall() {
        installing = true;
        btnInstall.setEnabled(false);
        setStatus(getString(R.string.installing));
        showProgress(true);
        setProgressPct(0);
        bg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    doInstall();
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            installing = false;
                            btnInstall.setEnabled(true);
                            setStatus(getString(R.string.err_install, e.getMessage()));
                            showProgress(false);
                        }
                    });
                }
            }
        });
    }

    private void doInstall() throws Exception {
        // Pakai file APK temp yang sudah terverifikasi saat scan — jangan
        // baca ulang stream SAF (pembacaan kedua bisa terpotong diam-diam
        // dan menghasilkan APK rusak seperti di v1.1). Kalau file temp
        // hilang (mis. cache dibersihkan), ekstrak + verifikasi ulang.
        List<VerifiedApk> list = verifiedApks;
        boolean needExtract = list.isEmpty();
        if (!needExtract) {
            for (VerifiedApk v : list) {
                if (v.file == null || !v.file.exists()
                        || v.file.length() != v.copied) {
                    needExtract = true;
                    break;
                }
            }
        }
        if (needExtract) {
            postStatus(getString(R.string.scanning));
            list = extractAndVerifyApks();
            verifiedApks.clear();
            verifiedApks.addAll(list);
            if (list.isEmpty()) {
                throw new IOException(getString(R.string.err_not_xapk));
            }
        }

        PackageInstaller installer = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Pola VInstall: tandai instalasi sebagai permintaan user.
            params.setInstallReason(PackageManager.INSTALL_REASON_USER);
        }
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(sessionId);
        // Urutan pasang: APK utama dulu, lalu split lain (pola VInstall).
        List<VerifiedApk> installList = orderedForInstall(list);
        boolean committed = false;
        try {
            long totalBytes = 0;
            for (VerifiedApk v : installList) totalBytes += v.file.length();
            long writtenTotal = 0;
            for (VerifiedApk v : installList) {
                String name = baseName(v.entryName);
                long len = v.file.length();
                postStatus(getString(R.string.install_writing,
                        fmtSize(writtenTotal), fmtSize(totalBytes)));
                OutputStream out = session.openWrite(name, 0, len);
                try {
                    FileInputStream fis = new FileInputStream(v.file);
                    try {
                        byte[] buf = new byte[BUFFER_SIZE];
                        long written = 0;
                        int n;
                        while ((n = fis.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            written += n;
                            if (totalBytes > 0) {
                                setProgressPct((int) ((writtenTotal + written)
                                        * 100 / totalBytes));
                                session.setStagingProgress(
                                        (float) (writtenTotal + written)
                                                / totalBytes);
                            }
                        }
                        if (written != len) {
                            throw new IOException("Gagal menulis " + name
                                    + " ke sesi: " + fmtSize(written) + " dari "
                                    + fmtSize(len) + ".");
                        }
                    } finally {
                        fis.close();
                    }
                    session.fsync(out);
                } finally {
                    out.close();
                }
                writtenTotal += len;
            }
            Intent intent = new Intent(ACTION_INSTALL_RESULT);
            intent.setPackage(getPackageName());
            intent.putExtra("pkg", packageName);
            PendingIntent pi = PendingIntent.getBroadcast(this, sessionId, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(pi.getIntentSender());
            committed = true;
            postStatus(getString(R.string.waiting_confirm));
        } catch (Exception e) {
            // Pola VInstall: batalkan sesi yang gagal supaya tidak ada
            // sesi yatim yang mengisi penyimpanan.
            if (!committed) {
                try {
                    session.abandon();
                } catch (Exception ignored) {
                }
            }
            throw e;
        } finally {
            session.close();
        }
    }

    private void handleInstallStatus(int status, String msg) {
        // Konsumsi hasil yang mungkin tersimpan di SharedPreferences.
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("pending", false).apply();
        if (status == -999) {
            // -999 bukan kode gagal Android — artinya tidak ada status dari
            // sistem (mis. hasil lama v1.0 yang PendingIntent-nya IMMUTABLE).
            installing = false;
            showProgress(false);
            btnInstall.setEnabled(true);
            setStatus(getString(R.string.install_no_status));
            return;
        }
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION:
                setStatus(getString(R.string.waiting_confirm));
                return;
            case PackageInstaller.STATUS_SUCCESS:
                installing = false;
                setStatus(getString(R.string.install_success));
                if (!obbEntries.isEmpty()) {
                    copyObb();
                } else {
                    setStatus(getString(R.string.install_success) + "\n"
                            + getString(R.string.obb_skipped));
                    showProgress(false);
                    btnInstall.setEnabled(true);
                    cleanupTempFiles();
                }
                return;
            default:
                installing = false;
                btnInstall.setEnabled(true);
                showProgress(false);
                String detail = msg.isEmpty() ? ("kode " + status)
                        : friendlyInstallError(msg);
                if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                    setStatus(getString(R.string.install_cancelled));
                } else {
                    setStatus(getString(R.string.install_failed, detail));
                }
        }
    }

    private void consumePendingResult() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!sp.getBoolean("pending", false)) return;
        int status = sp.getInt("last_status", -999);
        String msg = sp.getString("last_msg", "");
        handleInstallStatus(status, msg);
    }

    // ---------- salin OBB ----------

    private void copyObb() {
        setStatus(getString(R.string.copying_obb));
        showProgress(true);
        setProgressPct(0);
        bg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    doCopyObb();
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            setStatus(getString(R.string.obb_failed, e.getMessage()));
                            showProgress(false);
                            btnInstall.setEnabled(true);
                        }
                    });
                }
            }
        });
    }

    private void doCopyObb() throws Exception {
        File obbDir = new File(Environment.getExternalStorageDirectory(),
                "Android/obb/" + packageName);
        if (!obbDir.exists() && !obbDir.mkdirs()) {
            throw new IOException("Tidak bisa membuat folder "
                    + obbDir.getAbsolutePath()
                    + " — pastikan izin 'Akses semua file' aktif.");
        }
        int copied = 0;
        long total = 0;
        for (EntryInfo o : obbEntries) if (o.size > 0) total += o.size;
        long done = 0;
        // Baca OBB dari ZipFile (central directory) — ZipInputStream
        // punya bug yang sama seperti APK: entri STORED yang ukurannya
        // hanya ada di central directory/descriptor dibaca 0 byte.
        // Tujuan, waktu, dan izin tidak berubah.
        File xapk = ensureTempXapk();
        ZipFile zip = new ZipFile(xapk);
        try {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (!e.getName().toLowerCase().endsWith(".obb")) continue;
                // Tujuan OBB: pakai install_path dari manifest bila ada
                // (pola VInstall) — mis. "Android/obb/<paket>/main...obb";
                // kalau tidak ada, fallback ke Android/obb/<paket>/.
                String installPath = null;
                for (ExpansionEntry ex : manifestExpansions) {
                    if (baseName(ex.file).equalsIgnoreCase(
                            baseName(e.getName()))) {
                        installPath = ex.installPath;
                        break;
                    }
                }
                File dest;
                if (installPath != null && !installPath.isEmpty()) {
                    dest = new File(Environment.getExternalStorageDirectory(),
                            installPath);
                    File parent = dest.getParentFile();
                    if (parent != null) parent.mkdirs();
                } else {
                    dest = new File(obbDir, baseName(e.getName()));
                }
                InputStream is = zip.getInputStream(e);
                try {
                    FileOutputStream fos = new FileOutputStream(dest);
                    try {
                        final long totalF = total;
                        final long doneF = done;
                        long written = copyStream(is, fos, new ProgressListener() {
                            @Override
                            public void onProgress(long d, long t) {
                                if (totalF > 0) {
                                    setProgressPct((int) ((doneF + d) * 100 / totalF));
                                }
                            }
                        }, 0);
                        if (e.getSize() > 0 && written != e.getSize()) {
                            throw new IOException("OBB " + baseName(e.getName())
                                    + " tersalin " + fmtSize(written)
                                    + " dari " + fmtSize(e.getSize())
                                    + " — file XAPK mungkin rusak.");
                        }
                    } finally {
                        fos.close();
                    }
                } finally {
                    is.close();
                }
                if (e.getSize() > 0) done += e.getSize();
                copied++;
            }
        } finally {
            zip.close();
        }
        cleanupTempFiles();
        final int n = copied;
        ui.post(new Runnable() {
            @Override
            public void run() {
                setStatus(getString(R.string.install_success) + "\n"
                        + getString(R.string.obb_done, n));
                showProgress(false);
                btnInstall.setEnabled(true);
                Toast.makeText(MainActivity.this,
                        getString(R.string.obb_done, n), Toast.LENGTH_LONG).show();
            }
        });
    }

    // ---------- util ----------

    private void setStatus(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                statusText.setText(s);
            }
        });
    }

    private void postStatus(final String s) {
        setStatus(s);
    }

    private void showProgress(final boolean show) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                progress.setVisibility(show ? View.VISIBLE : View.GONE);
            }
        });
    }

    private void postProgressVisible(final boolean show) {
        showProgress(show);
    }

    private void setProgressPct(final int pct) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                progress.setProgress(pct);
            }
        });
    }

    private static String baseName(String path) {
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }

    private static String parseObbPackage(String name) {
        Matcher m = OBB_NAME.matcher(baseName(name));
        return m.find() ? m.group(3) : null;
    }

    private static String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) {
            return String.format("%.1f MB", bytes / (1024.0 * 1024));
        }
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    /** Salin stream; kembalikan jumlah byte. Listener boleh null. */
    private static long copyStream(InputStream in, OutputStream out,
            ProgressListener listener, long unused) throws IOException {
        byte[] buf = new byte[BUFFER_SIZE];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            total += n;
            if (listener != null) listener.onProgress(total, -1);
        }
        return total;
    }
}
