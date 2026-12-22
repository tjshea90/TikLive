package com.tj.tiklive;

import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Updates TikLive from its own GitHub releases, on the phone and on the tablet. Only when asked (the Update button,
 * or the phone telling the tablet it is newer): nothing here runs in the background or on a timer.
 *
 * The newest version is read from the redirect of github.com/.../releases/latest (a page, not the API, so no rate
 * limit), the APK is downloaded over HTTPS, checked to be this app and newer, and handed to the system installer.
 * The tablet (Android 10) always shows the system's install screen; the phone may update without one.
 */
final class Updater {
    static final String REPO = "tjshea90/TikLive";
    private static final String LATEST = "https://github.com/" + REPO + "/releases/latest";
    private static final String APK = LATEST + "/download/TikLive.apk";
    private static final int MAX_APK = 12 * 1024 * 1024;

    private static final AtomicBoolean busy = new AtomicBoolean();
    private static volatile long lastHelperAsk;
    private static volatile long lastCommitAt;     // an install handed to Android: its screen may still be waiting
    private static int visibleActivities;

    private Updater() {}

    /** Activities call these so a result can open the install screen now, or leave a notification when nothing is on screen. */
    static synchronized void activityStarted() { visibleActivities++; }
    static synchronized void activityStopped() { if (visibleActivities > 0) visibleActivities--; }
    static synchronized boolean appVisible() { return visibleActivities > 0; }

    /** "…/releases/tag/v1.0.12" to 12 (the release number is the versionCode); -1 when it is not such an address. */
    static int versionFromLocation(String location) {
        if (location == null) return -1;
        Matcher m = Pattern.compile("/tag/v?\\d+(?:\\.\\d+)*\\.(\\d+)/?(?:[?#].*)?$").matcher(location.trim());
        if (!m.find()) return -1;
        try { return Integer.parseInt(m.group(1)); } catch (NumberFormatException e) { return -1; }
    }

    static int installedCode(Context c) {
        try {
            return (int) c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 0;
        }
    }

    /** The newest released version number (the last part of the tag). Throws when GitHub cannot be reached. */
    static int latest() throws IOException {
        Net.Resp r = Net.get(LATEST, 10000, false, false);
        if (r.code < 300 || r.code >= 400) throw new IOException("GitHub answered " + r.code);
        return versionFromLocation(r.location);
    }

    static boolean mayInstall(Context c) {
        return c.getPackageManager().canRequestPackageInstalls();
    }

