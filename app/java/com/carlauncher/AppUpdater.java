package com.carlauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight in-app updater (on-demand only, zero background polling or idle RAM).
 * Uses latest GitHub commit SHA (never CDN-cached) and launches Android's native APK installer
 * via ApkProvider from the foreground Activity.
 */
final class AppUpdater {
    private static final String REPO = "junaid-khanday/car-launcher";
    private static final String COMMIT_API = "https://api.github.com/repos/" + REPO + "/commits/master";
    private static final String RAW_ROOT = "https://raw.githubusercontent.com/" + REPO + "/";
    private static final String API_CONTENTS = "https://api.github.com/repos/" + REPO + "/contents";

    private AppUpdater() {}

    static String currentVersionLabel(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return "v" + (pi.versionName == null ? "?" : pi.versionName);
        } catch (Exception e) {
            return "";
        }
    }

    private static String resolveRef(Context c) {
        String custom = Prefs.str(c, Prefs.UPDATE_URL, "").trim();
        if (!custom.isEmpty()) return "master";
        try {
            String json = fetchText(c, COMMIT_API + "?t=" + System.currentTimeMillis(), false);
            Matcher m = Pattern.compile("\"sha\"\\s*:\\s*\"([0-9a-f]{40})\"").matcher(json);
            if (m.find()) return m.group(1);
        } catch (Throwable ignored) {}
        return "master";
    }

    private static String manifestUrl(Context c, String ref) {
        String custom = Prefs.str(c, Prefs.UPDATE_URL, "").trim().replaceAll("/+$", "");
        String q = "?t=" + System.currentTimeMillis();
        if (!custom.isEmpty()) return custom + "/app/AndroidManifest.xml" + q;
        String tok = Prefs.str(c, Prefs.UPDATE_TOKEN, "").trim();
        return tok.isEmpty()
                ? RAW_ROOT + ref + "/app/AndroidManifest.xml" + q
                : API_CONTENTS + "/app/AndroidManifest.xml?ref=" + ref + "&t=" + System.currentTimeMillis();
    }

    private static String apkUrl(Context c, String ref) {
        String custom = Prefs.str(c, Prefs.UPDATE_URL, "").trim().replaceAll("/+$", "");
        String q = "?t=" + System.currentTimeMillis();
        if (!custom.isEmpty()) return custom + "/car-launcher.apk" + q;
        String tok = Prefs.str(c, Prefs.UPDATE_TOKEN, "").trim();
        return tok.isEmpty()
                ? RAW_ROOT + ref + "/car-launcher.apk" + q
                : API_CONTENTS + "/car-launcher.apk?ref=" + ref + "&t=" + System.currentTimeMillis();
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
                final String ref = resolveRef(act);
                String xml = fetchText(act, manifestUrl(act, ref), true);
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
                            .setPositiveButton(newer ? "Update now" : "Reinstall", (d, w) -> downloadAndInstall(act, ref))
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

    interface UpdateBadgeListener {
        void onUpdateAvailable(String versionName, String ref);
    }

    private static long lastSilentCheckMs = 0L;

    static void checkSilently(final Activity act, final UpdateBadgeListener cb) {
        if (cb == null || !Prefs.internetAvailable(act)) return;
        long now = System.currentTimeMillis();
        if (now - lastSilentCheckMs < 15L * 60 * 1000) return;
        lastSilentCheckMs = now;
        final Handler ui = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            try {
                final String ref = resolveRef(act);
                String xml = fetchText(act, manifestUrl(act, ref), true);
                int remoteCode = parseIntAttr(xml, "android:versionCode", -1);
                String remoteName = parseStrAttr(xml, "android:versionName", "?");
                PackageInfo pi = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
                if (remoteCode > pi.versionCode) {
                    ui.post(() -> {
                        if (!act.isFinishing()) cb.onUpdateAvailable(remoteName, ref);
                    });
                }
            } catch (Throwable ignored) {}
        }, "carlauncher-update-silent");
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

    private static void downloadAndInstall(final Activity act, final String ref) {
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
            File outFile = new File(act.getCacheDir(), "update.apk");
            File tmpFile = new File(act.getCacheDir(), "update.tmp");
            try {
                conn = openConn(act, apkUrl(act, ref), true);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
                int total = conn.getContentLength();

                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(tmpFile)) {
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
                    out.getFD().sync();
                }
                if (outFile.exists()) outFile.delete();
                if (!tmpFile.renameTo(outFile)) throw new Exception("Could not stage update.apk");

                ui.post(() -> {
                    if (prog.isShowing()) prog.dismiss();
                    if (act.isFinishing()) return;
                    Uri apkUri = Uri.parse("content://" + act.getPackageName() + ".apkprovider/update.apk");
                    Intent install = new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(apkUri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        act.startActivity(install);
                    } catch (Exception e) {
                        Toast.makeText(act, "Installer error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                try { if (tmpFile.exists()) tmpFile.delete(); } catch (Throwable ignored) {}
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

    private static String fetchText(Context c, String url, boolean rawGithub) throws Exception {
        HttpURLConnection conn = openConn(c, url, rawGithub);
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
}
