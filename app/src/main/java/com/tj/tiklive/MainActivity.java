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
    private Button pageBtn, battBtn, lockBtn, loginBtn, reloadBtn, passBtn;
    private TextView signText;                // under the sign-in button: what the sign-in page said (a block, a refusal)
    private String shownSignNote = "";
    private TextView helpText;
    private ScrollView controls;              // the buttons scroll; the TikTok page, when shown, takes the rest
    private boolean signedIn;                 // read when the screen opens and after sign-in / sign-out (a cookie read)
    private String shownStatus = "";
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
        android.content.Context app = getApplicationContext();
        SpeedUp.later(app, x -> Diag.log(SpeedUp.status(app)));

        LinearLayout outer = column();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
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
        col.addView(heading("TABLET LINK"));

        // Shown only while Android may still stop the helper in the background (the one-time prompt may have been dismissed).
        battBtn = Ui.button(this, "Allow background · Android may stop the helper when the phone sleeps", false);
        battBtn.setVisibility(View.GONE);
        battBtn.setOnClickListener(v -> openBatterySetting());
        LinearLayout.LayoutParams blp = wide();
        blp.topMargin = Ui.dp(this, 8);
        col.addView(battBtn, blp);

        col.addView(heading("TIKTOK"));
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

        Button login = Ui.button(this, "", false);
        loginBtn = login;
        signedIn = TikTokBridge.signedIn();
        login.setOnClickListener(v -> {
            TikTokBridge br = TikTokBridge.get(this);
            if (br.manualBusy()) { hidePage(); return; }          // "Done signing in"
            // Round 13: an expired sign-in opens the sign-in page again (signing out first would only add a step).
            if (signedIn && !Reco.EXPIRED.equals(br.accountState())) {
                new AlertDialog.Builder(this)
                        .setMessage("Sign out of TikTok on this phone? Browse on the tablet then stops using your account's recommendations "
                                + "(For You, Following) and falls back to TikLive's own picks, and sending chat stops working, until you sign in again.")
                        .setPositiveButton("Sign out", (d, w) -> {
                            if (pageBox.getVisibility() == View.VISIBLE) showPage(false);    // the signed-in page closes
                            br.signOut(() -> {
                                signedIn = TikTokBridge.signedIn();
                                Toast.makeText(this, signedIn ? "Sign out did not finish: try again." : "Signed out.", Toast.LENGTH_SHORT).show();
                                refresh();
                            });
                        })
                        .setNegativeButton("Cancel", null).show();
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle("Sign in on the phone")
                    .setMessage("This opens TikTok's sign-in page here, with every choice TikTok offers (Google, QR code, phone / email / "
                            + "username). Google may refuse a page inside an app (\"This browser or app may not be secure\"): then use email, "
                            + "or on the tablet ⚙ › Sign in with the TikTok app (scan a code with TikTok on this phone).\n\n"
                            + "Press Done signing in when finished. While the page is open for you, the tablet waits (up to 10 minutes).\n\n"
                            + "Your account is used by this phone's page only: never sign in on the tablet. TikTok may treat a sign-in "
                            + "from a hidden page as unusual. Once signed in, the tablet's Browse uses your account: TikTok's For You, the "
                            + "accounts you follow, and TikTok's LIVE feed for you.")
                    .setPositiveButton("Open sign-in", (d, w) -> {
                        br.attachTo(pageBox);
                        br.openLogin();
                        showPage(true);
                        refresh();
                    })
                    .setNegativeButton("Cancel", null).show();
        });
        LinearLayout.LayoutParams llp = wide();
        llp.topMargin = Ui.dp(this, 8);
        col.addView(login, llp);
        signText = Ui.text(this, "", 13, 0xFFFFD54F);
        signText.setVisibility(View.GONE);
        col.addView(signText);
        reloadBtn = Ui.button(this, "Reload sign-in page", false);
        reloadBtn.setVisibility(View.GONE);
        reloadBtn.setOnClickListener(v -> {
            TikTokBridge br = TikTokBridge.get(this);
            if (!br.manualBusy()) { refresh(); return; }
            br.attachTo(pageBox);
            br.reloadLogin();
            showPage(true);
        });
        LinearLayout.LayoutParams rlp = wide();
        rlp.topMargin = Ui.dp(this, 6);
        col.addView(reloadBtn, rlp);

        // Round 12 F3: shown while TikTok's check (or a pause it began) holds TikLive back: the owner passed it, go on now.
        passBtn = Ui.button(this, "I passed the check: go on now", true);
        passBtn.setVisibility(View.GONE);
        passBtn.setOnClickListener(v -> {
            TikTokBridge.get(this).passedCheck();
            Toast.makeText(this, "TikLive goes on. If TikTok still shows the check, it pauses again.", Toast.LENGTH_LONG).show();
            refresh();
        });
        LinearLayout.LayoutParams plp = wide();
        plp.topMargin = Ui.dp(this, 6);
        col.addView(passBtn, plp);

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


        TextView help = Ui.text(this,
                "Leave this on. It rests by itself when TikLive closes on the tablet and wakes when it opens. The tablet joins the phone's hotspot and finds the phone by itself.\n\n"
                        + "To send one live: open it in the TikTok app, tap Share, then TikLive.\n\n"
                        + "If TikTok asks for a check, tap Show TikTok page and do it here. Never sign in on the tablet.",
                14, 0xFF999999);
        help.setPadding(0, Ui.dp(this, 14), 0, 0);
        col.addView(help);
        helpText = help;

        // Round 12 F10: the switch for hiding this app's name from TikTok's page (applies when the helper page is next made).
        android.widget.CheckBox hide = new android.widget.CheckBox(this);
        hide.setText("Hide this app's name from TikTok's page (untested; applies when the helper page is next opened)");
        hide.setTextColor(0xFF999999);
        hide.setChecked(prefs.hideAppName());
        hide.setOnCheckedChangeListener((b, on) -> prefs.setHideAppName(on));
        col.addView(hide);

        controls = new ScrollView(this);
        controls.addView(col);
        outer.addView(controls, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        pageBox = new FrameLayout(this);
        pageBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams pb = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f);
        pb.topMargin = Ui.dp(this, 10);
        outer.addView(pageBox, pb);

        page.setOnClickListener(v -> {
            if (pageBox.getVisibility() == View.VISIBLE) {
                hidePage();
            } else {
                TikTokBridge br = TikTokBridge.get(this);
                br.attachTo(pageBox);
                br.showLive(false);
                showPage(true);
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
        setContentView(outer);
        refresh();
    }

    /** A small cyan heading between groups of buttons. */
    private TextView heading(String text) {
        TextView t = Ui.text(this, text, 12, 0xFF25F4EE);
        t.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 4));
        return t;
    }

    /** The TikTok page on screen (below the buttons, which keep a scrolling strip) or off it. */
    private void showPage(boolean on) {
        pageBox.setVisibility(on ? View.VISIBLE : View.GONE);
        helpText.setVisibility(on ? View.GONE : View.VISIBLE);
        pageBtn.setText(on ? "Hide page" : "Show TikTok page");
    }

    private void showLog() {
        TikTokBridge br = TikTokBridge.get(this);
        String text = "Page: " + br.state() + (br.captcha() ? "  (TikTok wants a check)" : "") + "\nLives found: " + br.feedSize()
                + "\n\n" + Discover.STATS.report() + "\nWhat the page asked TikTok for:\n" + br.seenText() + "\n\nLog:\n" + Diag.dump();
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
        @Override public void run() { refresh(); main.postDelayed(this, 5000); }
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

    /** Every 5 s while the screen shows: texts are set only when they changed (no relayout otherwise). */
    private void refresh() {
        if (status == null) return;
        // Round 12 F24: the lock is what sending chat from the tablet needs (Pairing.needsLock), so it says so.
        setIfChanged(lockBtn, prefs.lockedKey().isEmpty() ? "Lock the helper to my tablet (needed to send chat)" : "Locked to your tablet: Unlock");
        boolean on = HelperService.isRunning();
        TikTokBridge br = TikTokBridge.get(this);
        boolean signing = br.manualBusy();
        signedIn = TikTokBridge.signedIn();           // a cookie read (about 1 ms): a QR sign-in from the tablet shows here too
        String note = br.signNote();
        if (!note.equals(shownSignNote)) {
            if (!note.isEmpty()) Toast.makeText(this, note, Toast.LENGTH_LONG).show();
            shownSignNote = note;
            signText.setText(note);
            signText.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (reloadBtn != null) reloadBtn.setVisibility(signing && !br.qrMode() ? View.VISIBLE : View.GONE);
        if (passBtn != null) {
            int vis = on && !signing && (br.captcha() || br.pauseActive()) ? View.VISIBLE : View.GONE;
            if (passBtn.getVisibility() != vis) passBtn.setVisibility(vis);
        }
        String s = on ? "On · " + HelperService.served.get() + " requests from the tablet"
                + (HelperService.lastClient.isEmpty() ? "" : " (" + HelperService.lastClient + ")")
                : "Off. The tablet can't find lives while this is off.";
        if (on && HelperService.isAsleep()) s += "\nAsleep: it wakes by itself when you open TikLive on the tablet.";
        if (on && HelperService.portBusy()) s += "\nPort " + HelperService.PORT + " is busy, so the tablet can't connect. Restart the phone.";
        if (on && br.captcha()) s += "\nTikTok wants a check: tap Show TikTok page.";
        else if (on && br.pauseActive()) s += "\n" + br.backoffWords();
        if (signing) s += br.qrMode() ? "\nThe tablet shows a sign-in code: scan it with the TikTok app on this phone."
                : "\nSign-in mode: the tablet waits until you press Done signing in.";
        s += "\n" + accountLine(signedIn, br.accountState(), br.accountName());
        if (on) s += "\nTablet's taste: " + TikTokBridge.phoneModelText();     // Round 16 (F17 e): what the tablet sent
        if (!s.equals(shownStatus)) { shownStatus = s; status.setText(s); }
        setIfChanged(toggle, on ? "Turn helper off completely (the tablet can't wake it until you turn it on here)" : "Turn helper on");
        boolean expired = Reco.EXPIRED.equals(br.accountState());
        setIfChanged(loginBtn, signing ? "Done signing in" : expired ? "Sign in to TikTok again (the sign-in expired)"
                : signedIn ? "Signed in to TikTok · Sign out" : "Sign in to TikTok (your recommendations, Following and chat)");
        offerLockOnce();
    }

    /** Round 13: the phone screen's line about the TikTok account (what Browse on the tablet uses). Pure. */
    static String accountLine(boolean cookie, String state, String name) {
        if (!cookie) return "Not signed in to TikTok: the tablet's Browse shows TikTok's general lives with TikLive's own picks. "
                + "Sign in to use your account's For You and Following.";
        if (Reco.EXPIRED.equals(state)) return "TikTok says the sign-in on this phone has expired: sign in again so Browse uses your account.";
        String who = Reco.cleanName(name).isEmpty() ? "" : " as @" + Reco.cleanName(name);
        return "Signed in to TikTok" + who + ": the tablet's Browse uses your account's For You and Following.";
    }

    private static void setIfChanged(TextView v, String text) {
        if (v != null && !text.contentEquals(v.getText())) v.setText(text);
    }

    /** The first time a tablet has talked to this phone, offer the lock once (it stays optional). */
    private void offerLockOnce() {
        if (prefs.lockOffered() || HelperService.lastKey.isEmpty() || !prefs.lockedKey().isEmpty()) return;
        prefs.setLockOffered();
        new AlertDialog.Builder(this)
                .setTitle("Lock to your tablet?")
                .setMessage("A tablet just used this phone. Lock the helper so only that tablet gets answers? Sending chat from the tablet needs this. (You can change this any time.)")
                .setPositiveButton("Lock", (d, w) -> toggleLock())
                .setNegativeButton("Not now", null).show();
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

    /**
     * Takes the TikTok page off the screen (it stays loaded for the helper, or is closed when the helper is off). In
     * sign-in mode this is "Done": the page goes back to the helper and says whether the sign-in worked.
     */
    private void hidePage() { hidePage(true); }

    /** {@code finish}: false when only leaving the screen (to fetch an email code, say): sign-in mode stays on. */
    private void hidePage(boolean finish) {
        TikTokBridge br = TikTokBridge.get(this);
        if (finish && br.manualBusy()) {
            String host = LoginGuard.host(br.pageUrl());
            signedIn = br.finishLogin();
            Toast.makeText(this, (signedIn ? "Signed in. Browse on the tablet now uses your TikTok account's recommendations, and chat can be sent."
                    : "Not signed in. The tablet still works, with TikLive's own picks instead of your account's.")
                    + "\n(page: " + (host.isEmpty() ? "none" : host) + ", session found: " + (signedIn ? "yes" : "no") + ")", Toast.LENGTH_LONG).show();
        }
        br.detach();
        // Helper off, or asleep (the tablet is closed): nothing else would close the page, so it goes now. Never
        // while the owner is still signing in (they may only have left to fetch an email code).
        if ((!HelperService.isRunning() || HelperService.isAsleep()) && !br.manualBusy()) br.destroy();
        showPage(false);
        refresh();
    }

    @Override protected void onStart() {
        super.onStart();
        Updater.activityStarted();
        // Back from another app in the middle of signing in (an email code): the sign-in page comes back (helper on
        // or off). Sign-in mode over (10 minutes) with the helper off or asleep: nothing else would close the page, so it goes.
        if (pageBox != null && pageBox.getVisibility() != View.VISIBLE) {
            TikTokBridge br = TikTokBridge.get(this);
            if (br.manualBusy() && !br.qrMode()) {
                br.attachTo(pageBox);
                showPage(true);
            } else if ((!HelperService.isRunning() || HelperService.isAsleep()) && !br.manualBusy()) {   // round 18 F1: asleep too, as hidePage
                br.destroy();
            }
        }
    }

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
        if (pageBox != null && pageBox.getVisibility() == View.VISIBLE) hidePage(false);
        Updater.activityStopped();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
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