    /** Opens the system page where this app is allowed to install apps. False when the phone has no such page. */
    static boolean openInstallSettings(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName())));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static final String NEEDS_ALLOW = "Allow TikLive to install apps first (Settings, Apps, Special access, Install unknown apps, TikLive).";

    /**
     * Worker thread. Checks, downloads and hands the new APK to the installer. Returns what to tell the person
     * (the install screen, or the silent install, follows on its own).
     */
    static String update(Context context) {
        Context c = context.getApplicationContext();
        if (!busy.compareAndSet(false, true)) return "An update is already running.";
        File f = new File(c.getCacheDir(), "update.apk");
        try {
            int have = installedCode(c);
            int latest;
            try { latest = latest(); }
            catch (Exception e) { return "Can't reach the update server (" + e.getMessage() + ")."; }
            if (latest < 0) return "Couldn't read the newest version from GitHub.";
            if (latest <= have) return "Already up to date (version " + have + ").";
            // A second press right after the first must not throw away the install screen that is waiting.
            long committed = Math.max(lastCommitAt, c.getSharedPreferences("tiklive", Context.MODE_PRIVATE).getLong("lastCommitAt", 0));
            if (System.currentTimeMillis() - committed < 120_000 && System.currentTimeMillis() >= committed) return "An install is already waiting: finish it on the screen (or in the notification).";
            if (!mayInstall(c)) return NEEDS_ALLOW;
            download(f);
            PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
            if (pi == null || !c.getPackageName().equals(pi.packageName) || pi.getLongVersionCode() <= have) {
                return "The downloaded file is not a newer TikLive, so it was not installed.";
            }
            install(c, f);
            Diag.log("update " + have + " -> " + pi.getLongVersionCode() + " handed to the installer");
            return "Installing " + pi.versionName + "…";
        } catch (Exception e) {
            Diag.log("update failed: " + e);
            return "Update failed (" + e.getMessage() + ").";
        } finally {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            busy.set(false);
        }
    }

    /** From the phone's helper (the tablet asked): starts the update on its own thread, at most once a minute. */
    static String askFromHelper(Context context) { return askFromHelper(context, null); }

    /**
     * Battery audit 2026-12-21 (TL-10): {@code done} runs when the update's own thread ends (it checked and found nothing, failed, or
     * downloaded and handed over to the installer), so the phone's 2-minute CPU hold can end then and not after the full two minutes.
     */
    static String askFromHelper(Context context, Runnable done) {
        long now = System.currentTimeMillis();
        if (now - lastHelperAsk < 60_000) return "busy";
        final Context c = context.getApplicationContext();
        if (!mayInstall(c)) return "allow";          // nobody is at the phone to be asked: say so, do not fail quietly
        lastHelperAsk = now;
        new Thread(() -> {
            try {
                Diag.log("update asked by the tablet: " + update(c));
            } finally {
                if (done != null) {
                    try { done.run(); } catch (RuntimeException ignored) { }
                }
            }
        }, "update").start();
        return "checking";
    }

    private static void download(File to) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(APK).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setUseCaches(false);                           // a 10 MB cover cache must never hold the APK
            c.setInstanceFollowRedirects(true);              // github.com, then the release file host (both https)
            c.setRequestProperty("User-Agent", Net.UA);
            if (c.getResponseCode() != 200) throw new IOException("download answered " + c.getResponseCode());
            long total = 0;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(to)) {
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_APK) throw new IOException("download too large");
                    out.write(buf, 0, n);
                }
            }
            if (total < 100 * 1024) throw new IOException("download too small");
        } finally {
            c.disconnect();
        }
    }

    private static void install(Context c, File apk) throws IOException {
        // Round 10: the update ends this process; the phone's TikTok sign-in is saved first (the tablet has none, and
        // CookieManager would load the whole WebView there for nothing).
        if (Prefs.MODE_PHONE.equals(new Prefs(c).mode())) TikTokBridge.saveCookies();
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo old : pi.getMySessions()) pi.abandonSession(old.getSessionId());
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(sp);
        try (PackageInstaller.Session session = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("TikLive.apk", 0, apk.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            }
            addProfile(c, session, apk);
            Intent result = new Intent(c, UpdateReceiver.class).setAction(UpdateReceiver.ACTION);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(c, id, result, flags).getIntentSender());
            lastCommitAt = System.currentTimeMillis();
            // Kept on disk too: a restarted app must not throw away the install screen that is still waiting.
            c.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().putLong("lastCommitAt", lastCommitAt).apply();
        }
    }

    /**
     * The tablet (Android 9 to 11): the new version's own speed profile goes to the installer beside the APK, as the Play Store does it, so
     * Android compiles the app while it installs. Newer Android reads the profile from the APK by itself. Never a reason to fail an update.
     */
    private static void addProfile(Context c, PackageInstaller.Session session, File apk) {
        if (Build.VERSION.SDK_INT > 30 || c.getSharedPreferences("tiklive", Context.MODE_PRIVATE).getBoolean("noProfile", false)) return;
        try {
            byte[] dm = profileOf(apk);
            if (dm == null) return;
            // Android pairs the two files by name: TikLive.apk and TikLive.dm.
            try (OutputStream out = session.openWrite("TikLive.dm", 0, dm.length)) {
                out.write(dm);
                session.fsync(out);
            }
        } catch (IOException | RuntimeException e) {
            Diag.log("update goes without its speed profile: " + e);
        }
    }

    /** The profile inside an APK, packed the way the installer of Android 9 to 11 takes it (a small zip with primary.prof); null: that version has none. */
    static byte[] profileOf(File apk) throws IOException {
        try (ZipFile z = new ZipFile(apk)) {
            ZipEntry e = z.getEntry("assets/speed/primary.prof");
            if (e == null) return null;
            ByteArrayOutputStream dm = new ByteArrayOutputStream();
            try (InputStream in = z.getInputStream(e); ZipOutputStream out = new ZipOutputStream(dm)) {
                out.putNextEntry(new ZipEntry("primary.prof"));
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.closeEntry();
            }
            return dm.toByteArray();
        }
    }

    /** The installer did not take the profile (never seen): updates go without it from now on; the app compiles itself after the install. */
    static void profileRefused(Context c) {
        lastCommitAt = 0;                              // nothing is waiting any more: the next press may go at once
        c.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().putBoolean("noProfile", true).remove("lastCommitAt").apply();
    }

    /** A notification with a tap target, on the channel made for updates. */
    static void notify(Context c, int id, String title, String text, PendingIntent tap) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("update", "Updates", NotificationManager.IMPORTANCE_DEFAULT));
        nm.notify(id, new android.app.Notification.Builder(c, "update")
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build());
    }
}
