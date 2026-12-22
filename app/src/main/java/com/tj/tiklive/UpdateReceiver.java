package com.tj.tiklive;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.widget.Toast;

/**
 * Two jobs: the installer's answer to an update this app started, and (phone) bringing the helper back after the
 * app was replaced by an update, which stops its process, or after the phone restarts (so the tablet can wake it).
 */
public final class UpdateReceiver extends BroadcastReceiver {
    static final String ACTION = "com.tj.tiklive.INSTALL_RESULT";
    private static final int NOTE_CONFIRM = 21, NOTE_RESTART = 22;

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(a) && SpeedUp.needed(c)) { speedUp(c.getApplicationContext()); return; }
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(a) || Intent.ACTION_BOOT_COMPLETED.equals(a)) { restartHelper(c); return; }
        if (!ACTION.equals(a)) return;

        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = Build.VERSION.SDK_INT >= 33
                    ? i.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                    : i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (Updater.appVisible()) {
                try { c.startActivity(confirm); return; } catch (RuntimeException ignored) { /* fall through to the note */ }
            }
            // Nothing on screen (or the system refused): leave a note that opens the install screen when tapped.
            PendingIntent tap = PendingIntent.getActivity(c, 0, confirm, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Updater.notify(c, NOTE_CONFIRM, "TikLive update ready", "Tap to install it", tap);
        } else if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
            if (msg != null && msg.contains("DEX_METADATA")) Updater.profileRefused(c);      // the next press goes without it
            Diag.log("update install failed (" + status + "): " + msg);
            Toast.makeText(c, "TikLive update failed: " + (msg == null ? status : msg), Toast.LENGTH_LONG).show();
        }
    }

    /**
     * The tablet (Android 10) after an update: the new version is turned into machine code now, before anyone opens it (SpeedUp). This process
     * still runs the slow code, so it ends afterwards when nothing uses it; the next start has the fast one.
     */
    private void speedUp(Context c) {
        PendingResult pending = goAsync();
        new Thread(() -> {
            boolean compiled = false;
            try {
                compiled = SpeedUp.run(c);
                Diag.log(SpeedUp.status(c));
            } catch (RuntimeException e) {
                Diag.log("speed: " + e);
            } finally {
                restartHelper(c);
                pending.finish();
            }
            if (!compiled) return;
            SystemClock.sleep(1500);
            if (SpeedUp.idle()) Process.killProcess(Process.myPid());
        }, "speed-up").start();
    }

    /** The helper died with the old version; start it again if it was on. Where Android refuses, ask with a note. */
    private static void restartHelper(Context c) {
        Prefs p = new Prefs(c);
        if (!Prefs.MODE_PHONE.equals(p.mode()) || !p.helperOn()) return;
        try {
            HelperService.start(c);
            Diag.log("helper started again after the update");
        } catch (RuntimeException e) {                 // for example ForegroundServiceStartNotAllowedException
            Diag.log("helper could not start after the update: " + e);
            PendingIntent tap = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Updater.notify(c, NOTE_RESTART, "TikLive was updated", "Tap to turn the helper back on", tap);
        }
    }
}
