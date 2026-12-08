package app.tiklive.discover;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional companion of TikLive. Opens https://www.tiktok.com/live in GeckoView so the user can browse, search, pick categories
 * and sign in on TikTok's OWN page (this app never sees credentials). As soon as the page goes to /@name/live the live is handed
 * to TikLive (ACTION_VIEW, explicit package) and this whole process is killed, so the engine's RAM is free while TikLive plays.
 * Experimental: needs a measurement on the tablet (see HANDOFF.md). Java on purpose (Gecko 162 is Kotlin 2.4, :app is 2.2).
 */
public class DiscoverActivity extends Activity {
    private static final String TIKLIVE = "io.github.tjshea90.tiklive";
    private static final String START = "https://www.tiktok.com/live";
    private static final Pattern LIVE = Pattern.compile("^https?://(www\\.|m\\.)?tiktok\\.com/@([A-Za-z0-9._]{1,64})/live", Pattern.CASE_INSENSITIVE);

    private static GeckoRuntime runtime;   // one per process
    private GeckoSession session;
    private boolean desktop = true;
    private boolean canGoBack;
    private boolean handedOff;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (runtime == null) runtime = GeckoRuntime.create(getApplicationContext());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0E0E12);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(button("Live", v -> session.loadUri(START)), weight());
        bar.addView(button("Desktop", v -> toggleMode((Button) v)), weight());
        bar.addView(button("RAM", v -> showMemory()), weight());
        bar.addView(button("Close", v -> shutdownAndExit()), weight());
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        GeckoView view = new GeckoView(this);
        session = newSession();
        view.setSession(session);
        root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        session.loadUri(startUrl(getIntent()));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handedOff = false;
        session.loadUri(startUrl(intent));
    }

    /** The page TikLive asked for (browse / search / category). The activity is exported: only https tiktok.com pages are accepted. */
    private static String startUrl(Intent intent) {
        String u = intent == null ? null : intent.getStringExtra("url");
        if (u == null) return START;
        Uri uri = Uri.parse(u);
        String host = uri.getHost();
        boolean ok = "https".equals(uri.getScheme()) && host != null && (host.equals("tiktok.com") || host.endsWith(".tiktok.com"));
        return ok ? u : START;
    }

    private GeckoSession newSession() {
        GeckoSessionSettings settings = new GeckoSessionSettings.Builder()
                .userAgentMode(desktop ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP : GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(desktop ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP : GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build();
        GeckoSession s = new GeckoSession(settings);
        s.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Nullable
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(@NonNull GeckoSession session, @NonNull LoadRequest request) {
                return handOff(request.uri) ? GeckoResult.deny() : GeckoResult.allow();
            }

            // TikTok's web app routes client-side (no load request when a live card is tapped), so watch the location too
            @Override
            public void onLocationChange(@NonNull GeckoSession session, @Nullable String url,
                                         @NonNull List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                                         @NonNull Boolean hasUserGesture) {
                if (url != null) handOff(url);
            }

            @Override
            public void onCanGoBack(@NonNull GeckoSession session, boolean can) { canGoBack = can; }
        });
        s.open(runtime);
        return s;
    }

    /** /@name/live -> TikLive plays it; this process then dies. Returns true when the navigation was handed over. */
    private boolean handOff(String uri) {
        if (handedOff || uri == null) return handedOff;
        Matcher m = LIVE.matcher(uri);
        if (!m.find()) return false;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.tiktok.com/@" + m.group(2) + "/live"))
                .setPackage(TIKLIVE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "TikLive isn't installed.", Toast.LENGTH_LONG).show();
            return false;
        }
        handedOff = true;
        handler.postDelayed(this::shutdownAndExit, 500);
        return true;
    }

    private void toggleMode(Button b) {
        desktop = !desktop;
        b.setText(desktop ? "Desktop" : "Mobile");
        session.getSettings().setUserAgentMode(desktop ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
        session.getSettings().setViewportMode(desktop ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
        session.reload();
    }

    /** Total PSS of every process of this app (parent + Gecko content/GPU/socket processes), on demand only. */
    private void showMemory() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        StringBuilder sb = new StringBuilder();
        long total = 0;
        List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
        if (procs != null) for (ActivityManager.RunningAppProcessInfo p : procs) {
            if (!p.processName.startsWith(getPackageName())) continue;
            Debug.MemoryInfo[] mi = am.getProcessMemoryInfo(new int[]{p.pid});
            long kb = mi.length > 0 ? mi[0].getTotalPss() : 0;
            total += kb;
            sb.append(p.processName.replace(getPackageName(), "main")).append(": ").append(kb / 1024).append(" MB\n");
        }
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(info);
        sb.append("\nTotal: ").append(total / 1024).append(" MB\nFree RAM on the tablet: ").append(info.availMem / (1024 * 1024)).append(" MB");
        new AlertDialog.Builder(this).setTitle("Memory (PSS)").setMessage(sb.toString()).setPositiveButton(android.R.string.ok, null).show();
    }

    private void shutdownAndExit() {
        try { runtime.shutdown(); } catch (Throwable ignored) { }
        finishAndRemoveTask();
        Process.killProcess(Process.myPid());   // also takes the engine's child processes with it
    }

    @Override
    public void onBackPressed() {
        if (canGoBack) session.goBack(); else shutdownAndExit();
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text); b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); b.setAllCaps(false); b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, (int) (48 * getResources().getDisplayMetrics().density), 1f); }
}
