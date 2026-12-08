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
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebExtension;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional companion of TikLive (experimental). GeckoView opens TikTok's own live pages (For You, Following, search, login: the user
 * logs in ON TIKTOK'S PAGE, this app never sees credentials). A built-in extension (assets/tiklive-ext) passively reads the live
 * rooms the page itself loads. "Play N" or tapping a live hands the whole list to TikLive (it swipes through them with its light
 * player) and this process is killed so the engine's RAM is free. Java on purpose (Gecko 162 is Kotlin 2.4, :app is 2.2).
 */
public class DiscoverActivity extends Activity {
    private static final String TIKLIVE = "io.github.tjshea90.tiklive";
    private static final String ACTION_QUEUE = "io.github.tjshea90.tiklive.action.QUEUE";
    private static final String START = "https://www.tiktok.com/live";
    private static final Pattern LIVE = Pattern.compile("^https?://(www\\.|m\\.)?tiktok\\.com/@([A-Za-z0-9._]{1,64})/live", Pattern.CASE_INSENSITIVE);
    private static final int MAX_ROOMS = 80, MAX_DEBUG = 80;

    private static GeckoRuntime runtime;                 // one per process
    private static boolean extensionRequested;
    private GeckoSession session;
    private Button playBtn;
    private boolean desktop = true;
    private boolean canGoBack;
    private boolean handedOff;
    private String source = "browse";
    private final Handler handler = new Handler(Looper.getMainLooper());

