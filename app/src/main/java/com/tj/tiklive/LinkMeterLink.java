package com.tj.tiklive;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

/**
 * Tablet only (round 10). Asks LinkMeter on this tablet to bring the phone helper back when the tablet cannot reach it:
 * LinkMeter reaches its own phone app over the hotspot or, when the hotspot is down (the phone was in airplane mode, or
 * LinkMeter's Standby), over its Bluetooth link; it switches the phone's hotspot back on if it is off, and asks LinkMeter
 * on the phone to start TikLive's helper (WakeReceiver). LinkMeter answers at once and does the work on its own thread;
 * TikLive keeps trying /wake meanwhile.
 *
 * Nothing runs here unless TikLive is open on the screen and the phone did not answer: no timer, no listener. Without
 * LinkMeter (or with a LinkMeter too old to know this door) every call says so and TikLive works as before.
 */
final class LinkMeterLink {
    private LinkMeterLink() { }

    static final String AUTHORITY = "com.tj.linkmeter.tiklive";
    private static final Uri URI = Uri.parse("content://" + AUTHORITY);

    /** LinkMeter's answer: {@code ok} false with {@code text} the reason when it could not start (or is not there). */
    static final class Answer {
        final boolean ok;
        final String state;      // IDLE / RUNNING / DONE / FAILED (LinkMeter's own words for its job)
        final String text;
        /** "off": the tablet's Wi-Fi is off and LinkMeter could not switch it on without a screen (TikLive opens the panel). */
        final String tabletWifi;
        Answer(boolean ok, String state, String text) { this(ok, state, text, ""); }
        Answer(boolean ok, String state, String text, String tabletWifi) {
            this.ok = ok; this.state = state; this.text = text; this.tabletWifi = tabletWifi == null ? "" : tabletWifi;
        }
        boolean running() { return "RUNNING".equals(state); }
    }

    /** Starts LinkMeter's wake job (one at a time on its side: a second ask reports the running one). Worker threads only. */
    static Answer start(Context c) { return call(c, "wake_start"); }

    /** What LinkMeter's last wake job did (it keeps the answer). Worker threads only. */
    static Answer state(Context c) { return call(c, "wake_state"); }

    private static Answer call(Context c, String method) {
        Bundle b;
        try {
            b = c.getContentResolver().call(URI, method, null, null);
        } catch (IllegalArgumentException | SecurityException e) {
            // Unknown authority: LinkMeter is not installed here, or is older than this door.
            return new Answer(false, "", "LinkMeter on this tablet does not offer this yet (install or update LinkMeter).");
        } catch (RuntimeException e) {
            return new Answer(false, "", "LinkMeter did not answer (" + e.getClass().getSimpleName() + ").");
        }
        // null: LinkMeter's process ended in the middle of the call (Android swallows that RemoteException), not a missing door.
        if (b == null) return new Answer(false, "", "LinkMeter did not answer (its app stopped during the call).");
        return new Answer(b.getBoolean("ok", false), b.getString("state", ""), b.getString("text", ""), b.getString("tabletWifi", ""));
    }
}
