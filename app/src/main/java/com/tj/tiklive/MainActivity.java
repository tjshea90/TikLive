package com.tj.tiklive;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The same APK goes on both devices. The first time, it asks which one this is.
 * Tablet → the player. Phone → this screen: the helper switch, the TikTok page, and a log.
 */
public final class MainActivity extends Activity {
    private Prefs prefs;
    private TextView status;
    private Button toggle;
    private FrameLayout pageBox;
    private Button pageBtn, battBtn, lockBtn;
    private TextView helpText;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        String mode = prefs.mode();
        if ("tablet".equals(mode)) { openPlayer(); return; }
        if ("phone".equals(mode)) { showPhone(); return; }
        showChooser();
    }

    private void openPlayer() {
        startActivity(new Intent(this, PlayerActivity.class));
        finish();
    }

    private void showChooser() {
        LinearLayout col = column();
        col.setGravity(Gravity.CENTER);
        TextView t = Ui.text(this, "TikLive", 32, Color.WHITE);
        TextView s = Ui.text(this, "Install this same app on the phone and on the tablet.\nWhich one is this?", 16, 0xFFBBBBBB);
        s.setGravity(Gravity.CENTER);
        s.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 28));
        Button tablet = Ui.button(this, "This is the tablet (watch here)", true);
        Button phone = Ui.button(this, "This is the phone (helper)", false);
        tablet.setOnClickListener(v -> { prefs.setMode("tablet"); openPlayer(); });
        phone.setOnClickListener(v -> { prefs.setMode("phone"); prefs.setHelperOn(true); showPhone(); });
        col.addView(t);
        col.addView(s);
        col.addView(tablet, wide());
        LinearLayout.LayoutParams lp = wide();
        lp.topMargin = Ui.dp(this, 14);
        col.addView(phone, lp);
        setContentView(col);
    }

    private void showPhone() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        if (prefs.helperOn() && !HelperService.isRunning()) HelperService.start(this);
        askBatteryOnce();

        LinearLayout col = column();
        col.addView(Ui.text(this, "TikLive helper", 26, Color.WHITE));
        status = Ui.text(this, "", 15, 0xFFBBBBBB);
        status.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 12));
        col.addView(status);

        toggle = Ui.button(this, "", true);
        toggle.setOnClickListener(v -> {
            boolean on = !HelperService.isRunning();
            if (!on && pageBox.getVisibility() == View.VISIBLE) hidePage();   // the page is about to be destroyed: close its box too
            prefs.setHelperOn(on);
            if (on) HelperService.start(this); else HelperService.stop(this);
            main.postDelayed(this::refresh, 400);
        });
        col.addView(toggle, wide());

        // Shown only while Android may still stop the helper in the background (the one-time prompt may have been dismissed).
        battBtn = Ui.button(this, "Allow background · Android may stop the helper when the phone sleeps", false);
        battBtn.setVisibility(View.GONE);
        battBtn.setOnClickListener(v -> openBatterySetting());
        LinearLayout.LayoutParams blp = wide();
        blp.topMargin = Ui.dp(this, 8);
        col.addView(battBtn, blp);

        Button upd = Ui.button(this, "Update TikLive (now " + BuildConfigVersion.name(this) + ")", false);
        upd.setOnClickListener(v -> updateNow(upd));
        LinearLayout.LayoutParams ulp = wide();
        ulp.topMargin = Ui.dp(this, 8);
        col.addView(upd, ulp);

        lockBtn = Ui.button(this, "", false);
        lockBtn.setOnClickListener(v -> toggleLock());
        LinearLayout.LayoutParams klp = wide();
        klp.topMargin = Ui.dp(this, 8);
        col.addView(lockBtn, klp);

        Button login = Ui.button(this, "Sign in to TikTok on this phone (optional)", false);
        login.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Sign in on the phone")
                .setMessage("This opens TikTok's sign-in page here. Use email, phone or username (Google sign-in does not work in this page). "
                        + "Once signed in, chat can be sent from the tablet if you switch that on there. Your account is used by this phone's page only: never sign in on the tablet.")
                .setPositiveButton("Open sign-in", (d, w) -> {
                    TikTokBridge br = TikTokBridge.get(this);
                    br.attachTo(pageBox);
                    br.openLogin();
                    pageBox.setVisibility(View.VISIBLE);
                    helpText.setVisibility(View.GONE);
                    pageBtn.setText("Hide page");
                })
                .setNegativeButton("Cancel", null).show());
        LinearLayout.LayoutParams llp = wide();
        llp.topMargin = Ui.dp(this, 8);
        col.addView(login, llp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button page = Ui.button(this, "Show TikTok page", false);
        pageBtn = page;
        Button log = Ui.button(this, "Log", false);
        Button other = Ui.button(this, "Switch to tablet", false);
        // Three buttons share the width: smaller text that shrinks further if the font is large, so no label is cut off.
        for (Button x : new Button[]{page, log, other}) {
            x.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
            x.setMaxLines(1);
            x.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        row.addView(page, weight());
        row.addView(log, weight());
        row.addView(other, weight());
        LinearLayout.LayoutParams rp = wide();
        rp.topMargin = Ui.dp(this, 10);
        col.addView(row, rp);

        pageBox = new FrameLayout(this);
        pageBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams pb = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        pb.topMargin = Ui.dp(this, 10);
        col.addView(pageBox, pb);

        TextView help = Ui.text(this,
                "Leave this on. It rests by itself when TikLive closes on the tablet and wakes when it opens. The tablet joins the phone's hotspot and finds the phone by itself.\n\n"
                        + "To send one live: open it in the TikTok app, tap Share, then TikLive.\n\n"
                        + "If TikTok asks for a check, tap Show TikTok page and do it here. Never sign in on the tablet.",
                14, 0xFF999999);
        help.setPadding(0, Ui.dp(this, 14), 0, 0);
        col.addView(help);
        helpText = help;

        page.setOnClickListener(v -> {
            if (pageBox.getVisibility() == View.VISIBLE) {
                hidePage();
            } else {
                TikTokBridge br = TikTokBridge.get(this);
                br.attachTo(pageBox);
                br.showLive(false);
                pageBox.setVisibility(View.VISIBLE);
                help.setVisibility(View.GONE);
                page.setText("Hide page");
            }
        });
        log.setOnClickListener(v -> showLog());
        other.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Use this device as the tablet (the player)? The helper stops.")
                .setPositiveButton("Switch", (d, w) -> {
                    HelperService.stop(this);
                    prefs.setHelperOn(false);
                    prefs.setMode("tablet");
                    openPlayer();
                })
                .setNegativeButton("Cancel", null).show());
        setContentView(col);
        refresh();
    }

    private void showLog() {
        TikTokBridge br = TikTokBridge.get(this);
        String text = "Page: " + br.state() + (br.captcha() ? "  (TikTok wants a check)" : "") + "\nLives found: " + br.feedSize()
                + "\n\nWhat the page asked TikTok for:\n" + br.seenText() + "\n\nLog:\n" + Diag.dump();
        TextView t = Ui.text(this, text, 12, Color.WHITE);
        t.setTextIsSelectable(true);
        t.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("TikLive log").setView(sv)
                .setPositiveButton("Close", null)
                .setNeutralButton("Copy", (d, w) -> {
                    android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("TikLive log", text));
                }).show();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); main.postDelayed(this, 2000); }
    };

    /**
     * The tablet wakes the helper over the hotspot, so its small listener must stay alive while the phone sleeps.
     * Asks once to let TikLive run in the background (Android otherwise cuts its network and may stop it).
     */
    private void askBatteryOnce() {
        android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
        android.content.SharedPreferences sp = getSharedPreferences("tiklive", MODE_PRIVATE);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName()) || sp.getBoolean("askedBattery", false)) return;
        sp.edit().putBoolean("askedBattery", true).apply();
        openBatterySetting();
    }

    private void openBatterySetting() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            Diag.log("battery setting screen missing: " + e);
        }
    }

    /** Lock the helper to the tablet that talked to it last, or open it to every device again. */
    private void toggleLock() {
        if (!prefs.lockedKey().isEmpty()) {
            prefs.setLockedKey("");
            Toast.makeText(this, "Unlocked: any device on the network may use the helper.", Toast.LENGTH_LONG).show();
        } else if (HelperService.lastKey.isEmpty()) {
            Toast.makeText(this, "Open TikLive on the tablet first, so this phone knows it.", Toast.LENGTH_LONG).show();
        } else {
            prefs.setLockedKey(HelperService.lastKey);
            Toast.makeText(this, "Locked: only the tablet that last used this phone gets answers.", Toast.LENGTH_LONG).show();
        }
        refresh();
    }

    private void refresh() {
        if (status == null) return;
        if (lockBtn != null) lockBtn.setText(prefs.lockedKey().isEmpty() ? "Lock the helper to my tablet (optional)" : "Locked to your tablet: Unlock");
        boolean on = HelperService.isRunning();
        TikTokBridge br = TikTokBridge.get(this);
        String s = on ? "On · " + HelperService.served.get() + " requests from the tablet"
                + (HelperService.lastClient.isEmpty() ? "" : " (" + HelperService.lastClient + ")")
                : "Off. The tablet can't find lives while this is off.";
        if (on && HelperService.isAsleep()) s += "\nAsleep: it wakes by itself when you open TikLive on the tablet.";
        if (on && HelperService.portBusy()) s += "\nPort " + HelperService.PORT + " is busy, so the tablet can't connect. Restart the phone.";
        if (on && br.captcha()) s += "\nTikTok wants a check: tap Show TikTok page.";
        status.setText(s);
        toggle.setText(on ? "Turn helper off (the tablet can't wake it then)" : "Turn helper on");
    }

    /** Checks GitHub for a newer TikLive and installs it (silently on a recent Android, else after one tap). */
    private void updateNow(Button b) {
        if (!Updater.mayInstall(this)) {
            Toast.makeText(this, Updater.NEEDS_ALLOW, Toast.LENGTH_LONG).show();
            if (!Updater.openInstallSettings(this)) Toast.makeText(this, "No settings page for that on this phone: Settings, Apps, Special access.", Toast.LENGTH_LONG).show();
            return;
        }
        final CharSequence label = b.getText();
        b.setEnabled(false);
        b.setText("Checking GitHub…");
        new Thread(() -> {
            String r = Updater.update(getApplicationContext());
            main.post(() -> {
                b.setEnabled(true);
                b.setText(label);
                Toast.makeText(this, r, Toast.LENGTH_LONG).show();
            });
        }, "update").start();
    }

    /** Takes the TikTok page off the screen (it stays loaded for the helper, or is closed when the helper is off). */
    private void hidePage() {
        TikTokBridge.get(this).detach();
        if (!HelperService.isRunning()) TikTokBridge.get(this).destroy();   // helper off: nothing else closes it
        pageBox.setVisibility(View.GONE);
        helpText.setVisibility(View.VISIBLE);
        pageBtn.setText("Show TikTok page");
    }

    @Override protected void onStart() { super.onStart(); Updater.activityStarted(); }

    @Override protected void onResume() {
        super.onResume();
        main.post(tick);
        if (battBtn != null) {
            android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
            battBtn.setVisibility(pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName()) ? View.VISIBLE : View.GONE);
        }
    }
    @Override protected void onPause() { main.removeCallbacks(tick); super.onPause(); }

    /** Leaving the screen with the page still attached would keep it running (and loading pictures) for good. */
    @Override protected void onStop() {
        if (pageBox != null && pageBox.getVisibility() == View.VISIBLE) hidePage();
        Updater.activityStopped();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (pageBox != null && pageBox.getVisibility() == View.VISIBLE) {
            TikTokBridge.get(this).detach();
            if (!HelperService.isRunning()) TikTokBridge.get(this).destroy();
        }
        super.onDestroy();
    }

    private LinearLayout column() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(Color.BLACK);
        int p = Ui.dp(this, 20);
        col.setPadding(p, p * 2, p, p);
        return col;
    }

    private LinearLayout.LayoutParams wide() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginEnd(Ui.dp(this, 6));
        return lp;
    }
}