    /** rooms in the order TikTok showed them (insertion order), lower-case username -> room */
    private final Map<String, String[]> rooms = new LinkedHashMap<>();   // [user, title, viewers]
    private final ArrayList<String> debug = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (runtime == null) runtime = GeckoRuntime.create(getApplicationContext());
        installExtension();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0E0E12);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(button("For You", v -> load(START, "foryou")), weight());
        bar.addView(button("Following", v -> load(START + "/following", "following")), weight());
        playBtn = button("Play 0", v -> sendQueue(null));
        bar.addView(playBtn, weight());
        bar.addView(button("Menu", v -> showMenu()), weight());
        bar.addView(button("Close", v -> shutdownAndExit()), weight());
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        GeckoView view = new GeckoView(this);
        session = newSession();
        view.setSession(session);
        root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        load(startUrl(getIntent()), modeOf(getIntent()));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handedOff = false;
        load(startUrl(intent), modeOf(intent));
    }

    private void load(String url, String mode) {
        if (!mode.equals(source)) { rooms.clear(); updatePlay(); }
        source = mode;
        session.loadUri(url);
    }

    /** The page TikLive asked for. The activity is exported: only https tiktok.com pages are accepted. */
    private static String startUrl(Intent intent) {
        String u = intent == null ? null : intent.getStringExtra("url");
        if (u == null) return START;
        Uri uri = Uri.parse(u);
        String host = uri.getHost();
        boolean ok = "https".equals(uri.getScheme()) && host != null && (host.equals("tiktok.com") || host.endsWith(".tiktok.com"));
        return ok ? u : START;
    }

    private static String modeOf(Intent intent) {
        String m = intent == null ? null : intent.getStringExtra("mode");
        return m == null ? "browse" : (m.length() > 12 ? "browse" : m);
    }

    // ---- extension: reads the rooms the page loads ----

    private void installExtension() {
        if (extensionRequested) return;
        extensionRequested = true;
        runtime.getWebExtensionController().installBuiltIn("resource://android/assets/tiklive-ext/").accept(
                ext -> { if (ext != null) ext.setMessageDelegate(messages, "tiklive"); log("extension installed"); },
                err -> log("extension install failed: " + err));
    }

    private final WebExtension.MessageDelegate messages = new WebExtension.MessageDelegate() {
        @Nullable
        @Override
        public GeckoResult<Object> onMessage(@NonNull String nativeApp, @NonNull Object message, @NonNull WebExtension.MessageSender sender) {
            if (message instanceof JSONObject) handler.post(() -> handleMessage((JSONObject) message));
            return null;
        }
    };

    private void handleMessage(JSONObject m) {
        try {
            String type = m.optString("type");
            if ("debug".equals(type)) { log(m.optString("line")); return; }
            if (!"rooms".equals(type)) return;
            JSONArray arr = m.optJSONArray("rooms");
            if (arr == null) return;
            int added = 0;
            for (int i = 0; i < arr.length() && rooms.size() < MAX_ROOMS; i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                String user = r.optString("user");
                String key = user.toLowerCase();
                String title = r.optString("title");
                int viewers = r.optInt("viewers", 0);
                String[] old = rooms.get(key);
                if (old == null) { rooms.put(key, new String[]{user, title, String.valueOf(viewers)}); added++; }
                else {   // keep the richer data when the same creator comes from the network and from the page
                    if (old[1].isEmpty() && !title.isEmpty()) old[1] = title;
                    if ("0".equals(old[2]) && viewers > 0) old[2] = String.valueOf(viewers);
                }
            }
            if (added > 0) updatePlay();
        } catch (Throwable t) { log("message error " + t); }
    }

    private void updatePlay() { playBtn.setText("Play " + rooms.size()); }

    private void log(String line) {
        if (debug.size() >= MAX_DEBUG) debug.remove(0);
        debug.add(line);
    }

    // ---- browser ----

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
                // a tap on a card; automatic redirects are left alone (the page may bounce /live to the first live)
                if (!request.isRedirect && request.isDirectNavigation == false && handOffUri(request.uri)) return GeckoResult.deny();
                return GeckoResult.allow();
            }

            // TikTok's web app routes client-side: a tapped card only changes the location. Only taps count (hasUserGesture).
            @Override
            public void onLocationChange(@NonNull GeckoSession session, @Nullable String url,
                                         @NonNull List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                                         @NonNull Boolean hasUserGesture) {
                if (url != null && hasUserGesture) handOffUri(url);
            }

            @Override
            public void onCanGoBack(@NonNull GeckoSession session, boolean can) { canGoBack = can; }
        });
        s.open(runtime);
        return s;
    }

    private boolean handOffUri(String uri) {
        if (handedOff || uri == null) return handedOff;
        Matcher m = LIVE.matcher(uri);
        return m.find() && sendQueue(m.group(2));
    }

    /** Gives TikLive every room seen so far (the tapped one first, if any) and ends this process. */
    private boolean sendQueue(@Nullable String first) {
        if (handedOff) return true;
        ArrayList<String> users = new ArrayList<>(), titles = new ArrayList<>();
        ArrayList<Integer> viewers = new ArrayList<>();
        if (first != null) { users.add(first); String[] r = rooms.get(first.toLowerCase()); titles.add(r == null ? "" : r[1]); viewers.add(r == null ? 0 : Integer.parseInt(r[2])); }
        for (String[] r : rooms.values()) {
            if (users.size() >= 60) break;
            if (first != null && r[0].equalsIgnoreCase(first)) continue;
            users.add(r[0]); titles.add(r[1]); viewers.add(Integer.parseInt(r[2]));
        }
        if (users.isEmpty()) { Toast.makeText(this, "No lives found on this page yet. Menu > Debug log shows what TikTok's page loaded.", Toast.LENGTH_LONG).show(); return false; }
        int[] v = new int[viewers.size()];
        for (int i = 0; i < v.length; i++) v[i] = viewers.get(i);
        Intent i = new Intent(ACTION_QUEUE).setPackage(TIKLIVE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("users", users.toArray(new String[0])).putExtra("titles", titles.toArray(new String[0]))
                .putExtra("viewers", v).putExtra("source", source);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "TikLive isn't installed.", Toast.LENGTH_LONG).show();
            return false;
        }
        handedOff = true;
        handler.postDelayed(this::shutdownAndExit, 600);
        return true;
    }

    // ---- menu / diagnostics ----

    private void showMenu() {
        String[] items = {"Memory use", "Debug log (what TikTok's page loaded)", desktop ? "Switch to mobile site" : "Switch to desktop site", "Sign in to TikTok", "Search TikTok LIVE…"};
        new AlertDialog.Builder(this).setItems(items, (d, which) -> {
            switch (which) {
                case 0: showMemory(); break;
                case 1: showDebug(); break;
                case 2: toggleMode(); break;
                case 3: load("https://www.tiktok.com/login", "login"); break;
                default: Toast.makeText(this, "Use Search in TikLive: it opens the search page for your keyword.", Toast.LENGTH_LONG).show();
            }
        }).show();
    }

    private void toggleMode() {
        desktop = !desktop;
        session.getSettings().setUserAgentMode(desktop ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
        session.getSettings().setViewportMode(desktop ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
        session.reload();
    }

    /** URL paths + JSON key shapes only (no values, no query strings, no cookies): safe to paste into a chat. */
    private void showDebug() {
        StringBuilder sb = new StringBuilder("rooms collected: ").append(rooms.size()).append(", mode: ").append(source).append("\n\n");
        for (int i = debug.size() - 1; i >= 0; i--) sb.append(debug.get(i)).append("\n");
        TextView tv = new TextView(this);
        tv.setText(sb.toString()); tv.setTextIsSelectable(true); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); tv.setPadding(32, 24, 32, 24);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle("Debug log").setView(sv).setPositiveButton(android.R.string.ok, null).show();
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
        // give Gecko a moment to write the login cookies to disk, then take the engine's child processes down with us
        handler.postDelayed(() -> Process.killProcess(Process.myPid()), 1500);
    }

    @Override
    public void onBackPressed() {
        if (canGoBack) session.goBack(); else shutdownAndExit();
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text); b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); b.setAllCaps(false); b.setOnClickListener(l);
        b.setPadding(4, 0, 4, 0);
        return b;
    }

    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, (int) (48 * getResources().getDisplayMetrics().density), 1f); }
}
