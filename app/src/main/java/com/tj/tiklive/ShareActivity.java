package com.tj.tiklive;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/** Phone: TikTok's Share button → TikLive. The tablet starts playing that live. */
public final class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Prefs.MODE_TABLET.equals(new Prefs(this).mode())) {
            Toast.makeText(this, "This is the tablet. Share from the phone.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        Intent i = getIntent();
        String text = i == null ? null : i.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null && i != null && i.getData() != null) text = i.getData().toString();
        final String shared = text == null ? "" : text;
        // The owner turned the helper off: it stays off (it is the only way to keep the phone fully at rest).
        if (!new Prefs(this).helperOn()) {
            Toast.makeText(this, "The TikLive helper is off. Open TikLive on this phone and turn it on to send lives.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        Toast.makeText(this, "Sending to the tablet…", Toast.LENGTH_SHORT).show();
        final android.content.Context app = getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            String msg;
            try {
                // Checked first (a short link is followed, so off the main thread): a share with no live in it
                // starts nothing.
                String target = TikTokApi.targetFromText(shared);
                if (target == null || target.isEmpty()) {
                    msg = "That share has no TikTok live in it.";
                } else {
                    // Turned off on the phone while this share was being read: it stays off.
                    if (!new Prefs(app).helperOn()) {
                        msg = "The TikLive helper was turned off, so nothing was sent.";
                        final String m0 = msg;
                        main.post(() -> { Toast.makeText(getApplicationContext(), m0, Toast.LENGTH_LONG).show(); finish(); });
                        return;
                    }
                    if (!HelperService.isRunning()) HelperService.start(app);
                    Room r = null;
                    // At most 15 s: a slow lookup must not keep the share waiting; the tablet looks it up again anyway.
                    try { r = TikTokApi.resolve(target, android.os.SystemClock.elapsedRealtime() + 15000); } catch (Exception ignored) { }
                    if (r != null && r.status == 4) {
                        msg = target + " isn't live right now.";      // confirmed ended: do not interrupt the tablet
                    } else {
                        HelperService.share(target, r);
                        msg = "Sent " + target + " to the tablet.";
                    }
                }
            } catch (Exception e) {
                msg = "Couldn't read that share: " + e.getMessage();
                Diag.log("share failed: " + e);
            }
            final String m = msg;
            main.post(() -> { Toast.makeText(getApplicationContext(), m, Toast.LENGTH_LONG).show(); finish(); });
        }, "share");
        t.start();
    }
}
