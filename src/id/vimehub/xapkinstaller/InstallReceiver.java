package id.vimehub.xapkinstaller;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/**
 * Menerima hasil commit PackageInstaller (didaftarkan di manifest).
 * - STATUS_PENDING_USER_ACTION: sistem minta konfirmasi user -> jalankan
 *   Intent yang diberikan sistem (dialog pemasangan Android).
 * - Hasil lain: simpan ke SharedPreferences (supaya MainActivity bisa
 *   mengambilnya kalau sedang tidak aktif) + teruskan sebagai broadcast
 *   ke MainActivity + Toast.
 */
public class InstallReceiver extends BroadcastReceiver {
    private static final String PREFS = "xapkinstaller";

    @Override
    public void onReceive(Context context, Intent intent) {
        String pkg = intent.getStringExtra("pkg");
        if (pkg == null) pkg = "";

        // Kalau sistem tidak mengisi EXTRA_STATUS sama sekali, -999 bukan
        // kode gagal — jangan tampilkan atau simpan sebagai hasil install.
        if (!intent.hasExtra(PackageInstaller.EXTRA_STATUS)) {
            Toast.makeText(context, context.getString(R.string.install_no_status),
                    Toast.LENGTH_LONG).show();
            Intent b = new Intent(MainActivity.ACTION_INSTALL_STATUS);
            b.setPackage(context.getPackageName());
            b.putExtra("no_status", true);
            b.putExtra("pkg", pkg);
            context.sendBroadcast(b);
            return;
        }

        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (msg == null) msg = "";

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent userAction = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (userAction != null) {
                userAction.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(userAction);
            }
        }

        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit()
                .putInt("last_status", status)
                .putString("last_msg", msg)
                .putString("last_pkg", pkg)
                .putBoolean("pending", true)
                .apply();

        Intent b = new Intent(MainActivity.ACTION_INSTALL_STATUS);
        b.setPackage(context.getPackageName());
        b.putExtra("status", status);
        b.putExtra("msg", msg);
        b.putExtra("pkg", pkg);
        context.sendBroadcast(b);

        Toast.makeText(context, statusText(context, status, msg),
                Toast.LENGTH_LONG).show();
    }

    private static String statusText(Context context, int status, String msg) {
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION:
                return context.getString(R.string.waiting_confirm);
            case PackageInstaller.STATUS_SUCCESS:
                return context.getString(R.string.install_success);
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return context.getString(R.string.install_cancelled);
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
            case PackageInstaller.STATUS_FAILURE_INVALID:
            case PackageInstaller.STATUS_FAILURE_STORAGE:
            case PackageInstaller.STATUS_FAILURE:
            default:
                String detail = msg.isEmpty() ? ("kode " + status) : msg;
                return context.getString(R.string.install_failed, detail);
        }
    }
}
