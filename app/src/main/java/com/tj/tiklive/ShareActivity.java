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
        if (!HelperService.isRunning()) {
            new Prefs(this).setHelperOn(true);
            HelperService.start(this);
        }
        Toast.makeText(this, "Sending to the tablet…", Toast.LENGTH_SHORT).show();
        Handler main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            String msg;
            try {
                String target = TikTokApi.targetFromText(shared);
                if (target == null || target.isEmpty()) {
                    msg = "That share has no TikTok live in it.";
                } else {
                    Room r = null;
                    try { r = TikTokApi.resolve(target); } catch (Exception ignored) { }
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
