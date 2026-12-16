package com.cleaninstaller.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.system.Os;
import android.view.Gravity;
import android.widget.*;
import java.io.*;

public class MainActivity extends Activity {
    private static final String DONE = "com.cleaninstaller.app.INSTALL_RESULT";
    private static final int PICK = 1;
    private TextView status;
    private Uri apk;
    private boolean busy;
    private int session = -1;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != session) return;
            int code = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                startActivity((Intent) i.getParcelableExtra(Intent.EXTRA_INTENT));
                return;
            }
            busy = false;
            if (code == PackageInstaller.STATUS_SUCCESS) {
                status.setText(deleteApk() ? "Installed. APK file deleted."
                        : "Installed, but the APK file could not be deleted. Delete it yourself.");
            } else {
                status.setText("Not installed, so the APK was kept.\n"
                        + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            }
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(48, 48, 48, 48);
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setText("Pick an APK. It will be deleted after it installs.");
        Button pick = new Button(this);
        pick.setText("Pick APK");
        pick.setOnClickListener(v -> {
            if (busy) return;
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/vnd.android.package-archive"), PICK);
        });
        Button allow = new Button(this);
        allow.setText("Allow file deletion");
        allow.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName()))));
        box.addView(status);
        box.addView(pick);
        box.addView(allow);
        setContentView(box);

        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, new IntentFilter(DONE), RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver, new IntentFilter(DONE));
        open(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        open(i);
    }

    @Override protected void onDestroy() {
        unregisterReceiver(receiver);
        super.onDestroy();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request == PICK && result == RESULT_OK && data != null) install(data.getData());
    }

    private void open(Intent i) {
        if (i != null && i.getData() != null) install(i.getData());
    }

    private void install(Uri uri) {
        // A second tap while an install waits for confirmation replaces the first one.
        PackageInstaller installer = getPackageManager().getPackageInstaller();
        if (session != -1) {
            try { installer.abandonSession(session); } catch (Exception ignored) { }
        }
        apk = uri;
        busy = true;
        status.setText("Preparing...");
        new Thread(() -> {
            try {
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                int id = installer.createSession(params);
                session = id;
                try (PackageInstaller.Session s = installer.openSession(id)) {
                    try (InputStream in = getContentResolver().openInputStream(uri);
                         OutputStream out = s.openWrite("base.apk", 0, -1)) {
                        byte[] buffer = new byte[65536];
                        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                        s.fsync(out);
                    }
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    PendingIntent result = PendingIntent.getBroadcast(this, id,
                            new Intent(DONE).setPackage(getPackageName()), flags);
                    s.commit(result.getIntentSender());
                }
            } catch (Exception e) {
                busy = false;
                runOnUiThread(() -> status.setText("Could not install: " + e.getMessage()));
            }
        }).start();
    }

    /** Deletes only the exact file that was installed. Returns false if that is not possible. */
    private boolean deleteApk() {
        if (Environment.isExternalStorageManager()) {
            try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(apk, "r")) {
                String path = Os.readlink("/proc/self/fd/" + fd.getFd())
                        .replaceFirst("^/mnt/user/\\d+/emulated/", "/storage/emulated/")
                        .replaceFirst("^/data/media/", "/storage/emulated/");
                if (path.startsWith("/storage/") && path.endsWith(".apk") && new File(path).delete()) return true;
            } catch (Exception ignored) { }
        }
        try {
            if (android.provider.DocumentsContract.isDocumentUri(this, apk)) {
                return android.provider.DocumentsContract.deleteDocument(getContentResolver(), apk);
            }
            return getContentResolver().delete(apk, null, null) > 0;
        } catch (Exception e) {
            return false;
        }
    }
}
