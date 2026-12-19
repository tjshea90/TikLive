package com.tj.tiklive;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/**
 * Phone only (round 10). The second way to wake the helper: LinkMeter, which already runs on the phone all the time for its
 * own link to the tablet, sends this when TikLive opens on the tablet and the tablet cannot reach the helper on port 8833
 * (the helper's process was ended by Android, or the phone came back from airplane mode and LinkMeter just brought the
 * hotspot back). It only (re)starts the helper; the tablet's own /wake then wakes it as usual. Nothing runs here at other
 * times, so it costs the phone nothing while TikLive is not used.
 *
 * Exported on purpose (LinkMeter is another app with another key). The worst any other app could do with it is start the
 * helper the owner has switched on anyway: a helper the owner switched OFF on the phone stays off.
 *
 * The answer goes back as the ordered broadcast's result data: started, running, off (switched off on the phone),
 * not-phone (this TikLive is the tablet), not-allowed (Android refused a start from the background: the owner has to let
 * TikLive run in the background, the button on TikLive's phone screen).
 */
public final class WakeReceiver extends BroadcastReceiver {
    public static final String ACTION = "com.tj.tiklive.action.WAKE_HELPER";

    @Override
    public void onReceive(Context c, Intent i) {
        if (i == null || !ACTION.equals(i.getAction())) return;
        String r = wake(c);
        Diag.log("wake from LinkMeter: " + r);
        if (isOrderedBroadcast()) setResultData(r);
    }

    static String wake(Context c) {
        Prefs p = new Prefs(c);
        if (!Prefs.MODE_PHONE.equals(p.mode())) return "not-phone";
        if (!p.helperOn()) return "off";
        if (HelperService.isRunning()) return "running";
        try {
            HelperService.start(c);
            return "started";
        } catch (RuntimeException e) {          // ForegroundServiceStartNotAllowedException (Android 12+), SecurityException
            PendingIntent tap = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Updater.notify(c, 23, "TikLive helper could not start",
                    "The tablet asked for it. Tap, then allow TikLive to run in the background.", tap);
            PowerManager pm = c.getSystemService(PowerManager.class);
            boolean exempt = pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
            return "not-allowed" + (exempt ? "" : ":background");
        }
    }
}
