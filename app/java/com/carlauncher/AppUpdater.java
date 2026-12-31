package com.carlauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight in-app updater (on-demand only, zero background polling or idle RAM).
 * Supports public GitHub master, private GitHub repos (via optional token), or a local PC Wi-Fi URL.
 */
final class AppUpdater {
    private static final String DEFAULT_BASE =
            "https://raw.githubusercontent.com/junaid-khanday/car-launcher/master";
    private static final String API_BASE =
            "https://api.github.com/repos/junaid-khanday/car-launcher/contents";
    private static final String ACTION_INSTALL = "com.carlauncher.UPDATE_INSTALL_STATUS";

    private AppUpdater() {}

    static String currentVersionLabel(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return "v" + (pi.versionName == null ? "?" : pi.versionName);
        } catch (Exception e) {
            return "";
        }
    }

    private static String manifestUrl(Context c) {
        String custom = Prefs.str(c, Prefs.UPDATE_URL, "").trim().replaceAll("/+$", "");
        String q = "?t=" + System.currentTimeMillis();
        if (!custom.isEmpty()) return custom + "/app/AndroidManifest.xml" + q;
        String tok = Prefs.str(c, Prefs.UPDATE_TOKEN, "").trim();
        return tok.isEmpty()
                ? DEFAULT_BASE + "/app/AndroidManifest.xml" + q
                : API_BASE + "/app/AndroidManifest.xml?ref=master&t=" + System.currentTimeMillis();
    }

    private static String apkUrl(Context c) {
        String custom = Prefs.str(c, Prefs.UPDATE_URL, "").trim().replaceAll("/+$", "");
        String q = "?t=" + System.currentTimeMillis();
        if (!custom.isEmpty()) return custom + "/car-launcher.apk" + q;
        String tok = Prefs.str(c, Prefs.UPDATE_TOKEN, "").trim();
        return tok.isEmpty()
                ? DEFAULT_BASE + "/car-launcher.apk" + q
                : API_BASE + "/car-launcher.apk?ref=master&t=" + System.currentTimeMillis();
    }

    private static HttpURLConnection openConn(Context c, String url, boolean rawGithub) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "CarLauncherLite");
        conn.setRequestProperty("Cache-Control", "no-cache");
        String custom = Prefs.str(c, Prefs.UPDATE_URL, "").trim();
        String tok = Prefs.str(c, Prefs.UPDATE_TOKEN, "").trim();
        if (custom.isEmpty() && !tok.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + tok);
            if (rawGithub) conn.setRequestProperty("Accept", "application/vnd.github.raw");
        }
        return conn;
    }

    static void checkAndPrompt(final Activity act) {
        if (!Prefs.internetAvailable(act)) {
            Toast.makeText(act, "Offline build — internet disabled", Toast.LENGTH_SHORT).show();
            return;
        }
        final Handler ui = new Handler(Looper.getMainLooper());
        final AlertDialog prog = new AlertDialog.Builder(act)
                .setTitle("Software update")
                .setMessage("Checking for updates...")
                .setCancelable(true)
                .show();

        Thread t = new Thread(() -> {
            try {
                String xml = fetchText(act, manifestUrl(act));
                int remoteCode = parseIntAttr(xml, "android:versionCode", -1);
                String remoteName = parseStrAttr(xml, "android:versionName", "?");
                PackageInfo pi = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
                int localCode = pi.versionCode;
                String localName = pi.versionName == null ? "?" : pi.versionName;

                ui.post(() -> {
                    if (act.isFinishing() || !prog.isShowing()) return;
                    prog.dismiss();
                    if (remoteCode <= 0) {
                        showSetupPrompt(act, "Could not read update manifest.");
                        return;
                    }
                    boolean newer = remoteCode > localCode;
                    String title = newer ? "Update available" : "Up to date";
                    String msg = newer
                            ? "New version v" + remoteName + " (build " + remoteCode + ") is available.\nInstalled: v" + localName + " (build " + localCode + ")"
                            : "You are on the latest version v" + localName + " (build " + localCode + ").";
                    new AlertDialog.Builder(act)
                            .setTitle(title)
                            .setMessage(msg)
                            .setPositiveButton(newer ? "Update now" : "Reinstall", (d, w) -> downloadAndInstall(act))
                            .setNeutralButton("Update source", (d, w) -> showSourceDialog(act))
                            .setNegativeButton(newer ? "Later" : "OK", null)
                            .show();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (prog.isShowing()) prog.dismiss();
                    String msg = e.getMessage();
                    if (msg == null || msg.trim().isEmpty()) msg = e.getClass().getSimpleName();
                    showSetupPrompt(act, "Update check failed: " + msg);
                });
            }
        }, "carlauncher-update-check");
        t.setDaemon(true);
        t.start();
    }

    private static void showSetupPrompt(final Activity act, String msg) {
        if (act.isFinishing()) return;
        new AlertDialog.Builder(act)
                .setTitle("Software update")
                .setMessage(msg + "\n\nIf your GitHub repo is private, tap 'Update source' to set a GitHub Token or your PC's Wi-Fi URL (run tools\\serve-update.ps1).")
                .setPositiveButton("Update source", (d, w) -> showSourceDialog(act))
                .setNegativeButton("Close", null)
                .show();
    }

    private static void showSourceDialog(final Activity act) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (18 * act.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        final EditText urlEt = new EditText(act);
        urlEt.setHint("PC Wi-Fi URL (e.g. http://192.168.1.5:8765) or blank for GitHub");
        urlEt.setSingleLine(true);
        urlEt.setText(Prefs.str(act, Prefs.UPDATE_URL, ""));
        box.addView(urlEt);

        final EditText tokEt = new EditText(act);
        tokEt.setHint("GitHub token (optional, for private repo)");
        tokEt.setSingleLine(true);
        tokEt.setText(Prefs.str(act, Prefs.UPDATE_TOKEN, ""));
        box.addView(tokEt);

        new AlertDialog.Builder(act)
                .setTitle("Update source")
                .setView(box)
                .setPositiveButton("Save & Check", (d, w) -> {
                    Prefs.setStr(act, Prefs.UPDATE_URL, urlEt.getText().toString().trim());
                    Prefs.setStr(act, Prefs.UPDATE_TOKEN, tokEt.getText().toString().trim());
                    checkAndPrompt(act);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void downloadAndInstall(final Activity act) {
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(act, "Allow 'Install unknown apps', then tap Software update again", Toast.LENGTH_LONG).show();
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (Exception ignored) {}
            return;
        }
        final Handler ui = new Handler(Looper.getMainLooper());
        final AlertDialog prog = new AlertDialog.Builder(act)
                .setTitle("Downloading update")
                .setMessage("Connecting...")
                .setCancelable(false)
                .show();

        Thread t = new Thread(() -> {
            HttpURLConnection conn = null;
            PackageInstaller.Session session = null;
            try {
                conn = openConn(act, apkUrl(act), true);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
                int total = conn.getContentLength();

                PackageInstaller pi = act.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                int sessionId = pi.createSession(params);
                session = pi.openSession(sessionId);

                try (InputStream in = conn.getInputStream();
                     OutputStream out = session.openWrite("base.apk", 0, total > 0 ? total : -1)) {
                    byte[] buf = new byte[16384];
                    int n, read = 0, lastPct = -1;
                    while ((n = in.read(buf)) >= 0) {
                        out.write(buf, 0, n);
                        read += n;
                        int pct = total > 0 ? (int) (read * 100L / total) : -1;
                        if (pct != lastPct && (pct < 0 || pct % 5 == 0 || pct == 100)) {
                            lastPct = pct;
                            final String text = pct >= 0
                                    ? "Downloading... " + pct + "% (" + (read / 1024) + " KB)"
                                    : "Downloading... " + (read / 1024) + " KB";
                            ui.post(() -> { if (prog.isShowing()) prog.setMessage(text); });
                        }
                    }
                    session.fsync(out);
                }

                Intent callback = new Intent(act, InstallReceiver.class).setAction(ACTION_INSTALL);
                int flags = Build.VERSION.SDK_INT >= 31
                        ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE
                        : PendingIntent.FLAG_UPDATE_CURRENT;
                PendingIntent statusPi = PendingIntent.getBroadcast(act, sessionId, callback, flags);
                ui.post(() -> { if (prog.isShowing()) prog.dismiss(); });
                session.commit(statusPi.getIntentSender());
                session = null;
            } catch (Exception e) {
                if (session != null) try { session.abandon(); } catch (Throwable ignored) {}
                ui.post(() -> {
                    if (prog.isShowing()) prog.dismiss();
                    Toast.makeText(act, "Download failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "carlauncher-update-dl");
        t.setDaemon(true);
        t.start();
    }

    private static String fetchText(Context c, String url) throws Exception {
        HttpURLConnection conn = openConn(c, url, true);
        try {
            int code = conn.getResponseCode();
            if (code == 404) throw new Exception("HTTP 404 (repo is private or file missing)");
            if (code == 401 || code == 403) throw new Exception("HTTP " + code + " (invalid or missing GitHub token)");
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            try (BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
                return sb.toString();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static int parseIntAttr(String xml, String attr, int def) {
        String s = parseStrAttr(xml, attr, "");
        try { return Integer.parseInt(s); } catch (Exception e) { return def; }
    }

    private static String parseStrAttr(String xml, String attr, String def) {
        Matcher m = Pattern.compile(Pattern.quote(attr) + "\\s*=\\s*\"([^\"]+)\"").matcher(xml);
        return m.find() ? m.group(1).trim() : def;
    }

    public static final class InstallReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { c.startActivity(confirm); } catch (Exception ignored) {}
                }
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                Toast.makeText(c, "CarLauncher updated!", Toast.LENGTH_SHORT).show();
            } else if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                Toast.makeText(c, "Update failed" + (msg == null ? "" : ": " + msg), Toast.LENGTH_LONG).show();
            }
        }
    }
}
