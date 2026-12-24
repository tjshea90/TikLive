package com.tj.tiklive;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * Tablet. Full-screen live video, swipe up for the next live and down for the one before, like TikTok LIVE.
 * The lives come from the phone helper (the LIVE feed, a search, favorites, or a share from the phone).
 * The tablet never signs in to TikTok; it only plays the stream address the phone found.
 */
public final class PlayerActivity extends Activity {
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";
    private static final long STALL_MS = 12_000;

    private Prefs prefs;
    private PhoneLink link;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Two workers for the phone's lists and lookups. Round 11 (T7): they end after 30 idle seconds (a fixed pool kept
    // both threads for the whole life of the screen, also in the background); a new task starts one again.
    private final ExecutorService bg = workers();

    /** The worker pool: two threads at most, each ending after 30 s without work, an unbounded queue as before (unit-tested). */
    static ExecutorService workers() {
        java.util.concurrent.ThreadPoolExecutor t = new java.util.concurrent.ThreadPoolExecutor(2, 2, 30, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>());
        t.allowCoreThreadTimeOut(true);
        return t;
    }

    private FrameLayout root;
    private SurfaceView surface;
    private TextView headline, title, center, where;
    private View overlay;
    private Button muteBtn, favBtn;

    private ExoPlayer player;
    private int videoW, videoH;

    // What we are swiping through.
    private String kind = "feed";       // feed | search | favorites | shared
    private String query = "";
    private final List<Room> list = new ArrayList<>();
    private final Set<String> keys = new HashSet<>();
    private int pos = -1;
    private boolean loadingMore, endOfList;
    private volatile int listGen;        // bumps when the list is replaced, so late answers are dropped
    private int fetched;                 // rooms the phone has handed out for this list (the next page starts here)
    private boolean fromShare;           // the one-item list came from a share on the phone
    private int autoSkips;               // rooms skipped in a row without the user asking

    // Playing.
    private Room room;
    private List<Room.Source> sources = new ArrayList<>();
    private int sourceIdx;
    private boolean reResolved;
    /** Round 16 (F1): this live was looked up on the phone BEFORE trying its sources (they were all unnamed FLVs). */
    private boolean preResolved;
    /** Round 16 (F17): when the live was asked for (tap or swipe), for the "tap to frame" log line; 0 when logged. */
    private long tapAt;
    private int triedSources;               // sources opened for this live so far (log only)
    private long resolveMs = -1;            // how long the phone's lookup took for this live (log only)
    private volatile int playGen;
    private long bufferingSince;
    private long sourceAt;                  // when the current source started (for the first-frame time in the log)
    private int rebuffers;                  // stalls after the first frame on this live (logged when it changes)
    private final java.util.ArrayDeque<Long> stallTimes = new java.util.ArrayDeque<>();   // stalls in the last 45 s (step down at 3)
    private final java.util.ArrayDeque<Long> dropTimes = new java.util.ArrayDeque<>();    // heavy frame-drop reports in the last 60 s (step down at 3)
    private String lastStreamText = "";     // "first frame 900 ms · 720p FLV · 2 stalls" for Settings
    private long firstFrameMs = -1;
    private boolean pausedByAudio;          // headphones out or another app took the sound: a tap resumes

    /** Buffer sizes (min, max, to start, to restart) for the stream mode: smooth, normal, low delay. */
    static int[] bufferFor(int mode) {
        switch (mode) {
            case 0: return new int[]{2500, 15000, 1000, 2000};
            case 2: return new int[]{1000, 5000, 500, 800};
            default: return new int[]{1500, 8000, 700, 1200};
        }
    }

    /** How far behind live an HLS stream aims to play, for the stream mode. */
    private int liveTarget() { int m = prefs.streamMode(); return m == 0 ? 5000 : m == 2 ? 2000 : 3000; }
    private final Map<String, Long> deadUntil = new HashMap<>();

    // The Browse grid (most viewers first, with covers). While it is open nothing plays and there is no player.
    private BrowseView browse;
    private boolean browseOpen, browseLoading;
    // Browse "All": the phone is still looking for lives (polled with /feedinfo while true); its last count; whether the
    // one automatic reload after it stopped was done for this list.
    private boolean phoneLooking, keptReloadDone;
    private int phoneTotal;
    private final Runnable feedInfoPoll = this::pollFeedInfo;
    // Browse failed (or is waiting) because the phone could not be reached: a new network link retries it at once.
    private boolean browseLinkDown;
    // Watches for a network link coming up while TikLive is on the screen (the tablet joining the phone's hotspot).
    private android.net.ConnectivityManager.NetworkCallback netWatch;
    private long netWatchFrom, netActedAt;
    private final Runnable onNewLink = this::newLink;

    private void newLink() {
        if (!started || destroyed) return;
        long now = SystemClock.elapsedRealtime();
        if (now - netActedAt < 5000) return;          // links flap: once per 5 s at most
        netActedAt = now;
        PhoneLink.networkChanged();
        Diag.log("network link up: waking the phone" + (browseOpen && browseLinkDown ? ", Browse again" : ""));
        tellPhone("/wake?p=0");
        if (browseOpen && browseLinkDown && !browseLoading) loadBrowse(true);
    }
    private CappedColumn chatRows;                     // the live's chat: one row per message, newest at the bottom
    private final List<TextView> chatRowViews = new ArrayList<>();
    private TextView chatState;                        // one light line: what the phone is doing with the chat
    private boolean chatHidden;                        // long-pressed away for this live: no rows, no /chat polls
    private LinearLayout chatBox;
    private boolean chatBig;
    private String chatUser = "";                      // whose chat is being read (so a re-resolve doesn't restart it)
    static final int CHAT_LINES = 8, CHAT_LINES_BIG = 15;
    private Button chatBtn;                            // "💬": send a chat message (only when switched on in Settings)
    private final java.util.ArrayDeque<CharSequence> chatShown = new java.util.ArrayDeque<>();
    private volatile int chatGen;                      // bumped to stop the chat reader of the live before
    private boolean browseViaBack;            // the grid was opened by Back from a live picked in it: Back again leaves
    private volatile java.util.concurrent.atomic.AtomicReference<java.net.HttpURLConnection> browseCall;   // the Browse request in flight (cancelled when the topic changes)
    private int browseGen;                    // bumped when the topic changes, so an older answer is dropped
    private int browseFetched;                // rooms the phone has handed out for the grid (More starts here)
    private long browseAt;
    private long lastAskAt;                   // when the last list request left for the phone
    private boolean forceSearch;              // ⟳ was pressed: the phone searches the topic again even if it was empty a moment ago

    private volatile boolean started;
    private volatile boolean destroyed;
    private volatile int shareSeq = -1;
    private int myCode;                        // this app's version number, to compare with the phone's
    private volatile boolean shareFirst = true;   // the next answer from the phone is the first since this screen was made
    private volatile int shareGen;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        link = new PhoneLink(this);
        shareSeq = prefs.shareSeq();
        myCode = Updater.installedCode(this);
        keepAwake(false);
        buildUi();
        Diag.log("tablet player opened; phone at " + link.base());
        // A topic that came back empty last time is not remembered: start on All instead of an empty tab.
        if (!Topics.ALL.equals(prefs.browseTopic()) && !prefs.topicWorked()) prefs.setBrowseTopic(Topics.ALL);
        if (prefs.openOnBrowse()) openBrowse(); else loadList("feed", "");
        android.content.Context app = getApplicationContext();
        SpeedUp.later(app, x -> Diag.log(SpeedUp.status(app)));
    }

    /** The QR sign-in code is on the screen and must stay visible to be scanned (round 11). Main thread. */
    private boolean qrKeepsScreen;

    /** The screen stays on while a live plays; on an error or empty screen it may sleep after a minute. */
    private final Runnable letSleep = () -> {
        // Round 11 review: not while the sign-in code shows (a live stopping behind the dialog used to clear the flag).
        if (!qrKeepsScreen) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    };

    private void keepAwake(boolean playing) {
        main.removeCallbacks(letSleep);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (!playing) main.postDelayed(letSleep, 60_000);
    }

    private Toast toast;

    private void toast(String s) {
        if (toast != null) toast.cancel();
        toast = Toast.makeText(this, s, Toast.LENGTH_SHORT);
        toast.show();
    }

    // ---------------------------------------------------------------- screen

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        surface = new SurfaceView(this);
        // Round 11 (T6): the video surface is there only while a player is (makePlayer shows it, dropPlayer hides it).
        surface.setVisibility(View.INVISIBLE);
        root.addView(surface, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        center = Ui.text(this, "", 17, Color.WHITE);
        center.setGravity(Gravity.CENTER);
        center.setShadowLayer(6, 0, 0, Color.BLACK);
        int p = Ui.dp(this, 24);
        center.setPadding(p, p, p, p);
        root.addView(center, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout ov = new LinearLayout(this);
        ov.setOrientation(LinearLayout.VERTICAL);
        ov.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));

        where = Ui.text(this, "", 13, 0xFFCCCCCC);
        where.setShadowLayer(5, 0, 0, Color.BLACK);
        where.setMaxLines(1);
        where.setEllipsize(TextUtils.TruncateAt.END);
        headline = Ui.text(this, "", 17, Color.WHITE);
        headline.setShadowLayer(6, 0, 0, Color.BLACK);
        headline.setMaxLines(2);
        headline.setEllipsize(TextUtils.TruncateAt.END);
        title = Ui.text(this, "", 14, 0xFFEEEEEE);
        title.setShadowLayer(6, 0, 0, Color.BLACK);
        title.setMaxLines(2);
        // Round 10: ✕ at the top right closes the live (or whatever screen is open) and goes to the home screen, Browse.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(where);
        texts.addView(headline);
        texts.addView(title);
        top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button homeX = Ui.pill(this, "✕");
        homeX.setContentDescription("Close and go to the home screen");
        homeX.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        homeX.setOnClickListener(v -> goHome());
        homeX.setOnLongClickListener(v -> { exitApp("held ✕"); return true; });     // round 14 F21
        LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        xlp.setMarginStart(Ui.dp(this, 8));
        top.addView(homeX, xlp);
        ov.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View spacer = new View(this);
        ov.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button browseBtn = Ui.pill(this, "Browse");
        Button forYou = Ui.pill(this, "LIVE");
        Button search = Ui.pill(this, "🔍");
        Button favs = Ui.pill(this, "Favorites");
        favBtn = Ui.pill(this, "☆");
        muteBtn = Ui.pill(this, "");
        Button next = Ui.pill(this, "Next");
        Button settings = Ui.pill(this, "⚙");
        chatBtn = Ui.pill(this, "💬");
        chatBtn.setContentDescription("Send a chat message");
        chatBtn.setVisibility(prefs.sendChat() ? View.VISIBLE : View.GONE);
        browseBtn.setContentDescription("Browse lives by viewers");
        forYou.setContentDescription("LIVE feed");
        search.setContentDescription("Search");
        favBtn.setContentDescription("Save to favorites");
        muteBtn.setContentDescription("Sound");
        next.setContentDescription("Next live");
        settings.setContentDescription("Settings");
        // Next and ⚙ first: on the 600 px screen the bar scrolls, and these two must never be off its edge.
        for (Button x : new Button[]{next, settings, browseBtn, forYou, search, favs, favBtn, muteBtn, chatBtn}) {
            x.setPadding(Ui.dp(this, 11), 0, Ui.dp(this, 11), 0);     // nine pills (the bar scrolls): a little tighter so they fit the 600 px screen
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(Ui.dp(this, 6));
            bar.addView(x, lp);
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setHorizontalFadingEdgeEnabled(true);           // a fade at the edge says more buttons are there
        hs.setFadingEdgeLength(Ui.dp(this, 24));
        hs.addView(bar);
        ov.addView(hs);
        overlay = ov;
        root.addView(ov, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // The live's chat, as TikTok shows it: bottom-left over the video, above the buttons. A sibling of the controls,
        // so hiding them (tap the video) leaves the chat. A line on top says what the phone is doing with the chat, so
        // an empty chat is never just invisible. Tap the chat for more lines (8 or 15).
        chatBox = new LinearLayout(this);
        chatBox.setOrientation(LinearLayout.VERTICAL);
        chatBox.setBackgroundColor(0x40000000);
        chatBox.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        chatState = Ui.text(this, "", 12, 0xFFDDDDDD);
        chatState.setShadowLayer(4, 0, 0, Color.BLACK);
        chatState.setMaxLines(1);
        chatState.setEllipsize(TextUtils.TruncateAt.END);
        // One row per message (2 lines at most each), bottom-anchored in a column of 8 (or 15) lines' height: the newest
        // message is always the bottom row and the oldest are clipped at the top, as in TikTok. (A single multi-line
        // TextView keeps its FIRST lines when it is too long, which hid the newest messages.)
        chatRows = new CappedColumn(this);
        for (int i = 0; i < CHAT_LINES_BIG; i++) {
            TextView row = Ui.text(this, "", 13, Color.WHITE);
            row.setShadowLayer(5, 0, 0, Color.BLACK);
            row.setMaxLines(2);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setVisibility(View.GONE);
            chatRows.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            chatRowViews.add(row);
        }
        chatRows.maxH = chatRowViews.get(0).getLineHeight() * CHAT_LINES;
        chatBox.addView(chatState);
        chatBox.addView(chatRows, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        chatBox.setVisibility(View.GONE);
        chatBox.setContentDescription("Live chat. Tap for more lines, hold to hide.");
        chatBox.setOnClickListener(v -> {
            if (chatHidden) { showChatAgain(); return; }
            chatBig = !chatBig;
            chatRows.maxH = chatRowViews.get(0).getLineHeight() * (chatBig ? CHAT_LINES_BIG : CHAT_LINES);
            showChatLines();
            chatRows.requestLayout();
        });
        chatBox.setOnLongClickListener(v -> { hideChat(); return true; });
        FrameLayout.LayoutParams cblp = new FrameLayout.LayoutParams(Ui.dp(this, 230), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        cblp.leftMargin = Ui.dp(this, 16);
        cblp.bottomMargin = Ui.dp(this, 76);       // above the pill bar (16 dp padding + a 48 dp pill + a gap)
        root.addView(chatBox, cblp);

        browseBtn.setOnClickListener(v -> openBrowse());
        forYou.setOnClickListener(v -> loadList("feed", ""));
        search.setOnClickListener(v -> askSearch());
        favs.setOnClickListener(v -> showFavorites());
        favBtn.setOnClickListener(v -> toggleFavorite());
        muteBtn.setOnClickListener(v -> setMuted(!prefs.muted()));
        next.setOnClickListener(v -> userStep(1));
        settings.setOnClickListener(v -> showSettings());
        chatBtn.setOnClickListener(v -> askChat());
        // Round 10: the creator's name opens their profile (posts, photos, Favorite), live or not.
        headline.setOnClickListener(v -> { if (room != null && !room.user.isEmpty()) openProfile(room.user); });
        updateMute();

        GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (pausedByAudio && player != null) {        // "Paused. Tap to resume."
                    pausedByAudio = false;
                    player.setPlayWhenReady(true);
                    say("");
                    main.removeCallbacks(watchdog);
                    main.postDelayed(watchdog, 1000);
                    return true;
                }
                overlay.setVisibility(overlay.getVisibility() == View.VISIBLE ? View.INVISIBLE : View.VISIBLE);
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e) { toggleFavorite(); return true; }
            @Override public void onLongPress(MotionEvent e) { markMenu(room); }
            @Override public boolean onFling(MotionEvent a, MotionEvent e, float vx, float vy) {
                if (a == null) return false;
                float dy = e.getY() - a.getY(), dx = e.getX() - a.getX();
                if (Math.abs(dy) > Ui.dp(PlayerActivity.this, 60) && Math.abs(dy) > Math.abs(dx)) {
                    userStep(dy < 0 ? 1 : -1);
                    return true;
                }
                return false;
            }
        });
        root.setOnTouchListener((v, e) -> gd.onTouchEvent(e));
        root.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> fitVideo());
        setContentView(root);
        immersive();
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    private void fitVideo() {
        int w = root.getWidth(), h = root.getHeight();
        if (w == 0 || h == 0) return;
        int vw = w, vh = h;
        if (videoW > 0 && videoH > 0) {
            float s = Math.min(w / (float) videoW, h / (float) videoH);
            vw = Math.round(videoW * s);
            vh = Math.round(videoH * s);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (lp.width != vw || lp.height != vh) {
            lp.width = vw;
            lp.height = vh;
            lp.gravity = Gravity.CENTER;
            surface.setLayoutParams(lp);
        }
    }

    private void say(String s) {
        center.setText(s);
        center.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void updateMute() {
        muteBtn.setText(prefs.muted() ? "🔇" : "🔊");
    }

    private void setMuted(boolean m) {
        prefs.setMuted(m);
        if (player != null) player.setVolume(m ? 0f : 1f);
        updateMute();
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        closedByX = false;
        closing = false;
        PhoneLink.openId = PhoneLink.newOpenId();       // round 14 F4: this opening's id (every request names it)
        Updater.activityStarted();
        keepAwake(false);
        if (browseOpen) {
            if (profileOpen()) {
                // Round 11 (T19): a profile is over the grid. The grid waits until it closes: no covers loading behind
                // it, and no list asked of the phone, whose one page the profile uses (and /wake below said p=0).
                gridWaits = true;
            } else {
                browse.onShow();           // the player is made only when something plays (see playRoom)
                // Back after a while: the grid shows lives that have ended by now, so ask again (as openBrowse does).
                if (browse.isEmpty() || SystemClock.elapsedRealtime() - browseAt > 60_000) loadBrowse(true);
                // Round 14 F7: a quick Home and back (no reload) left "still looking" with nobody asking (onStop removed it).
                else if (sweptTopic()) { sweepOpen = true; pollSoon(3000); }       // round 23: the search too (/wake goes first)
                lookAgainSoon();           // round 22 (F2): onStop took a waiting look away
            }
        } else if (room != null) {
            playRoom(room);
        } else if (!list.isEmpty() && pos < 0) {
            step(1);                   // the first page arrived while the app was in the background
        } else if (list.isEmpty() && !loadingMore && (kind.equals("feed") || kind.equals("search"))) {
            loadList(kind, query);
        }
        shareFirst = true;             // a share that waited while the app was away is only wanted if it is under 10 minutes old
        startShareWatch();
        // Always /wake: only /wake cancels a /sleep the phone is still waiting on (TikLive closed and opened again
        // within a minute). Right after a list request (which opens the phone's page itself) it says p=0, so the
        // phone does not load its LIVE page a second time and cancel the first load. Round 11: p=0 as well when the
        // screen coming back does not read the LIVE page next (a live with its chat, a profile, a topic): the phone
        // would load that page only to replace it a moment later, then keep it open up to 5 idle minutes.
        tellPhone(wakePath(SystemClock.elapsedRealtime() - lastAskAt <= 2000,
                livePageNext(browseOpen, profileOpen(), prefs.browseTopic(), kind, prefs.showChat())));
        watchNetwork(true);
    }

    /**
     * On the screen only: a link that comes up (Wi-Fi joined, tether up) wakes the phone and retries a Browse that
     * could not reach it, without waiting for ⟳. The links already up when it starts are ignored (onStart has just
     * asked). Fails softly: without it, the retries and ⟳ work as before.
     */
    private void watchNetwork(boolean on) {
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (cm == null) return;
        try {
            if (!on) {
                if (netWatch != null) cm.unregisterNetworkCallback(netWatch);
                netWatch = null;
                main.removeCallbacks(onNewLink);
                return;
            }
            if (netWatch != null) return;
            netWatchFrom = SystemClock.elapsedRealtime();
            netWatch = new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(android.net.Network n) {
                    if (SystemClock.elapsedRealtime() - netWatchFrom < 2000) return;    // the links that were already up
                    main.removeCallbacks(onNewLink);
                    main.postDelayed(onNewLink, 1500);          // let the address settle first
                }
            };
            // Wi-Fi (the phone's hotspot, Wi-Fi Direct) and Bluetooth tether, with or without internet.
            cm.registerNetworkCallback(new android.net.NetworkRequest.Builder()
                    .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(android.net.NetworkCapabilities.TRANSPORT_BLUETOOTH)
                    .build(), netWatch);
        } catch (Exception e) {
            netWatch = null;
            Diag.log("network watch off: " + e);
        }
    }

    /** "/wake", or "/wake?p=0" (wake, but do not open the LIVE page now) when a list request has just gone out. */
    static String wakePath(boolean listJustAsked) { return listJustAsked ? "/wake?p=0" : "/wake"; }

    /**
     * Round 11: "/wake" (the phone also opens its LIVE page, so the next list comes sooner) only when the screen now
     * showing reads that page next; otherwise "/wake?p=0" (wake only). Pure, unit-tested.
     */
    static String wakePath(boolean listJustAsked, boolean livePageNext) {
        return livePageNext ? wakePath(listJustAsked) : "/wake?p=0";
    }

    /**
     * Whether the screen now showing asks the phone's LIVE page next (round 11; pure, unit-tested): Browse "All" (its next
     * pages come from that page), or the LIVE swipe feed with chat off (its next page). Not a live with chat on (the
     * creator's own page is opened for the chat first), a profile (profile pages), or a topic (search pages).
     */
    static boolean livePageNext(boolean browseOpen, boolean profileOpen, String topic, String kind, boolean chatOn) {
        if (profileOpen) return false;
        if (browseOpen) return Topics.ALL.equals(topic);
        return "feed".equals(kind) && !chatOn;
    }

    /** The phone's last answer to /wake or /sleep when it said no (shown in Settings), "" when fine. */
    static volatile String wakeError = "";

    /** Wakes the phone helper or lets it sleep (it sleeps a minute after /sleep unless the tablet asks again). */
    private void tellPhone(String word) {
        // Its own short thread, not the shared pool: onDestroy shuts the pool down at once, and a /sleep queued behind
        // slow Browse or lookup calls would be dropped (the phone would then rest only after its 3-minute fallback).
        // /wake is tried again after 3 s and 8 s: the tablet often joins the hotspot just after the app opens. Each try
        // stops if the app left the screen meanwhile (then a /sleep is the latest word).
        final boolean wake = word.startsWith("/wake");
        final int g = shareGen;
        // Round 14 F4: a /sleep names the opening it ends now (a reopen meanwhile has a new id, which it must not close).
        final String path = wake ? word : PhoneLink.withOpen(word, PhoneLink.openId);
        new Thread(() -> {
            // /sleep is tried twice too: one lost packet must not leave the phone awake until its 3-minute fallback.
            // Round 14 F2: a third try at 8 s (two lost packets on a flapping hotspot left the phone up 3 minutes).
            long[] waits = wake ? WAKE_WAITS : SLEEP_WAITS;
            boolean helped = false;            // LinkMeter was asked to bring the phone helper back (round 10)
            for (int i = 0; i < waits.length; i++) {
                try {
                    if (waits[i] > 0) Thread.sleep(waits[i]);
                    JSONObject o;
                    // Round 11: checked and sent under one lock that every /wake and /sleep shares, so the phone always
                    // hears the tablet's last word last. Before, a /wake already past its check (finding the phone can
                    // take seconds) could reach the phone after the /sleep, or after ✕'s "rest now", and the phone then
                    // stayed up until its 3-minute fallback.
                    synchronized (PHONE_WORD) {
                        if (!phoneWordWanted(wake, i, started, g == shareGen, helped)) return;
                        // Round 14 F2: a /wake can be cancelled (wakeCall) by ✕ or onStop, so it never holds a /sleep ~8 s.
                        o = new JSONObject(link.getText(path, 5000, wake ? wakeCall : null));
                    }
                    if (!o.optBoolean("ok", false)) {
                        // The phone answered but said no (locked to another tablet, an old helper...): say so, try again.
                        String err = o.optString("error", "the phone said no");
                        wakeError = err;
                        Diag.log("phone " + path + " refused (try " + (i + 1) + "): " + err);
                        continue;
                    }
                    wakeError = "";
                    Diag.log(wake ? "phone woke: " + o.optString("state", "?") + " (try " + (i + 1) + ")" : "phone told to rest (try " + (i + 1) + ")");
                    if (wake) phoneAnswered = g;
                    if (wake && helped) main.post(this::phoneBack);
                    return;
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    if (wake && !started) return;      // round 14 F2: cancelled by ✕ / onStop (the /sleep goes now)
                    wakeError = phoneProblem(e);
                    Diag.log("phone " + path + " try " + (i + 1) + ": " + e.getMessage());
                    // Round 10: the phone did not answer at all (its helper was ended, or its hotspot is down after
                    // airplane mode): ask LinkMeter, once per opening, to bring the helper (and the hotspot) back.
                    // Not on the very first failure: the tablet often joins the hotspot a moment after TikLive opens,
                    // and the second try (3 s later) then answers by itself.
                    if (wake && i >= 1 && !helped && started && g == shareGen) helped = askLinkMeter(g);
                }
            }
        }, "tell-phone").start();
    }

    /** /wake tries: three alone (as before round 10), then more while LinkMeter brings the phone back (about 2.5 min in all). */
    static final long[] WAKE_WAITS = {0, 3000, 8000, 10_000, 15_000, 20_000, 25_000, 30_000, 40_000};
    static final int WAKE_TRIES_ALONE = 3;
    /** Round 14 F2: /sleep tries (only while TikLive stays closed: a reopen drops the rest). */
    static final long[] SLEEP_WAITS = {0, 2500, 8000};
    /** Round 14 F4: the chat poll, the /watch ping, the share watch and the favorites check in flight (cancelled on stop). */
    private final java.util.concurrent.atomic.AtomicReference<java.net.HttpURLConnection> chatCall = new java.util.concurrent.atomic.AtomicReference<>(),
            watchCall = new java.util.concurrent.atomic.AtomicReference<>(), shareCall = new java.util.concurrent.atomic.AtomicReference<>(),
            favCall = new java.util.concurrent.atomic.AtomicReference<>();
    /** Round 14 F2: the /wake try in flight, so ✕ and onStop can end it at once. */
    private final java.util.concurrent.atomic.AtomicReference<java.net.HttpURLConnection> wakeCall = new java.util.concurrent.atomic.AtomicReference<>();

    /** Held while a /wake or /sleep is checked and sent (round 11): one at a time, in order, across every screen instance. */
    private static final Object PHONE_WORD = new Object();

    /**
     * Whether a /wake or /sleep try may still go out (round 11; pure, unit-tested; checked under {@link #PHONE_WORD}
     * right before sending). A /wake only while this opening of TikLive is on the screen: three tries alone, more only
     * while LinkMeter is bringing the phone back. A /sleep only while TikLive is still off the screen (round 14 F2: its
     * first try too; ✕ and onStop clear {@code started} before they send it, so a reopen meanwhile drops a stale /sleep that
     * would otherwise put the new opening's phone to rest). Checked at the moment of sending.
     */
    static boolean phoneWordWanted(boolean wake, int attempt, boolean started, boolean sameOpening, boolean linkMeterHelping) {
        if (wake) return started && sameOpening && (attempt < WAKE_TRIES_ALONE || linkMeterHelping);
        return !started;
    }

    /** The opening (shareGen) LinkMeter was last asked for: once per opening of TikLive. */
    private volatile int linkAskedGen = -1;
    /** What LinkMeter last said about bringing the phone back (Settings shows it), "" when not asked. */
    static volatile String linkNote = "";

    /**
     * Asks LinkMeter on this tablet to bring the phone helper back (round 10, see {@link LinkMeterLink}). On the calling
     * worker thread; returns whether LinkMeter took the job (then the /wake tries go on longer). Says what is going on
     * in Browse when Browse is waiting for the phone.
     */
    private boolean askLinkMeter(int g) {
        if (linkAskedGen == g) return false;
        linkAskedGen = g;
        LinkMeterLink.Answer a = LinkMeterLink.start(getApplicationContext());
        linkNote = a.text;
        Diag.log("asked LinkMeter to bring the phone helper back: " + (a.ok ? a.state : "no") + (a.text.isEmpty() ? "" : " (" + a.text + ")"));
        if (!a.ok) return false;
        main.post(() -> {
            if (!started || destroyed || g != shareGen || !browseOpen || browse == null || !browseLinkDown) return;
            browse.setLoading(browseLoading, "Waking the phone through LinkMeter (hotspot and helper)… this can take a minute.");
        });
        // LinkMeter answers at once and works on its own: its words are read every 5 s while TikLive waits for the phone (2.5 min
        // at most, only while TikLive is on the screen), for Settings and the log, and to open Android's Wi-Fi switch when the
        // tablet's Wi-Fi is off and LinkMeter could not switch it on by itself.
        final android.content.Context app = getApplicationContext();     // the thread outlives a closed screen: no Activity in it
        new Thread(() -> {
            String lastText = "";
            for (int k = 0; k < 30; k++) {
                try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
                if (!started || g != shareGen || phoneAnswered == g) return;
                LinkMeterLink.Answer s = LinkMeterLink.state(app);
                if (!s.text.isEmpty() && !s.text.equals(lastText)) { lastText = s.text; linkNote = s.text; Diag.log("LinkMeter: " + s.state + ": " + s.text); }
                if ("off".equals(s.tabletWifi)) { main.post(() -> openWifiSwitch(g)); return; }
                if (!s.running()) return;
            }
        }, "linkmeter-state").start();
        return true;
    }

    /** The opening (shareGen) in which the phone last answered /wake: LinkMeter's words are no longer read then. */
    private volatile int phoneAnswered = -1;

    /** Android's own Wi-Fi switch (the panel), once per opening: the tablet must be on the phone's hotspot to reach it. */
    private void openWifiSwitch(int g) {
        if (!started || destroyed || g != shareGen || phoneAnswered == g) return;
        Diag.log("the tablet's Wi-Fi is off: opening Android's Wi-Fi switch");
        toast("Switch the tablet's Wi-Fi on to reach the phone's hotspot.");
        try {
            startActivity(new Intent(android.provider.Settings.Panel.ACTION_WIFI));
        } catch (RuntimeException e) {
            try { startActivity(new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)); } catch (RuntimeException ignored) { }
        }
    }

    /** The phone answered again after LinkMeter brought it back: a Browse that was waiting for it loads now. */
    private void phoneBack() {
        if (!started || destroyed) return;
        Diag.log("phone back after LinkMeter's help");
        PhoneLink.networkChanged();
        if (browseOpen && browse != null && !browseLoading && (browseLinkDown || browse.isEmpty())) loadBrowse(true);
    }

    @Override
    protected void onStop() {
        main.removeCallbacks(stillCopy);             // round 18 (F10)
        watchNetwork(false);
        main.removeCallbacks(feedInfoPoll);
        main.removeCallbacks(lookAgain);             // round 22 (F2)
        stopPicks();
        stopChat();
        // Round 11: the QR sign-in dialog goes with the screen. Its loop asked the phone every 3 s (and for a new code every
        // 90 s) for up to 10 minutes even in the background, which kept the phone awake; closing it ends sign-in mode there.
        if (qrDialog != null) qrDialog.dismiss();
        if (checkScreen != null) checkScreen.close(false);       // round 24: the phone hides its page again
        // This opening is over before the /sleep is queued (round 11): a /wake still retrying sees it at its next check.
        started = false;
        shareGen++;
        PhoneLink.cancel(wakeCall);                 // round 14 F2: a /wake in flight never holds the /sleep back
        cancelLateCalls();                          // round 14 F4
        // TikLive left the screen: the phone closes its TikTok page and rests (after a minute's grace). ✕ on the home
        // screen has already told it to rest at once; a finish by any other way rests it at once too (round 14 F1).
        if (!closedByX) tellPhone(isFinishing() ? "/sleep?now=1" : "/sleep");
        playGen++;
        // Answers still on their way are dropped (the phone goes to sleep); onStart asks again where needed.
        listGen++;
        browseGen++;
        PhoneLink.cancel(browseCall);
        loadingMore = false;
        browseLoading = false;
        // The grid's own "loading" flag goes too, or ⟳ and More stay greyed out when TikLive comes back.
        if (browse != null) browse.setLoading(false, "");
        pendingStep = false;
        dropPlayer(false);
        main.removeCallbacks(watchdog);
        if (browse != null) browse.release();       // no picture work in the background
        // Round 11 (T15): the creator whose chat was read last is saved once here, not on every live swiped past.
        if (!lastChatUser.isEmpty()) prefs.setLastCreator(lastChatUser);
        playEnded();                                // round 15 audit: the live left by Home counts now (the process may die)
        saveTaste();                                // round 12 F29: what "For you" learned, once per stop
        Updater.activityStopped();
        super.onStop();
    }

    // ---------------------------------------------------------------- ✕ (round 10)

    /** ✕ on the home screen closed TikLive: onStop sends no second /sleep (with the minute's grace). */
    private boolean closedByX;

    /**
     * ✕ anywhere but the home screen (a live, a profile, a post): closes what is open and goes to the home screen, Browse.
     * Back still steps back one screen at a time.
     */
    private void goHome() {
        closeProfile(false);
        if (!browseOpen) openBrowse();       // stops the live and frees the player, as Browse always does
        // Round 14 F21 (Tj: "the app doesn't close all the way"): once, say that this ✕ goes to Browse and how to close.
        if (!prefs.closeHintShown()) {
            prefs.setCloseHintShown();
            toast("✕ goes to Browse. Hold ✕ (or tap ✕ in Browse) to close TikLive.");
        }
    }

    /**
     * ✕ on the home screen: TikLive closes, and the phone helper rests now (its TikTok page closed, nothing holding the
     * phone awake) instead of after the minute's grace; only its small listener stays, and opening TikLive wakes it.
     */
    private void closeApp() { exitApp("✕"); }

    /** Round 14 F1: set while TikLive closes (exitApp runs once per opening). */
    private boolean closing;

    /**
     * Round 14 F1 (Tj: "the app doesn't close all the way. It stays open in recent apps"): the one way TikLive closes
     * (✕ on Browse, Back out of the app, holding ✕). The phone is told to rest at once, and the task is removed, so its
     * card leaves Recents (finish() kept it there: autoRemoveFromRecents is false by default). No process kill: the
     * /sleep thread must still go out. Idempotent.
     */
    private void exitApp(String how) {
        if (closing) return;
        closing = true;
        closedByX = true;
        started = false;          // round 14 F2: the /sleep below may go (and a /wake still retrying stops)
        shareGen++;               // this opening is over now (round 11): a /wake still retrying never follows the rest below
        PhoneLink.cancel(wakeCall);
        cancelLateCalls();
        Diag.log("closed with " + how + ": task removed, phone told to rest now");
        tellPhone("/sleep?now=1");
        toast("TikLive closed. The phone is asked to rest.");
        finishAndRemoveTask();
    }

    /**
     * Round 14 F4: the requests that could reach the phone after TikLive left the screen (chat poll, the creator's live
     * page ping, the share watch, the favorites check) end now, as Browse's and the picks' already did.
     */
    private void cancelLateCalls() {
        PhoneLink.cancel(chatCall);
        PhoneLink.cancel(watchCall);
        PhoneLink.cancel(shareCall);
        PhoneLink.cancel(favCall);
    }

    @Override
    public void onBackPressed() {
        if (checkScreen != null) { checkScreen.close(false); return; }          // round 24: the check is on top of everything
        if (profileOpen()) { profile.back(); return; }          // round 10: the profile screen's own Back first
        switch (backAction(browseOpen, room != null, browseViaBack, kind.equals("browse") && browse != null)) {
            case BACK_RESUME: closeBrowse(true); return;                    // back to the live that was playing
            case BACK_GRID: openBrowse(true); return;                       // a live picked in the grid: back to the grid
            default: exitApp("Back");          // round 14 F1: out of the app = closed (Recents card and phone rest)
        }
    }

    static final int BACK_EXIT = 0, BACK_RESUME = 1, BACK_GRID = 2;

    /**
     * What Back does. Grid open over a live: resume the live (unless the grid was itself opened by Back, then leave).
     * A live picked in the grid ({@code fromGrid}): reopen the grid. Anything else leaves the app.
     */
    static int backAction(boolean browseOpen, boolean hasRoom, boolean viaBack, boolean fromGrid) {
        if (browseOpen) return hasRoom && !viaBack ? BACK_RESUME : BACK_EXIT;
        return fromGrid ? BACK_GRID : BACK_EXIT;
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        // Round 15: the live that was playing counts for its source now (TikLive is closing).
        watchStop();
        playEnded();
        if (srcDirty && srcStats != null) { srcDirty = false; prefs.setSrcStats(srcStats.save()); }
        if (modelDirty && modelObj != null) { modelDirty = false; prefs.setModel(modelObj.save(Model.DIM), modelObj.saveNamed()); }
        stopPicks();
        if (browse != null) browse.release();
        listGen++;
        playGen++;
        dropPlayer(false);                           // also a release still waiting for its frame (none after onStop)
        main.removeCallbacksAndMessages(null);
        bg.shutdownNow();
        super.onDestroy();
    }

    /** Memory is short while a live plays (Browse is hidden): give back the covers kept for the way back to the grid. */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (!browseOpen && browse != null && level >= TRIM_MEMORY_RUNNING_CRITICAL) browse.release();
        else if (browse != null && level >= TRIM_MEMORY_RUNNING_LOW) browse.trimCovers();
        if (dropStills(level, browseOpen)) LiveStills.clear();
    }

    /**
     * Round 22 (F5): memory is really short (before, the worst case kept the stills' 3 MB while a milder one halved them). Not
     * when TikLive only left the screen (UI_HIDDEN), so a quick trip out keeps its pictures. Pure, unit-tested.
     */
    static boolean dropStills(int level, boolean gridShown) {
        return level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_CRITICAL && !gridShown;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_MEDIA_NEXT) { userStep(1); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) { userStep(-1); return true; }
        return super.onKeyDown(code, e);
    }

    // ---------------------------------------------------------------- the player

    private void makePlayer() {
        if (player != null) return;
        finishRelease();                                     // the last player's decoder goes first: one at a time
        surface.setVisibility(View.VISIBLE);
        droppedFrames = 0;
        int[] b = bufferFor(prefs.streamMode());
        DefaultLoadControl lc = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(b[0], b[1], b[2], b[3])
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this).setEnableDecoderFallback(true);
        player = new ExoPlayer.Builder(this, rf).setLoadControl(lc).build();
        player.setVideoSurfaceView(surface);
        player.setVolume(prefs.muted() ? 0f : 1f);
        player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
        player.setHandleAudioBecomingNoisy(true);           // headphones pulled out: pause instead of blasting the speaker
        player.addAnalyticsListener(decoderLog);
        // Audio focus: another app's sound (a call, a video) pauses or ducks the live, and a short one gives it back.
        player.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
        player.addListener(new Player.Listener() {
            @Override public void onVideoSizeChanged(VideoSize s) {
                if (s.width > 0 && s.height > 0) {
                    videoW = Math.round(s.width * s.pixelWidthHeightRatio);
                    videoH = s.height;
                    fitVideo();
                }
            }
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_BUFFERING) {
                    if (bufferingSince == 0) bufferingSince = SystemClock.elapsedRealtime();
                    if (countsAsStall(sourceAt, SystemClock.elapsedRealtime(), seekAt)) { rebuffers++; watchStalls++; noteStall(); }
                } else {
                    bufferingSince = 0;
                }
                if (state == Player.STATE_READY) say("");
                if (state == Player.STATE_ENDED && room != null) {
                    // The creator ended the live (other qualities end too): say so, then move on after 3 s.
                    Diag.log("stream ended: " + label());
                    main.removeCallbacks(watchdog);
                    bufferingSince = 0;
                    final int g = playGen;
                    final String w = who(room) + " ended the live.";
                    say(w);
                    main.postDelayed(() -> { if (g == playGen && started && !browseOpen) skip(w); }, 3000);
                }
            }
            @Override public void onIsPlayingChanged(boolean p) {
                keepAwake(p);
                if (p) watchStart(room); else watchStop();      // round 12 F29: watch time for "For you"
                // Round 13: and TikTok learns it too (the phone keeps the live open, signed in).
                if (p && !main.hasCallbacks(watchPing)) main.postDelayed(watchPing, 10_000);
            }
            @Override public void onPlayWhenReadyChanged(boolean play, int reason) {
                // Headphones pulled out, or another app took the sound for good: say so, and a tap on the video plays
                // on (never by itself: the owner may have walked away).
                if (!play && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
                        || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) && started && room != null) {
                    pausedByAudio = true;
                    main.removeCallbacks(watchdog);
                    bufferingSince = 0;
                    say("Paused. Tap to resume.");
                } else if (play && pausedByAudio) {
                    pausedByAudio = false;
                    say("");
                    main.removeCallbacks(watchdog);
                    main.postDelayed(watchdog, 1000);
                }
            }
            @Override public void onRenderedFirstFrame() {
                autoSkips = 0;
                say("");
                if (sourceAt > 0) {           // playback stats for tuning the stream modes: how long until the picture came
                    firstFrameMs = SystemClock.elapsedRealtime() - sourceAt;
                    Diag.log("first frame " + firstFrameMs + " ms: " + label() + " mode " + prefs.streamMode());
                    if (tapAt > 0) {          // Round 16 (F17): the whole wait, end to end
                        Diag.log(playTimeLine(SystemClock.elapsedRealtime() - tapAt, resolveMs, triedSources, currentCodec()));
                        tapAt = 0;
                    }
                    sourceAt = 0;
                    streamLine();
                }
                scheduleStillCopy();          // round 18 (F10): this live's own picture for its Browse card
            }
            @Override public void onPlayerError(PlaybackException e) {
                // Round 13b: the cause too ("Video format not supported: 12" = H.265 inside FLV; an HTTP status), so the log
                // says which stream type fails.
                Throwable c = e.getCause();
                Diag.log("play error on " + label() + ": " + e.getErrorCodeName() + " " + e.getMessage()
                        + (c == null ? "" : " / " + c.getClass().getSimpleName() + ": " + c.getMessage()));
                if (e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                        || e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) containerFailed();
                failSource(friendlyError(e.errorCode, e.getErrorCodeName()));
            }
        });
    }

    /**
     * Round 11 (T12): which video decoder plays, and the frames it could not show in time. A software decoder (the
     * hardware one failed and ExoPlayer fell back) costs the tablet far more battery, so the log says it plainly.
     * Main thread (the analytics events come on the player's thread, which is this one).
     */
    private final AnalyticsListener decoderLog = new AnalyticsListener() {
        @Override public void onVideoDecoderInitialized(EventTime t, String name, long initializedMs, long tookMs) {
            decoderName = name == null ? "" : name;
            Diag.log("video decoder " + decoderName + " (" + decoderKind(decoderName) + ", ready in " + tookMs + " ms)");
            streamLine();
        }
        @Override public void onDroppedVideoFrames(EventTime t, int n, long elapsedMs) {
            if (n > 0) { droppedFrames += n; streamLine(); noteDrops(n); }
        }
    };
    private String decoderName = "";
    private int droppedFrames;              // video frames the decoder could not show in time on this source

    /**
     * "hardware" or "software" for a decoder's name (round 11; pure, unit-tested). Android's own software decoders are
     * c2.android.* and OMX.google.*; vendors mark theirs with ".sw" (c2.mtk.sw..., OMX.MTK.VIDEO.DECODER.SW...).
     */
    static String decoderKind(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.isEmpty()) return "unknown";
        boolean sw = n.startsWith("c2.android.") || n.startsWith("omx.google.") || n.startsWith("c2.google.")
                || n.startsWith("omx.ffmpeg.") || n.contains(".sw.") || n.endsWith(".sw");
        return sw ? "software: uses more battery" : "hardware";
    }

    /** A player waiting for the next frame to be released (round 11, see {@link #dropPlayer}). */
    private ExoPlayer releasing;
    private final Runnable releaseLater = () -> {
        ExoPlayer p = releasing;
        releasing = null;
        if (p != null) p.release();
        if (player == null && releasing == null) surface.setVisibility(View.INVISIBLE);
    };

    /** A release still waiting for its frame is done now (before a new player is made, or the screen goes). */
    private void finishRelease() {
        if (releasing == null) return;
        main.removeCallbacks(releaseLater);
        releaseLater.run();
    }

    /**
     * The live player goes (round 11: T6, S1, T18). The field is cleared first, so the player's own last events find no
     * player: before, a release that timed out (ExoPlayer waits up to 500 ms for its decoders) reported an error that
     * failSource treated as a failed stream and "played" the next source on the released player. {@code afterFrame}
     * (Browse or a profile opening): ExoPlayer.release() blocks this thread until the decoders are freed, so it waits
     * until the screen that replaces the live has been drawn; that screen shows at once instead of after the release.
     * Then the video surface is hidden: no layer holding the live's last frame stays behind the grid or a profile (and
     * none can cover a profile's post video). Main thread.
     */
    private void dropPlayer(boolean afterFrame) {
        main.removeCallbacks(stillCopy);             // round 18 (F10)
        watchStop();                    // round 12 F29: a released player reports no "stopped playing" of its own
        finishRelease();
        ExoPlayer p = player;
        if (p == null) return;
        player = null;
        if (rebuffers > 0) { Diag.log("previous source had " + rebuffers + " stalls"); rebuffers = 0; }
        if (droppedFrames > 0) { Diag.log("previous source dropped " + droppedFrames + " video frames"); droppedFrames = 0; }
        if (afterFrame) {
            releasing = p;
            main.post(releaseLater);    // queued behind the traversal that draws the new screen (setVisibility asked for it)
            return;
        }
        p.release();
        surface.setVisibility(View.INVISIBLE);
    }

    // ---------------------------------------------------------------- round 18 (F10): a still of the live being watched

    private int stillGen;
    private Room stillRoom;
    private boolean stillCopyOff;                 // PixelCopy failed twice this run: not tried again
    private boolean stillCopyLogged;
    private final Runnable stillCopy = this::copyStill;

    /** 1.5 s after the first frame (the picture has settled): one copy of the video into this live's card still. */
    private void scheduleStillCopy() {
        main.removeCallbacks(stillCopy);
        if (stillCopyOff || !prefs.liveStills() || room == null) return;
        stillGen = playGen;
        stillRoom = room;
        main.postDelayed(stillCopy, 1500);
    }

    private void copyStill() {
        final Room r = stillRoom;
        if (stillGen != playGen || player == null || r == null || room != r || browse == null || !prefs.liveStills()) return;
        if (surface.getVisibility() != View.VISIBLE || surface.getWidth() <= 0 || surface.getHeight() <= 0) return;
        if (!surface.getHolder().getSurface().isValid()) return;
        final int sw = surface.getWidth(), sh = surface.getHeight();
        final int bw = sw >= sh ? 240 : Math.max(1, 240 * sw / sh), bh = sw >= sh ? Math.max(1, 240 * sh / sw) : 240;
        final android.graphics.Bitmap bmp;
        try {
            bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
        } catch (Throwable e) {
            return;
        }
        final int g = stillGen;
        try {
            android.view.PixelCopy.request(surface, bmp, result -> {
                try {
                    if (result != android.view.PixelCopy.SUCCESS) {
                        stillCopyFailed("code " + result);
                        return;
                    }
                    if (g != playGen || browse == null) return;
                    int[] px = new int[48];
                    for (int i = 0; i < px.length; i++) px[i] = bmp.getPixel((i % 8) * (bw - 1) / 7, (i / 8) * (bh - 1) / 5);
                    if (mostlyBlack(px)) return;          // a video layer the copy could not see: no picture
                    browse.keepStill(keyOf(r), bmp);
                } catch (Throwable e) {
                    stillCopyFailed(e.getClass().getSimpleName());
                } finally {
                    bmp.recycle();
                }
            }, main);
        } catch (Throwable e) {
            bmp.recycle();
            stillCopyFailed(e.getClass().getSimpleName());
        }
    }

    private int stillCopyFails;

    private void stillCopyFailed(String why) {
        if (!stillCopyLogged) { stillCopyLogged = true; Diag.log("live still from the player failed: " + why); }
        if (++stillCopyFails >= 2) stillCopyOff = true;
    }

    /**
     * Round 18 (F10): every sampled pixel is near black (luminance below 12), so the copy saw no video (or a black frame).
     * Pure, unit-tested.
     */
    static boolean mostlyBlack(int[] argb) {
        if (argb == null || argb.length == 0) return true;
        for (int c : argb) {
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            if ((r * 299 + g * 587 + b * 114) / 1000 >= 12) return false;
        }
        return true;
    }

    private String label() {
        if (room == null) return "-";
        String s = sourceIdx < sources.size() ? sources.get(sourceIdx).label : "?";
        return "@" + room.user + " " + s;
    }

    private MediaSource mediaFor(Room.Source s) {
        Map<String, String> h = new HashMap<>();
        h.put("Referer", "https://www.tiktok.com/");
        h.put("Origin", "https://www.tiktok.com");
        DefaultHttpDataSource.Factory ds = new DefaultHttpDataSource.Factory()
                .setUserAgent(UA)
                .setDefaultRequestProperties(h)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(8000)
                .setReadTimeoutMs(10000);
        if (s.hls) {
            MediaItem item = new MediaItem.Builder().setUri(Uri.parse(s.url))
                    .setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(liveTarget()).build()).build();
            return new HlsMediaSource.Factory(ds).createMediaSource(item);
        }
        return new ProgressiveMediaSource.Factory(ds).createMediaSource(MediaItem.fromUri(Uri.parse(s.url)));
    }

    /** Starts the room: looks it up on the phone first when we have no stream addresses yet. */
    private void playRoom(Room r) {
        room = r;
        reResolved = false;
        preResolved = false;
        tapAt = SystemClock.elapsedRealtime();
        triedSources = 0;
        resolveMs = -1;
        int gen = ++playGen;
        showInfo();
        if (browseOpen || profileOpen()) return;             // the grid or a profile is open: nothing plays behind it
        if (!r.user.equalsIgnoreCase(chatUser)) stopChat();  // the last live's chat goes at once; this one's starts once known
        if (player == null && started) makePlayer();         // made when first needed, so opening on Browse costs no decoder
        if (player == null) return;
        player.stop();
        player.clearMediaItems();
        videoW = videoH = 0;
        if (r.hasStreams() && !(r.fq >= 0 && r.fq != prefs.quality())) {
            startSources(gen);
        } else if (r.hasStreams()) {
            // The phone sent only the two streams for another quality: ask it for the whole list first.
            say("Switching " + who(r) + "…");
            resolve(r, gen);
        } else {
            say("Opening " + who(r) + "…");
            resolve(r, gen);
        }
    }

    private void resolve(Room r, int gen) {
        String t = !r.user.isEmpty() ? "@" + r.user : "#" + r.roomId;
        final long askedAt = SystemClock.elapsedRealtime();
        bg.execute(() -> {
            if (gen != playGen) return;
            Room fresh = null;
            String why = "";
            boolean said = false;
            try {
                List<Room> got = link.rooms("/room?t=" + Uri.encode(t), 35000);   // the phone gives up at 28 s and says so
                if (!got.isEmpty()) fresh = got.get(0);
            } catch (PhoneLink.HelperError e) { why = e.getMessage(); said = true;
            } catch (Exception e) { why = e.getMessage(); }
            final Room f = fresh;
            final String w = why;
            final boolean phoneSaid = said;
            main.post(() -> {
                if (gen != playGen || !started) return;
                resolveMs = SystemClock.elapsedRealtime() - askedAt;
                if (f == null && r.hasStreams()) {
                    // A quality switch whose lookup failed: keep playing what worked (another try asks again). Round 16 (F1):
                    // a lookup made first because only unnamed FLVs were known plays those quietly, as before.
                    if (!preResolved) toast("Couldn't switch quality: playing what the phone sent.");
                    else Diag.log("lookup first for " + who(r) + " gave nothing: trying its unnamed FLVs");
                    r.fq = -1;
                    startSources(gen);
                    return;
                }
                if (f == null) {
                    if (!phoneSaid) {     // the link is down: that says nothing about this creator (not marked dead)
                        autoSkips = 0;
                        stopChat();
                        say(phoneProblem(w) + "\n\nSwipe to try again.");
                        return;
                    }
                    skip(phoneSaid ? "The phone says: " + w : phoneProblem(w));
                    return;
                }
                if (f.status == 4 || (!f.hasStreams() && !f.isLive())) { skip(who(r) + " isn't live now."); return; }
                if (!f.hasStreams()) { skip("TikTok didn't give a stream for " + who(r) + "."); return; }
                copyInto(r, f);
                showInfo();
                startSources(gen);
            });
        });
    }

    private static String who(Room r) { return !r.user.isEmpty() ? "@" + r.user : "#" + r.roomId; }

    private static void copyInto(Room to, Room from) {
        if (!from.roomId.isEmpty()) to.roomId = from.roomId;
        if (!from.user.isEmpty()) to.user = from.user;
        if (!from.nick.isEmpty()) to.nick = from.nick;
        if (!from.title.isEmpty()) to.title = from.title;
        if (from.viewers >= 0) to.viewers = from.viewers;
        to.status = from.status;
        to.fq = from.fq;
        to.streams.clear();
        to.streams.addAll(from.streams);
    }

    private void startSources(int gen) {
        startChat();                                        // the creator is known now (a lookup by room id gives the name)
        sources = room.sources(prefs.quality());
        sourceIdx = 0;
        if (sources.isEmpty()) { skip("No stream this tablet can play for " + who(room) + "."); return; }
        // Round 16 (F1, Tj's log: each such live cost two failed opens before the lookup found its "720p h264 FLV"): once an
        // unnamed FLV failed this run, a live that has nothing else is looked up on the phone FIRST (the full list usually
        // names an H.264 stream). When the lookup gives nothing better, these same sources are tried as before.
        if (shouldLookUpFirst(Room.unnamedFlvFailed, preResolved || reResolved, sources, room)) {
            preResolved = true;
            Diag.log("only unnamed FLVs for " + who(room) + ": asking the phone for the full list first");
            say("Opening " + who(room) + "…");
            resolve(room, gen);
            return;
        }
        playSource(gen);
    }

    private void playSource(int gen) {
        if (gen != playGen || player == null) return;
        Room.Source s = sources.get(sourceIdx);
        // Round 16 (F17, R1-10/R3-02): the counters of the PREVIOUS source are written and reset before this one starts,
        // and say so (before, they came after this "play" line and read as this source's).
        if (rebuffers > 0) { Diag.log("previous source had " + rebuffers + " stalls"); rebuffers = 0; }
        if (droppedFrames > 0) { Diag.log("previous source dropped " + droppedFrames + " video frames"); droppedFrames = 0; }
        Diag.log("play @" + room.user + " " + s.label);
        triedSources++;
        say("Loading " + who(room) + "…");
        player.setPlaybackParameters(PlaybackParameters.DEFAULT);
        player.setMediaSource(mediaFor(s));
        player.prepare();
        player.setPlayWhenReady(true);
        bufferingSince = sourceAt = SystemClock.elapsedRealtime();
        stallTimes.clear();
        dropTimes.clear();
        firstFrameMs = -1;
        pausedByAudio = false;
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, 1000);
    }

    /**
     * A stall after the picture came. Three within 45 s: the link cannot carry this quality now, so move to the next
     * source with a smaller picture (for this live only; the next live starts at the chosen quality again).
     */
    private void noteStall() {
        long now = SystemClock.elapsedRealtime();
        stallTimes.addLast(now);
        while (!stallTimes.isEmpty() && now - stallTimes.peekFirst() > 45_000) stallTimes.removeFirst();
        streamLine();
        if (stallTimes.size() < 3 || room == null || player == null) return;
        int lower = lowerSource(sources, sourceIdx);
        stallTimes.clear();
        if (lower < 0) { Diag.log("3 stalls in 45 s on " + label() + ", no smaller stream to step down to"); return; }
        Diag.log("3 stalls in 45 s on " + label() + ": stepped down to " + sources.get(lower).label);
        sourceIdx = lower;
        playSource(playGen);
    }

    /** Battery audit 2026-12-21 (B4): one dropped-frames report of at least this many frames is heavy (Media3 reports at 50, or when the player stops). */
    static final int HEAVY_DROP_FRAMES = 30;
    static final long DROP_WINDOW_MS = 60_000;
    static final int DROP_REPORTS_TO_STEP = 3;

    /**
     * Pure, unit-tested: a dropped-frames report of {@code frames} at {@code now}; true when this is the third heavy one within
     * {@link #DROP_WINDOW_MS} (the decoder cannot show this picture in time: a smaller one is needed). Light reports (a few frames at the start,
     * a surface change) never count. The list is cleared when it answers true.
     */
    static boolean dropsCallForStepDown(java.util.ArrayDeque<Long> times, long now, int frames) {
        if (frames >= HEAVY_DROP_FRAMES) times.addLast(now);
        while (!times.isEmpty() && now - times.peekFirst() > DROP_WINDOW_MS) times.removeFirst();
        if (times.size() < DROP_REPORTS_TO_STEP) return false;
        times.clear();
        return true;
    }

    /**
     * Battery audit 2026-12-21 (B4): frames the decoder could not show in time, again and again, step the live down to the next smaller
     * picture, as stalls do (this live only: the next one starts at the chosen quality; no smaller stream: only a log line). Nothing reacted to
     * dropped frames before; a decoder that cannot keep up (a software one most of all) costs far more battery than a smaller picture.
     */
    private void noteDrops(int n) {
        if (!dropsCallForStepDown(dropTimes, SystemClock.elapsedRealtime(), n) || room == null || player == null || sources == null) return;
        int lower = lowerSource(sources, sourceIdx);
        if (lower < 0) { Diag.log("heavy frame drops on " + label() + " (" + decoderKind(decoderName) + " decoder), no smaller stream to step down to"); return; }
        Diag.log("heavy frame drops (3 reports in 60 s) on " + label() + " (" + decoderKind(decoderName) + " decoder): stepped down to " + sources.get(lower).label);
        sourceIdx = lower;
        playSource(playGen);
    }

    /**
     * The first source after {@code idx} with a smaller picture than it, or -1 (pure, unit-tested). Round 16 (R4-08): once
     * an unnamed FLV failed this run, such FLVs are not stepped down to (they nearly always fail to open).
     */
    static int lowerSource(List<Room.Source> l, int idx) {
        if (idx < 0 || idx >= l.size()) return -1;
        int cur = l.get(idx).shortSide;
        if (cur <= 0) return -1;
        boolean skipUnnamed = Room.unnamedFlvFailed;
        for (int j = idx + 1; j < l.size(); j++) {
            Room.Source c = l.get(j);
            if (skipUnnamed && c.unnamedFlv) continue;
            if (c.shortSide > 0 && c.shortSide < cur) return j;
        }
        return -1;
    }

    /** Round 16 (F1): look the live up before playing (pure, unit-tested). */
    static boolean shouldLookUpFirst(boolean unnamedFailed, boolean alreadyAsked, List<Room.Source> l, Room r) {
        return unnamedFailed && !alreadyAsked && r != null && (!r.user.isEmpty() || !r.roomId.isEmpty()) && Room.allUnnamedFlv(l);
    }

    /** Round 16 (F17): the end-to-end play line (pure, unit-tested). */
    static String playTimeLine(long tapToFrame, long resolveMs, int tried, String codec) {
        return "play: tap to frame " + tapToFrame + " ms" + (resolveMs >= 0 ? ", phone lookup " + resolveMs + " ms" : "")
                + ", " + tried + (tried == 1 ? " source" : " sources") + " opened, codec " + (codec == null || codec.isEmpty() ? "unnamed" : codec);
    }

    /** The codec TikTok named for the playing source, "" when it named none (F9/F17). */
    private String currentCodec() {
        if (room == null || sources == null || sourceIdx < 0 || sourceIdx >= sources.size()) return "";
        String u = sources.get(sourceIdx).url;
        for (Room.Stream st : room.streams) if (u.equals(st.flv) || u.equals(st.hls)) return st.isHevc() && st.codec.isEmpty() ? "h265 (by address)" : st.codec;
        return "";
    }

    private void streamLine() {
        lastStreamText = (firstFrameMs >= 0 ? "first frame " + firstFrameMs + " ms · " : "") + label() + " · " + rebuffers + " stalls"
                + (droppedFrames > 0 ? " · " + droppedFrames + " frames dropped" : "")
                + (decoderName.isEmpty() ? "" : " · " + decoderKind(decoderName) + " decoder")
                + " · codec " + (currentCodec().isEmpty() ? "unnamed" : currentCodec());   // Round 16 (F9 d)
    }

    /**
     * Round 13b: the stream would not open as a video file. On an FLV of unnamed codec this is nearly always H.265 inside it
     * (the FLV reader plays H.264 only): from now on, this run, such FLVs are tried after every other address. The first bytes
     * are read in the background (three times a run at most), for the log only.
     */
    private void containerFailed() {
        if (sources == null || sourceIdx < 0 || sourceIdx >= sources.size() || room == null) return;
        final Room.Source s = sources.get(sourceIdx);
        if (!s.hls) {
            Room.markDeadFlv(s.url);                     // Round 16 (F1): this address is not tried again this run
            for (Room.Stream st : room.streams) {
                if (s.url.equals(st.flv) && st.unnamed() && !Room.unnamedFlvFailed) {
                    Room.unnamedFlvFailed = true;
                    Diag.log("an FLV of unnamed codec failed to open: such FLVs are tried last from now on");
                }
            }
        }
        if (sniffs >= 3) return;                         // three looks per run are enough to tell what TikTok sends
        sniffs++;
        final String label = s.label;
        new Thread(() -> {
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(s.url).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(6000);
                c.setRequestProperty("User-Agent", UA);
                c.setRequestProperty("Referer", "https://www.tiktok.com/");
                c.setRequestProperty("Range", "bytes=0-4095");
                int code = c.getResponseCode();
                byte[] b = new byte[4096];
                int n = 0;
                try (java.io.InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
                    int k;
                    while (in != null && n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
                }
                c.disconnect();
                Diag.log("stream " + label + " answered " + code + " " + c.getContentType() + ": " + describeStart(java.util.Arrays.copyOf(b, n)));
            } catch (Exception ex) {
                Diag.log("stream " + label + ": could not read its start (" + ex.getClass().getSimpleName() + ")");
            }
        }, "stream-sniff").start();
    }
    private int sniffs;

    /**
     * Round 13b: what a stream's first bytes are, in words for the log: an FLV and its first video and audio codecs
     * (7 H.264, 12 H.265; an extended header with its fourcc), an HLS list, or the start of text TikTok sent instead. Pure.
     */
    static String describeStart(byte[] b) {
        if (b == null || b.length == 0) return "nothing";
        if (b.length >= 9 && b[0] == 'F' && b[1] == 'L' && b[2] == 'V') {
            int off = ((b[5] & 0xff) << 24 | (b[6] & 0xff) << 16 | (b[7] & 0xff) << 8 | (b[8] & 0xff)) + 4;
            if (off < 13 || off > b.length) return "FLV (header " + (off - 4) + " bytes long)";
            StringBuilder out = new StringBuilder("FLV");
            boolean video = false, audio = false;
            for (int i = 0; i < 12 && off + 12 <= b.length; i++) {
                int type = b[off] & 0x1f, size = (b[off + 1] & 0xff) << 16 | (b[off + 2] & 0xff) << 8 | (b[off + 3] & 0xff);
                int first = b[off + 11] & 0xff;
                if (type == 9 && !video) {
                    video = true;
                    if ((first & 0x80) != 0 && off + 16 <= b.length) out.append(", video extended ").append(new String(b, off + 12, 4, java.nio.charset.StandardCharsets.US_ASCII));
                    else {
                        int id = first & 0x0f;
                        out.append(", video codec ").append(id).append(id == 7 ? " (H.264)" : id == 12 ? " (H.265: the FLV reader can't play it)" : "");
                    }
                } else if (type == 8 && !audio) {
                    audio = true;
                    out.append(", audio format ").append(first >> 4).append((first >> 4) == 10 ? " (AAC)" : "");
                }
                if (video && audio) break;
                off += 11 + size + 4;
            }
            return out.toString();
        }
        String t = new String(b, 0, Math.min(b.length, 120), java.nio.charset.StandardCharsets.UTF_8).replaceAll("\\s+", " ").trim();
        if (t.startsWith("#EXTM3U")) return "an HLS list";
        return "not a video: \"" + t.replaceAll("[^\\x20-\\x7E]", "?") + "\"";
    }

    /** Round 13b: the reason shown when a live won't play, in plain words (the code name stays in the log). Pure. */
    static String friendlyError(int code, String name) {
        switch (code) {
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED:
                return "TikTok sent a video type this player can't open";
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS: return "TikTok refused the stream";
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT: return "the stream did not connect";
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES: return "this tablet can't decode that video";
            default: return name;
        }
    }

    /** The source failed: try the next one, then ask the phone for fresh addresses once, then move on. */
    private void failSource(String why) {
        if (room == null || player == null) return;
        int gen = playGen;
        if (sourceIdx + 1 < sources.size()) {
            sourceIdx++;
            playSource(gen);
        } else if (!reResolved) {
            reResolved = true;
            main.removeCallbacks(watchdog);
            bufferingSince = 0;
            player.stop();
            say("Reconnecting " + who(room) + "…");
            room.streams.clear();
            resolve(room, gen);
        } else {
            skip(who(room) + " won't play (" + why + ").");
        }
    }

    /** Every second: catch up if the video drifts behind live, and treat a long stall as a failure. */
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (player == null || room == null) return;
            // Round 11 (T8): nothing is loading (the live was stopped, "none of these are live", a lookup or a reconnect
            // on its way): no more ticks every second. playSource (and a tap after a pause) start it again.
            if (idleWatch(player.getPlaybackState())) return;
            // How far behind live: HLS knows its live offset (minus the offset it aims for); FLV only its buffer.
            long off = player.isCurrentMediaItemLive() ? player.getCurrentLiveOffset() : C.TIME_UNSET;
            long ahead = off != C.TIME_UNSET ? off - liveTarget() : player.getTotalBufferedDuration();
            float speed = player.getPlaybackParameters().speed;
            if (player.getPlaybackState() == Player.STATE_READY) {
                if (ahead > 5000 && speed == 1f) player.setPlaybackParameters(new PlaybackParameters(1.08f));
                else if (ahead < 2000 && speed != 1f) player.setPlaybackParameters(PlaybackParameters.DEFAULT);
                // Far behind: jump, but only where the stream can seek (a jump in FLV restarts the download).
                // The time is noted BEFORE the jump: ExoPlayer reports the buffering it causes from inside the call (T9).
                if (player.isCurrentMediaItemSeekable()) {
                    if (off != C.TIME_UNSET && ahead > 6000) { seekAt = SystemClock.elapsedRealtime(); player.seekToDefaultPosition(); }
                    else if (off == C.TIME_UNSET && ahead > 15000) { seekAt = SystemClock.elapsedRealtime(); player.seekTo(player.getBufferedPosition() - 2000); }
                }
            }
            if (bufferingSince > 0 && SystemClock.elapsedRealtime() - bufferingSince > STALL_MS) {
                bufferingSince = 0;
                Diag.log("stalled: " + label());
                failSource("it stalled");
            }
            main.removeCallbacks(this);
            main.postDelayed(this, 1000);
        }
    };

    /** Whether the watchdog can rest: nothing is prepared (IDLE) or the stream ended (round 11; pure, unit-tested). */
    static boolean idleWatch(int playbackState) {
        return playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED;
    }

    /** When the watchdog last jumped towards live itself (its own buffering is not a stall). */
    private long seekAt;
    static final long OWN_SEEK_MS = 3000;

    /**
     * Whether a pause to buffer counts as a stall (round 11, T9; pure, unit-tested): only after the first frame
     * ({@code sourceAt} 0), and not within {@link #OWN_SEEK_MS} of the watchdog's own jump towards live. Before, that jump
     * counted as one of the three stalls in 45 s that step the live down to a smaller picture.
     */
    static boolean countsAsStall(long sourceAt, long now, long seekAt) {
        return sourceAt == 0 && !(seekAt > 0 && now >= seekAt && now - seekAt < OWN_SEEK_MS);
    }

    /** Remembers a room as dead for a while; expired entries are dropped once the map grows, so it never keeps growing. */
    private void markDead(String key, long ms) {
        long now = SystemClock.elapsedRealtime();
        deadUntil.put(key, now + ms);
        if (deadUntil.size() > 64) deadUntil.values().removeIf(t -> t < now);
    }

    private void skip(String why) {
        Diag.log("skip: " + why);
        main.removeCallbacks(watchdog);
        bufferingSince = 0;
        stopChat();
        if (room != null) markDead(room.key(), 120_000);
        toast(why);
        autoSkips++;
        if (kind.equals("shared") || list.size() <= 1 || autoSkips >= 12) {
            autoSkips = 0;
            say(why + (list.size() <= 1 ? "\nSwipe up for the LIVE feed." : "\nSwipe up to try again."));
            return;
        }
        step(1);
    }

    /** A swipe, button or key from the user: the automatic-skip count starts again. */
    private void userStep(int d) {
        autoSkips = 0;
        if (d < 0) pendingStep = false;
        step(d);
    }

    // ---------------------------------------------------------------- the list

    private void showInfo() {
        String w;
        switch (kind) {
            case "search": w = "Search: " + query; break;
            case "favorites": w = "Favorites"; break;
            case "browse": w = "Browse · " + Topics.label(prefs.browseTopic()); break;
            case "shared": w = fromShare ? "From your phone" : "Direct lookup"; break;
            default: w = "LIVE feed";
        }
        if (pos >= 0 && !list.isEmpty()) w += "  ·  " + (pos + 1) + (endOfList ? " of " + list.size() : "");
        where.setText(w);
        if (room == null) { headline.setText(""); title.setText(""); favBtn.setText("☆"); return; }
        headline.setText(room.headline());
        title.setText(room.title);
        favBtn.setText(prefs.isFavorite(room.user.toLowerCase(Locale.ROOT)) ? "★" : "☆");
    }

    private void loadList(String k, String q) {
        int gen = ++listGen;
        kind = k;
        query = q;
        list.clear();
        keys.clear();
        pos = -1;
        endOfList = false;
        loadingMore = false;
        prefetchDry = false;
        pendingStep = false;
        fetched = 0;
        filteredRuns = 0;
        fromShare = false;
        autoSkips = 0;
        room = null;
        playGen++;
        stopChat();
        if (k.equals("feed")) { browseGen++; browseLoading = false; browseAt = 0; }   // the phone's list is restarted: the grid must reload, not page into it
        if (player != null) player.stop();
        showInfo();
        if (k.equals("favorites")) {
            for (String u : prefs.favorites()) { Room r = new Room(); r.user = u; addRoom(r); }
            endOfList = true;
            if (list.isEmpty()) { say("No favorites yet.\nWhile watching, tap ☆ Save or double-tap the video."); return; }
            step(1);
            return;
        }
        say(k.equals("search") ? "Searching “" + q + "”…" : "Finding lives…");
        fetchMore(gen, true);
    }

    private void fetchMore(int gen, boolean playFirst) { fetchMore(gen, playFirst, SWIPE_NORMAL); }

    /** Round 22 (F8): where the swipe list's next lives are asked: the next page, lives like those watched, a fresh look. */
    static final int SWIPE_NORMAL = 0, SWIPE_RELATED = 1, SWIPE_LOOK = 2;
    /** Round 22 (F8): the lives like those watched are asked at most this often while swiping. */
    static final long RELATED_SWIPE_MS = 60_000L;
    private long relatedAt = -10 * 60_000L;
    /** Round 22 (F8): the last ask ahead found nothing: no more asking ahead (a swipe past the last live still asks). */
    private boolean prefetchDry;

    /**
     * Round 22 (F8): what to ask next when {@code tried} brought nothing, or -1. A fresh look loads the LIVE page on the
     * phone (and pauses the chat), so only once Tj swiped past the last live. Pure, unit-tested.
     */
    static int nextSwipeSource(int tried, boolean browse, boolean swipedPast, boolean relatedOk, boolean lookOk) {
        if (tried < SWIPE_RELATED && browse && relatedOk) return SWIPE_RELATED;
        if (tried < SWIPE_LOOK && swipedPast && lookOk) return SWIPE_LOOK;
        return -1;
    }

    /** Round 22 (F9): whether the next page is asked now, with {@code ahead} lives or fewer left. Pure, unit-tested. */
    static boolean wantAhead(boolean end, boolean dry, int size, int pos, int ahead) { return !end && !dry && size - pos <= ahead; }

    /** Round 22 (F8): lists that go on for ever: the LIVE feed and Browse "All" (a topic, favorites and a search wrap round). */
    private boolean endless() { return kind.equals("feed") || kind.equals("browse") && Topics.ALL.equals(pickTopic); }

    /** From 0 the phone knows no look (it would start the list over). */
    private boolean swipeLookOk() {
        return !lookUnsupported && SystemClock.elapsedRealtime() - dryLookAt >= DRY_LOOK_MS && (kind.equals("browse") ? swipeFrom : fetched) > 0;
    }

    /** Round 22 (F8): {@code tried} brought no live to an endless list: the next source, or the end (said, then live 1). */
    private void swipeDry(int gen, boolean playFirst, int tried) {
        boolean relOk = !relatedUnsupported && SystemClock.elapsedRealtime() - relatedAt >= RELATED_SWIPE_MS;
        int next = nextSwipeSource(tried, kind.equals("browse"), pendingStep, relOk, swipeLookOk());
        if (next >= 0) { fetchMore(gen, playFirst, next); return; }
        if (!pendingStep) { prefetchDry = true; return; }
        pendingStep = false;
        endOfList = true;
        say("");
        toast("No new lives right now: back to the first one.");
        step(1);
    }

    private void fetchMore(int gen, boolean playFirst, int source) {
        if (loadingMore || endOfList || destroyed) return;
        loadingMore = true;
        lastAskAt = SystemClock.elapsedRealtime();
        final boolean women = prefs.browseFilter() == Prefs.FILTER_WOMEN && endless();       // round 23: swiping shows women only too
        int n = women ? (fetched == 0 ? 8 : 20) : fetched == 0 ? 3 : 8;      // a small first page, so the first live starts sooner
        final String wq = kind.equals("browse") && pickWomen ? "&w=1" : "";
        final boolean fromGrid = kind.equals("browse");
        final boolean look = source == SWIPE_LOOK, rel = source == SWIPE_RELATED;
        if (look) dryLookAt = lastAskAt;
        if (rel) relatedAt = lastAskAt;
        String path = rel ? "/related?n=40&quality=" + prefs.quality()
                : look ? "/feed?from=" + (fromGrid ? swipeFrom + "&n=20&keep=1&sort=" + swipeSort() + wq : fetched + (women ? "&n=20" : "&n=8")) + "&look=1&quality=" + prefs.quality()
                : kind.equals("search")
                ? "/search?q=" + Uri.encode(query) + "&from=" + fetched + "&n=" + n + "&quality=" + prefs.quality()
                : fromGrid
                // Round 14 F23: past a Browse pick: the phone's kept "All" list from where the grid stopped (ram=1: what it
                // holds, no page load, no harvest); round 22: after an empty answer swipeDry looks further.
                ? "/feed?from=" + swipeFrom + "&n=20&keep=1&ram=1&sort=" + swipeSort() + wq + "&quality=" + prefs.quality()
                : "/feed?from=" + fetched + "&n=" + n + "&quality=" + prefs.quality();
        final int timeout = rel ? 15000 : look ? 35000 : kind.equals("search") ? 40000 : fromGrid ? 12000 : 35000;     // the phone's search may use up to 32 s
        bg.execute(() -> {
            if (gen != listGen) return;
            List<Room> got = null;
            String why = "";
            boolean said = false;
            final String[] meta = newMeta();
            try { got = link.rooms(path, timeout, meta); }
            catch (PhoneLink.HelperError e) { why = e.getMessage(); said = true; }
            catch (Exception e) { why = e.getMessage(); }
            final List<Room> g = got;
            final String w = why;
            final boolean phoneSaid = said;
            main.post(() -> {
                if (gen != listGen || destroyed) return;
                loadingMore = false;
                if (g == null && rel && phoneSaid && String.valueOf(w).startsWith("unknown")) {       // an older phone: go on
                    relatedUnsupported = true;
                    if (started) swipeDry(gen, playFirst, source); else pendingStep = false;
                    return;
                }
                if (g == null) {
                    // Made only on a failure (it reads the Wi-Fi address).
                    final String problem = phoneSaid ? "The phone says: " + w : phoneProblem(w);
                    if (pendingStep) { pendingStep = false; say(problem); }
                    if (list.isEmpty()) say(problem + "\n\nTap ⚙ for settings, or LIVE to try again.");
                    return;
                }
                int before = list.size();
                boolean showMale = prefs.showMarkedMale();
                for (Room r : g) {
                    if (!showMale && prefs.markOf(r.user) == Prefs.MALE || prefs.isHidden(r.user)) continue;
                    if (!women || Women.shown(r, prefs.effectiveMark(r)) || prefs.isFavorite(r.user.toLowerCase(Locale.ROOT))) addRoom(r);
                }
                if (list.size() > before) prefetchDry = false;
                if (look && !meta[12].isEmpty()) {              // round 22: the phone says where these start in its list
                    int next = metaInt(meta[12]) + g.size();
                    if (fromGrid) swipeFrom = next; else fetched = next;
                } else if (!rel) {                              // the related lives are no part of that list
                    fetched += g.size();
                    if (fromGrid) swipeFrom += g.size();
                    if (look) lookUnsupported = true;
                }
                if (look) Diag.log("swiping: fresh look gave " + g.size() + " lives, " + (list.size() - before) + " new");
                boolean goesOn = endless() && !list.isEmpty();
                if (g.isEmpty() && !goesOn) endOfList = true;
                // Pages where every live was hidden (marked ♂, ended or already in the list): ask again, but at most
                // five times in a row, so a list of only hidden lives can't keep the phone busy for ever.
                if (!rel) filteredRuns = list.size() == before && !g.isEmpty() ? filteredRuns + 1 : 0;
                if (filteredRuns >= MAX_FILTERED_RUNS) {
                    filteredRuns = 0;
                    pendingStep = false;
                    if (list.isEmpty() || pos >= list.size() - 1) say("Every live the phone found here is hidden or already shown.\nSwipe up to ask again.");
                    return;
                }
                // The user left the app while this was loading: keep the rooms, but start nothing (no playing, no
                // further request to the phone). onStart picks up from here.
                if (!started) { pendingStep = false; return; }
                if (goesOn && (g.isEmpty() || rel && list.size() == before)) { swipeDry(gen, playFirst, source); return; }
                if (!g.isEmpty() && list.size() == before && (list.isEmpty() || pendingStep)) { fetchMore(gen, playFirst); return; }
                if (list.isEmpty()) {
                    say(kind.equals("search") ? "No lives found for “" + query + "”." : "The phone found no lives. TikTok may want a check: look for the notice here, or open TikLive on the phone.");
                    return;
                }
                showInfo();
                if (playFirst && pos < 0) step(1);
                else if (pendingStep) { pendingStep = false; say(""); step(1); }
            });
        });
    }

    static String keyOf(Room r) { return r.user.isEmpty() ? r.key() : "@" + r.user.toLowerCase(Locale.ROOT); }

    private void addRoom(Room r) {
        if (r.status == 4) return;
        if (keys.add(keyOf(r))) list.add(r);
    }

    private void step(int d) {
        if (list.isEmpty()) { if (!kind.equals("favorites")) loadList("feed", ""); return; }
        if (d > 0 && pos >= 0 && endOfList && list.size() == 1) { loadList("feed", ""); return; }
        int n = pos;
        boolean found = false;
        for (int tries = 0; tries < list.size(); tries++) {
            n += d;
            if (n < 0) { toast("This is the first one."); return; }
            if (n >= list.size()) {
                if (endOfList && endless() && swipeLookOk()) endOfList = false;      // round 22 (F8): 90 s on, ask again
                if (endOfList) n = 0;
                else { say("Finding more lives…"); fetchMore(listGen, false); pendingStep = true; return; }
            }
            Long dead = deadUntil.get(list.get(n).key());
            if (dead == null || dead < SystemClock.elapsedRealtime()) { found = true; break; }
        }
        if (!found) {
            // Every live here failed a moment ago: stop instead of going round again. The next swipe retries them
            // (their "dead" marks are dropped), so a link that came back works at once.
            autoSkips = 0;
            for (Room r : list) deadUntil.remove(r.key());
            if (player != null) player.stop();
            stopChat();               // round 11 (T17): the last live's chat no longer keeps its page open on the phone
            say("None of these are live right now.\nSwipe up to try again.");
            return;
        }
        pos = Math.max(0, Math.min(n, list.size() - 1));
        playRoom(list.get(pos));
        boolean fromGrid = kind.equals("browse");
        final int ahead = fromGrid || kind.equals("feed") ? 5 : 3;           // round 22 (F9): the LIVE feed too (was 3)
        if (wantAhead(endOfList, prefetchDry, list.size(), pos, ahead)) {
            // The next page is fetched on the phone's one TikTok page, which the chat of this live is about to use:
            // with chat on and another live still queued, let the chat start first (12 s), then fetch.
            // Round 12 F8: on the last live too (it used to fetch at once there and take the page the 💬 send needs).
            // A swipe past the end still fetches at once (above); with chat off nothing changes.
            // Round 14 F23: lives past a Browse pick come from the phone's memory (no page), so no wait for the chat.
            long delay = prefs.showChat() && !fromGrid ? 12_000 : 0;
            if (delay == 0) fetchMore(listGen, false);
            else {
                final int g = listGen;
                // Round 22 (F9): looked at again then: another swipe's ask may have brought the page already.
                main.postDelayed(() -> {
                    if (g == listGen && started && !browseOpen && !destroyed && wantAhead(endOfList, prefetchDry, list.size(), pos, ahead)) fetchMore(g, false);
                }, delay);
            }
        }
    }

    private boolean pendingStep;
    /** Round 14 F27: the topic whose grid the playing list came from. */
    private String pickTopic = "";
    /** Round 14 F23: where the phone's kept "All" list goes on for swiping past a Browse pick. */
    private int swipeFrom;
    private int filteredRuns;                   // pages in a row where every live was filtered out
    static final int MAX_FILTERED_RUNS = 5;

    private String phoneProblem(String why) {
        if (helperRefused(why)) {
            // The phone itself answered (its address works) but nothing listens on the helper's port.
            return "The phone answered at " + link.host() + ", but the TikLive helper is not running there.\n"
                    + "On the phone open TikLive and turn the helper on." + "\n(" + why + ")";
        }
        return "Can't reach the phone at " + link.host() + ".\nIs the TikLive helper on, and is this tablet on the phone's hotspot?"
                + (why == null || why.isEmpty() ? "" : "\n(" + why + ")");
    }

    private String phoneProblem(Exception e) { return phoneProblem(e == null ? "" : e.getMessage()); }

    /**
     * A refused connection means the phone's address is up but no helper listens (turned off, or stopped by Android);
     * a timeout or "unreachable" means no link to the phone at all. Pure, so it is unit-tested.
     */
    static boolean helperRefused(String why) {
        if (why == null) return false;
        String w = why.toLowerCase(Locale.ROOT);
        return w.contains("econnrefused") || w.contains("connection refused");
    }

    // ---------------------------------------------------------------- Browse

    private void openBrowse() { openBrowse(false); }

    private void openBrowse(boolean viaBack) {
        browseViaBack = viaBack;
        final boolean made = browse == null;     // a new grid has just built its chips and cards itself
        if (browse == null) {
            // Round 13 (Tj: use his TikTok account's recommendations as much as possible): "For you" once, then his choice.
            // Before the grid is made, so its order pill shows For you from the start.
            if (prefs.round13ForYouOnce()) Diag.log("Browse order set to For you (round 13, once)");
            if (prefs.round16WomenOnce()) {
                Diag.log("♀ first now uses the name guess and TikTok's gender too (round 16, once)");
                toast("♀ first now also uses names and TikTok's gender (change it in ⚙).");
            }
            if (prefs.round23WomenOnce()) {
                Diag.log("Browse shows women only (round 23, once)");
                toast("Browse now shows women only. The “♀ Women” button brings everyone back.");
            }
            browse = new BrowseView(this, prefs, new BrowseView.Listener() {
                @Override public void onPick(List<Room> shown, int index) { browsePick(shown, index); }
                @Override public void onRefresh() { forceSearch = true; loadBrowse(true); }
                // Scrolling, or a page that showed nothing new: only while TikLive is on the screen (a fling that
                // ends after Home, or an ask queued just before onStop, must not load a page in the background).
                @Override public void onMore() { if (started) loadBrowse(false); }
                @Override public void onBottom() { emptyLooks = 0; lookAgainSoon(); }        // round 22 (F2)
                @Override public void onMoreTap() { moreTapped(); }
                // Round 10: Browse is TikLive's home screen; its ✕ closes TikLive and lets the phone helper rest at once.
                @Override public void onClose() { closeApp(); }
                @Override public void onSettings() { showSettings(); }
                @Override public void onHold(Room r) { markMenu(r); }
                @Override public void onTopic(String id) { browseTopicChanged(); }
                @Override public void onAddTopic() { askTopic(); }
                @Override public void onHoldTopic(String id) { removeTopic(id); }
                @Override public void onSort() {
                    // All: the phone orders its whole kept list, so ask again; a topic is sorted here (its list is small).
                    if (Topics.ALL.equals(prefs.browseTopic())) browseTopicChanged();
                }
                // Round 23: from what the phone holds (kept): no page load there, back in a moment.
                @Override public void onFilter() { browseAnew("kept"); }
                @Override public void onMixIn() { browseAnew("kept"); }
                @Override public void onSearch() { askSearch(true); }       // round 12 F21
                @Override public void onFavorites() { showFavorites(); }
            });
            browse.setTaste(taste());
            browse.setModel(model());
            sendTaste();                               // round 15 (N1): the phone ranks "For you" with the same model
            root.addView(browse, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        browseOpen = true;
        stopChat();
        // Round 15 audit: the live just left counts now (its good watch leans the grid Tj is about to see), and the grid's
        // half-hour clock moves on.
        playEnded();
        browse.touchSession();
        blendW = null;                                  // Round 16 (F7): a new opening, a new blend draw
        // A feed page still on its way must not take the phone's one page from the grid's load ("busy"): drop it.
        listGen++;
        loadingMore = false;
        pendingStep = false;
        playGen++;                                    // a lookup still on its way must not start a stream behind the grid
        main.removeCallbacks(watchdog);
        bufferingSince = 0;
        keepAwake(false);                             // the screen may sleep again after a minute
        say("");
        browse.setVisibility(View.VISIBLE);
        // Frees the decoder while browsing, once the grid is drawn (S1). After setVisibility, which has asked for that
        // drawing: a message posted before it would run before the drawing, and the grid would wait for the release.
        dropPlayer(true);
        gridWaits = false;
        // The busiest topics move to the front (not under a finger). A grid made just now did this already (round 11:
        // the cold start built every chip twice).
        if (!viaBack && !made) { browse.buildChips(); browse.rebuild(); }
        browse.onShow();
        if (browse.isEmpty()) loadBrowse(true, 0, "quick");
        else if (SystemClock.elapsedRealtime() - browseAt > 60_000) loadBrowse(true);
        else searchAgain();                             // round 23: the live just watched ended the phone's search
        lookAgainSoon();
    }

    // Round 23: the phone's background search for women's names and topics (Sweep), while Browse All or ♀ Women is in front.
    private boolean phoneSweeping;                      // it runs now, as the phone last said
    private boolean sweepOpen;                          // Browse came to the front with its list still fresh: it starts again
    private boolean phoneFypCalls;                      // the phone reads the For You page without taking its page
    private boolean pickWomen;                          // the grid the playing list came from showed women only

    /** Browse's lists the background search fills. */
    private boolean sweptTopic() { String t = prefs.browseTopic(); return Topics.ALL.equals(t) || Topics.WOMEN.equals(t); }

    /** "&w=1": the phone hands out only women's lives (the "Women" filter, in All). */
    private String womenArg() { return browse != null && browse.womenOnly() && Topics.ALL.equals(prefs.browseTopic()) ? "&w=1" : ""; }

    private void pollSoon(long ms) {
        main.removeCallbacks(feedInfoPoll);
        main.postDelayed(feedInfoPoll, ms);
    }

    /** How soon the phone is asked again what it found: sooner while the grid waits for more or the list is new. Pure, unit-tested. */
    static long pollGap(boolean waiting, long sinceList) { return waiting || sinceList < 45_000 ? 5_000 : 15_000; }

    private void searchAgain() {
        if (!sweptTopic()) return;
        sweepOpen = true;
        pollSoon(500);
    }

    private boolean browseFresh;                        // the load in flight is a fresh first page

    /** The first page again at once, whatever load is on its way ({@code how}: see loadBrowse). */
    private void browseAnew(String how) {
        if (browseLoading && browseFresh && "kept".equals(how)) how = "quick";      // that fresh list is still wanted: it follows in 8 s
        browseGen++;
        PhoneLink.cancel(browseCall);
        browseLoading = false;
        loadBrowse(true, 0, how);
    }

    /**
     * Browse while the phone keeps looking (its LIVE feed, round 23: or its background search): every 5-15 s a cheap /feedinfo.
     * When both have stopped, the grid is reloaded once from what the phone found (only when it rests at its top; else the
     * line says ⟳ shows them).
     */
    private int feedInfoFails;
    /** Round 14 F22: the phone's count at the last automatic "ask on" (reset by a fresh list). */
    private int resumeTotal;

    private void pollFeedInfo() {
        if (!started || destroyed || !browseOpen || browse == null || !(phoneLooking || phoneSweeping || sweepOpen)) return;
        // Round 23: a profile over the grid works with the phone's page: nothing is asked for Browse until it closes.
        if (profileOpen()) { pollSoon(15_000); return; }
        final int gen = browseGen;
        // Round 23: go=1: the phone's background search goes on (or starts again: open=1); at: what the grid has of its list.
        final boolean swept = sweptTopic();
        final String path = !swept ? "/feedinfo" : "/feedinfo?go=1&at=" + browseFetched + (sweepOpen ? "&open=1" : "")
                + (Topics.WOMEN.equals(prefs.browseTopic()) ? "&w=1" : womenArg());
        bg.execute(() -> {
            JSONObject o;
            try { o = link.get(path, 4000); } catch (Exception e) { o = null; }
            final JSONObject f = o;
            main.post(() -> {
                if (gen != browseGen || !started || destroyed || !browseOpen || browse == null) return;
                // Round 14 F7: one lost /feedinfo no longer ends "still looking": up to 3 misses in a row are asked again.
                if (f == null || !f.optBoolean("ok")) {
                    if (++feedInfoFails < 3) { pollSoon(15_000); return; }
                    feedInfoFails = 0;
                    phoneLooking = phoneSweeping = sweepOpen = false;
                    browse.setLooking(false);
                    browse.setSearching("");
                    return;
                }
                feedInfoFails = 0;
                sweepOpen = false;
                int total = f.optInt("total", phoneTotal);
                final boolean busy = f.optBoolean("busy"), was = phoneLooking, wasOn = phoneLooking || phoneSweeping;
                boolean grew = total > phoneTotal;
                phoneTotal = total;
                phoneLooking = busy && Topics.ALL.equals(prefs.browseTopic());
                phoneSweeping = swept && f.optBoolean("sweep");
                phoneFypCalls = f.optBoolean("fc");
                browse.setPhoneTotal(total);                // round 18 (F3): the count line says how many the phone holds
                browse.setLooking(phoneLooking);
                browse.setSearching(phoneSweeping ? f.optString("word", "") : "");
                // Round 14 F22: the grid stopped asking (an empty page came earlier) while the phone found more: ask on, from
                // what the phone holds (no page load there), so an endless scroll is not stuck behind a ⟳.
                // Only for lives found since the last such resume (resumeTotal), so it can never keep the phone busy by itself.
                // Round 23: also when the grid is short or Tj waits at its end (nothing scrolls there, so nothing asked).
                final boolean waiting = browse.isEnd() || browse.nearBottom();
                if (phoneLooking || phoneSweeping) pollSoon(pollGap(waiting, SystemClock.elapsedRealtime() - browseAt));
                if (waiting && total > browseFetched && total > resumeTotal && !browseLoading && started && !profileOpen()) {
                    resumeTotal = total;
                    browse.setEnd(false);
                    loadBrowse(false);
                }
                // Round 13: the phone has stopped looking: the For You page can be read now without stopping that.
                if (was && !phoneLooking && prefs.browseOrder() == Prefs.ORDER_FORYOU && browse.accountSource()) loadAccountPicks();
                if (!wasOn || phoneLooking || phoneSweeping || !Topics.ALL.equals(prefs.browseTopic())) return;
                // Round 12 F30: the phone stopped and TikTok's feed has nothing more for this look: say how to get new ones.
                // Round 22 (F2): the grid looks again by itself at its end; only an older phone still needs ⟳.
                if (!f.optBoolean("more", true) && !grew) {
                    if (lookUnsupported) browse.setNote("TikTok has no more lives for this look: ⟳ starts a fresh one.");
                    else lookAgainSoon();
                }
                if (!grew && total <= browseFetched) return;
                if (keptReloadDone || browseLoading) return;
                keptReloadDone = true;
                // Round 23: only when the grid rests at its top: it never changes under Tj's finger.
                if (browse.restsAtTop()) loadBrowse(true, 0, "rest");
                else browse.setNote("The phone found " + total + " lives: ⟳ shows them in order.");
            });
        });
    }

    // ---------------------------------------------------------------- the last Browse list, kept on the tablet

    private static final int SAVED_MAX = 120;
    private static final Object SAVE_LOCK = new Object();

    /** Keeps the grid's first page on the tablet (its own worker; no stream addresses: they expire). */
    private void saveList(String topic, List<Room> rooms) {
        final List<Room> copy = new ArrayList<>(rooms.subList(0, Math.min(rooms.size(), SAVED_MAX)));
        final java.io.File dir = getCacheDir();
        bg.execute(() -> {
            try {
                org.json.JSONArray a = new org.json.JSONArray();
                for (Room r : copy) {
                    JSONObject o = r.toJson(-1);
                    // Round 14 F12: a live with status 0 (live only because it had streams) kept no proof of being live once
                    // its streams were dropped, so the restored grid threw it away: it is saved as live (2). A tap still
                    // looks the live up afresh (/room), so a saved card is never taken as proof.
                    if (r.isLive()) o.put("status", 2);
                    o.remove("streams"); o.remove("fq"); o.remove("tf");      // round 22 (F3): tf is a stream address too
                    a.put(o);
                }
                String body = new JSONObject().put("topic", topic).put("at", System.currentTimeMillis()).put("rooms", a).toString();
                // Round 14 F12: two saves on the two workers never write the same temporary file at once.
                synchronized (SAVE_LOCK) {
                    java.io.File tmp = new java.io.File(dir, "browse.json.tmp");
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) { out.write(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                    if (!tmp.renameTo(new java.io.File(dir, "browse.json"))) tmp.delete();
                }
            } catch (Exception e) { Diag.log("browse list not kept: " + e); }
        });
    }

    /** An empty grid opening: the list kept from last time shows at once, marked with its age, until the phone answers. */
    private void paintSavedList(String topic, int gen) {
        final java.io.File f = new java.io.File(getCacheDir(), "browse.json");
        bg.execute(() -> {
            List<Room> rooms = new ArrayList<>();
            long at;
            try {
                if (!f.isFile() || f.length() > 2_000_000) return;
                // Round 12 F20: read once (it was String -> bytes -> String: two more 2 MB copies at a cold start).
                String text;
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { text = Net.readAll(in, 2_000_000); }
                JSONObject o = new JSONObject(text);
                at = o.optLong("at");
                if (!topic.equals(o.optString("topic")) || !savedListUsable(at, System.currentTimeMillis())) return;
                org.json.JSONArray a = o.optJSONArray("rooms");
                if (a != null) for (int i = 0; i < a.length(); i++) rooms.add(Room.fromJson(a.getJSONObject(i)));
            } catch (Exception e) { return; }
            if (rooms.isEmpty()) return;
            final long age = at;
            main.post(() -> {
                if (gen != browseGen || !browseLoading || browse == null || !browse.isEmpty() || !browseOpen) return;
                browse.replaceAll(rooms);
                browse.setLoading(true, savedListNote(age, System.currentTimeMillis()));     // the line while it loads
            });
        });
    }

    /**
     * Whether an empty grid shows the list kept on the tablet while the phone answers (round 11; pure, unit-tested): a
     * first fresh load does, the cold start's "quick" one included. Before round 11 the quick load was left out, so on
     * every cold start the grid stayed empty for the phone's whole first load (up to 26 s when the phone had rested and
     * kept nothing), although the README says the last list shows at once. Not a retry, a "kept" reload, or a grid with
     * cards; the phone's answer replaces it in place, and it is never shown over an answer that came first.
     */
    static boolean showSavedFirst(boolean fresh, int attempt, boolean gridEmpty, String how) {
        return fresh && attempt == 0 && gridEmpty && (how.isEmpty() || "quick".equals(how));
    }

    /** A kept list is shown when it is under 6 hours old (older ones are mostly ended lives). */
    static boolean savedListUsable(long at, long now) { return at > 0 && now >= at && now - at < 6 * 3_600_000L; }

    static String savedListNote(long at, long now) {
        long min = Math.max(0, (now - at) / 60_000);
        return "From " + (min < 1 ? "a moment" : min == 1 ? "1 min" : min + " min") + " ago · the phone is finding today's lives…";
    }

    /** {@code resume}: go back to the live that was playing (or say how to start one). */
    private void closeBrowse(boolean resume) {
        if (!browseOpen) return;
        browseOpen = false;
        browseViaBack = false;
        // A grid load (or its delayed retry) must not go on behind a playing live: it would take the phone's page.
        browseGen++;
        PhoneLink.cancel(browseCall);
        stopPicks();                                   // round 13: the account's / backup's picks must not either
        browseLoading = false;
        phoneLooking = phoneSweeping = sweepOpen = false;      // round 23: the live's requests end both on the phone
        browse.setLooking(false);
        browse.setSearching("");
        main.removeCallbacks(feedInfoPoll);
        main.removeCallbacks(lookAgain);
        browse.setLoading(false, "");
        browse.setVisibility(View.GONE);
        browse.onHide();
        if (!resume) return;
        if (room != null) playRoom(room);
        else say("Tap Browse to pick a live, or LIVE for the feed.");
    }

    /**
     * The first page of the grid or the next one, for the chosen topic. "All" asks the phone's kept LIVE feed list
     * (a reload keeps the lives of the last 30 minutes and adds new ones); a topic asks the phone's merged searches.
     */
    private void loadBrowse(boolean fresh) { loadBrowse(fresh, 0); }

    /** {@code attempt}: 0 for a load the user (or a screen change) started, 1 and 2 for the automatic retries. */
    private void loadBrowse(boolean fresh, int attempt) { loadBrowse(fresh, attempt, ""); }

    /**
     * {@code how}: "" a normal load; "quick" (Browse opened with an empty grid) lets the phone answer at once with the
     * lives it kept, then the fresh list is asked 8 s later; "kept" is the list again from what the phone found while
     * it kept looking (no page load on the phone).
     */
    private void loadBrowse(boolean fresh, int attempt, String how0) {
        // Round 23: "rest" is "kept" asked by itself: put on the screen only if the grid still rests at its top when it comes.
        final boolean rests = "rest".equals(how0);
        final String how = rests ? "kept" : how0;
        if (browseLoading || destroyed || browse == null) return;
        // Round 14 F22, round 22 F2: "look": a fresh look at the end of a dry list. Its lives are ADDED on both devices (the
        // long list Tj scrolled through stays, and the phone's places in it), not put in place of it.
        final boolean look = "look".equals(how);
        // Round 12 F11: a profile over the grid uses the phone's one page: no grid load (the 8 s fresh list, a kept reload)
        // takes it from the profile. closeProfile reloads a stale grid.
        if (profileOpen()) { gridWaits = true; return; }
        browseLoading = true;
        browseFresh = fresh && !"kept".equals(how);
        if (fresh && !"kept".equals(how)) keptReloadDone = false;
        if (!Topics.ALL.equals(prefs.browseTopic()) && phoneLooking) {     // "still looking" is about All only
            phoneLooking = false;
            browse.setLooking(false);
        }
        if (!sweptTopic()) { sweepOpen = false; if (phoneSweeping) { phoneSweeping = false; browse.setSearching(""); } }          // round 23
        final int gen = ++browseGen;
        final int from = fresh ? 0 : browseFetched;
        final String topic = prefs.browseTopic();
        final boolean all = Topics.ALL.equals(topic);
        browse.setLoading(true, fresh ? "Finding lives…" : look ? "Looking again for fresh lives…" : browse.isEmpty() ? "Finding more lives…" : "");
        final long askedAt = lastAskAt = SystemClock.elapsedRealtime();
        // The phone's reason for an empty list, where a topic's lives came from, then (All) its count, still looking, kept.
        final String[] meta = newMeta();
        final String extra = look ? "&look=1" : !all || !fresh ? "" : "kept".equals(how) ? "&kept=1" : "quick".equals(how) ? "&quick=1" : "";
        if (showSavedFirst(fresh, attempt, browse.isEmpty(), how)) paintSavedList(topic, gen);
        // Round 12 F23: TikTok's order and "For you" ask the phone for TikTok's own order (sort 0, no re-ranking there).
        final int order = prefs.browseOrder();
        if (fresh && all && order == Prefs.ORDER_FORYOU) sendTaste();
        // Round 15 (N1): "For you" asks the phone to rank everything it holds with Tj's model (once the phone took it), unless
        // the account leads and "Order the rest by what TikLive learned" is off (then TikTok's own order, as before).
        // Round 15 audit: one order per list: a fresh list decides it, its later pages and the swipe past the grid keep it.
        if (order != Prefs.ORDER_FORYOU) browseSort = phoneSort(order);
        else if (fresh || browseSort < 0) browseSort = phoneRanks && (prefs.tuneForYou() || browse == null || !browse.accountSource())
                ? TikTokBridge.SORT_FORYOU : phoneSort(order);
        final int sort = browseSort;
        final String womenArg = womenArg();             // round 23
        final boolean force = fresh && forceSearch;
        forceSearch = false;
        final java.util.concurrent.atomic.AtomicReference<java.net.HttpURLConnection> handle = new java.util.concurrent.atomic.AtomicReference<>();
        browseCall = handle;
        bg.execute(() -> {
            if (gen != browseGen) return;          // another topic was chosen already: do not spend a worker on this one
            List<Room> got = null;
            String why = "";
            boolean said = false;
            try {
                // All: the phone sorts its whole kept list by viewers (not only this page), and each live carries just
                // the two streams this tablet would try first.
                String qs = "&quality=" + prefs.quality();
                got = all ? link.rooms("/feed?from=" + from + "&n=40&keep=1&sort=" + sort + womenArg + qs + extra, 35000, meta, handle)
                          : link.rooms("/topic?t=" + Uri.encode(topic) + "&from=" + from + "&n=40&sort=" + sort
                                  + (force ? "&force=1" : "") + qs + followingExtra(topic), 45000, meta, handle);
            }
            catch (PhoneLink.HelperError e) { why = e.getMessage(); said = true; }
            catch (Exception e) { why = e.getMessage(); }
            final List<Room> g = got;
            final boolean phoneSaid = said;
            final String w = why;
            main.post(() -> {
                if (gen != browseGen) return;          // another topic was chosen meanwhile: that load answers
                browseLoading = false;
                if (destroyed) return;
                if (g == null) {
                    dryEnd = false;                    // round 22: a failure is no end of the list: no look by itself
                    final String problem = phoneSaid ? phoneSays(w) : phoneProblem(w);     // made only on a failure
                    // The tablet often joins the phone's hotspot a few seconds after the app opens: for a link that is
                    // not up yet (a failure that came at once, not the phone's answer and not a long wait that timed
                    // out) try again after 4 s and 8 s before giving up.
                    if (fresh && !phoneSaid && attempt < 2 && started && SystemClock.elapsedRealtime() - askedAt < 10_000) {
                        browse.setLoading(true, "Waiting for the phone…");
                        browseLinkDown = true;
                        main.postDelayed(() -> {
                            if (gen != browseGen || destroyed || browse == null || browseLoading) return;   // something newer took over
                            if (!started) { browse.setEnd(true); browse.setLoading(false, problem + "\n(⟳ tries again)"); return; }
                            loadBrowse(true, attempt + 1);
                        }, attempt == 0 ? 4000 : 8000);
                        return;
                    }
                    browse.setEnd(true);               // no automatic asking again after a failure
                    if (!fresh && (phoneLooking || phoneSweeping)) pollSoon(15_000);       // round 23: the phone still finds lives
                    browseLinkDown = !phoneSaid;       // a new network link tries again by itself
                    browse.setLoading(false, problem + "\n(⟳ tries again)");
                    return;
                }
                browseLinkDown = false;
                if (rests && !browse.restsAtTop()) {
                    browse.setLoading(false, "");
                    browse.setNote("The phone found " + phoneTotal + " lives: ⟳ shows them in order.");
                    return;
                }
                if (all) {
                    phoneLooking = !meta[3].isEmpty();
                    if (!meta[2].isEmpty()) phoneTotal = Integer.parseInt(meta[2]);
                    browse.setPhoneTotal(phoneTotal);       // round 18 (F3)
                    browse.setLooking(phoneLooking);
                    main.removeCallbacks(feedInfoPoll);
                    phoneFypCalls = !meta[14].isEmpty();
                }
                if (all || Topics.WOMEN.equals(topic)) {       // round 23
                    phoneSweeping = !meta[13].isEmpty();
                    if (phoneLooking || phoneSweeping) pollSoon(pollGap(fresh || browse.nearBottom(), 0));
                }
                if (fresh && "quick".equals(how) && "kept".equals(meta[4])) {
                    // A quick list from what the phone kept: the fresh one is asked in 8 s (it replaces this one in place).
                    main.postDelayed(() -> {
                        if (gen != browseGen || destroyed || !started || !browseOpen || browseLoading) return;
                        loadBrowse(true);
                    }, 8000);
                }
                if (fresh && !all) prefs.setTopicWorked(!g.isEmpty());
                // Round 12 F11: one apply path. A fresh load that was empty or "kept" used to be applied twice (replaceAll,
                // then addAll of the same rooms, which counted as an empty page and asked up to 3 pages for nothing).
                boolean grew = true;
                if (fresh) { browseFetched = 0; resumeTotal = 0; browse.replaceAll(g); }    // keeps the scroll position on a reload
                else {
                    if (look && !g.isEmpty()) browse.setEnd(false);        // before addAll, which may ask for the next page
                    grew = browse.addAll(g);
                }
                if (fresh && !g.isEmpty() && !"kept".equals(meta[4])) saveList(topic, g);
                if (look && !meta[12].isEmpty()) browseFetched = metaInt(meta[12]) + g.size();     // the phone says where they start
                else browseFetched += g.size();
                if (look && meta[12].isEmpty()) { lookUnsupported = true; Diag.log("dry feed: the phone's TikLive is older and knows no looks"); }
                if (look) Diag.log("dry feed: look gave " + g.size() + " lives, grid now " + browse.shownCount());
                if (grew) emptyLooks = 0; else if (look) emptyLooks++;
                dryEnd = all && !fresh && g.isEmpty();
                browseAt = SystemClock.elapsedRealtime();
                // Round 14 F29: one line per later page (how fast endless scrolling is fed).
                if (!fresh) Diag.log("browse page from=" + from + ": " + g.size() + " lives in " + (browseAt - askedAt) + " ms");
                if (g.isEmpty()) browse.setEnd(true);
                String reason = meta[0].isEmpty() ? "" : " " + meta[0];
                String none = all ? "No more lives right now."
                        : "No more lives for " + Topics.label(topic) + " right now.";
                if (fresh && !all) none = "Nothing found for " + Topics.label(topic) + "." + reason + " Tap All for every live.";
                if (fresh && all) none = "No lives right now." + reason;
                if (dryEnd && look && !meta[12].isEmpty() && !meta[0].isEmpty()) none = meta[0];      // why the phone did not look
                else if (dryEnd && emptyLooks >= MAX_EMPTY_LOOKS) none = "No new lives for now. Scroll down or tap More lives to look again.";
                if (fresh || !g.isEmpty()) browse.setNote(g.isEmpty() ? "" : viaNote(meta[1], Topics.label(topic)));
                // Round 13 (was round 12 F27's note): which source Browse uses, said on its own line, and the account's (or
                // the backup's) picks asked for "For you". A "kept" list says nothing new about the phone's account.
                if (all && fresh && !"kept".equals(meta[4])) applySource(meta, Math.max(g.size(), metaInt(meta[15])), order);
                browse.setLoading(false, g.isEmpty() ? none : "");
                // Round 12 F26: live favorites the feed may lack, after a fresh "All" list (at most once a minute).
                if (all && fresh && !g.isEmpty()) loadFavoriteLives();
                // Round 12 F30, round 22 F2: the end of a dry list: a fresh look at the LIVE feed (at most every 90 s).
                if (dryEnd) lookAgainSoon();
            });
        });
    }

    // ---------------------------------------------------------------- round 13: Tj's TikTok account first, backup picks second

    private String phoneSigned = "";            // the phone's last "1" / "0" ("" not heard yet): /watch is not asked on "0"
    private int lastSource;                     // the last source logged (Reco.SRC_*), so the log says each change once
    private long acctPicksAt = -10 * 60_000L, fypAskAt = -10 * 60_000L, backupAt = -10 * 60_000L;
    private boolean acctPicksBusy, backupBusy;
    private volatile boolean picksWanted;       // false once Browse closes or TikLive leaves the screen: no more picks asks
    private final java.util.concurrent.atomic.AtomicReference<java.net.HttpURLConnection> picksCall = new java.util.concurrent.atomic.AtomicReference<>();
    private String backupTopic = "";
    private long modeCountedAt = -10 * 60_000L;
    static final long ACCOUNT_PICKS_MS = 60_000L, FYP_ASK_MS = 10 * 60_000L, BACKUP_PICKS_MS = 10 * 60_000L;

    /**
     * After a fresh Browse "All" list: decides the source (Reco.source: the account whenever it can be used), puts the line
     * that says so on Browse, and for "For you" asks the account's picks (followed lives, the For You page) or, only when the
     * account can't be used, the backup's picks.
     */
    private String lastGenderLine = "";
    private double[] blendW;            // Round 16 (F7): this Browse opening's blend draw (null: draw at the next list)
    private long blendSeed;
    private int blendMode = -1;

    /** Round 16 (F7): draw new blend weights? Only when none was drawn this opening or the mode changed. Pure. */
    static boolean blendNeedsDraw(double[] w, int drawnMode, int mode) { return w == null || drawnMode != mode; }

    private void applySource(String[] meta, int lives, int order) {
        if (browse == null) return;
        if (!meta[5].isEmpty()) phoneSigned = meta[5];
        boolean check = "1".equals(meta[8]);
        // Round 15 (supplement N9): the mode, with memory. A hard gate (not signed in, expired, a check, an empty list) goes
        // to the backup at once; otherwise the phone's feed health (S1 R2/N3) and Tj's own verdict on the sources (R3)
        // move it one step at a time (2 poor lists to go down, 3 healthy ones to come back).
        boolean gate = Reco.source(meta[5], meta[6], check, lives) == Reco.SRC_BACKUP;
        int ph = -1;
        try { if (meta.length > 10 && !meta[10].isEmpty()) ph = Integer.parseInt(meta[10]); } catch (NumberFormatException ignored) { }
        Events.Sources st = srcStats();
        Object[] verdict = Reco.outcomePenalty(st.seen, st.good);
        int health = ph < 0 ? -1 : Math.max(0, ph - (Integer) verdict[0]);
        // Round 16 (F2, Tj's log: "unknown /taste" at 20:03 and the model was never sent again that run): a phone that now
        // reports its feed health is a newer TikLive: the "older phone" latches are tried again (at most every 10 minutes).
        long nowH = SystemClock.elapsedRealtime();
        if (tasteHealNow(tasteUnsupported || picksUnsupported || relatedUnsupported || marksUnsupported, ph, nowH, tasteHealedAt)) {
            tasteHealedAt = nowH;
            tasteUnsupported = picksUnsupported = relatedUnsupported = marksUnsupported = false;
            tasteFails = 0;
            tasteSentAt = -10 * 60_000L;
            Diag.log("the phone now reports its feed health: trying TikLive's model, picks and related lives there again");
            sendTaste();
        }
        // Round 22: the same for the fresh looks, apart (a phone of round 15-21 reports its health but knows no looks).
        if (tasteHealNow(lookUnsupported, ph, nowH, lookHealedAt)) { lookHealedAt = nowH; lookUnsupported = false; }
        int[] ms = prefs.modeState();
        int before = ms[0];
        // Round 15 audit: the hysteresis counts sessions, not ⟳ taps: one step per 5 minutes (a gate, or its end, at once).
        long nowE = SystemClock.elapsedRealtime();
        int mode = ms[0];
        if (gate || ms[3] >= 0 || nowE - modeCountedAt >= 5 * 60_000L) {
            int[] old = ms.clone();
            mode = Reco.nextMode(ms, health, gate);
            modeCountedAt = nowE;
            if (!java.util.Arrays.equals(old, ms)) prefs.setModeState(ms);
        }
        String healthWhy = joinWhy(meta.length > 11 ? meta[11] : "", (String) verdict[1]);
        int src = mode == Reco.MODE_BACKUP ? Reco.SRC_BACKUP : Reco.SRC_ACCOUNT;
        String why = gate ? Reco.backupWhy(meta[5], meta[6], check, lives) : healthWhy;
        String line = order == Prefs.ORDER_FORYOU ? Reco.modeLine(mode, meta[7], why, prefs.tuneForYou()) : otherOrderLine(src, meta[7], why, order);
        browse.setSource(order == Prefs.ORDER_FORYOU && src == Reco.SRC_ACCOUNT, line);
        // This session's blend: one Thompson draw per source (✦ For You page, ◈ like this, ✧ TikLive), weighted by mode.
        // Round 16 (F7): ONE draw per Browse opening (as Reco and BrowseView say): before, every fresh list drew new weights
        // and a new seed, so setBlend never saw "the same" and the whole grid (up to 2000 lives) was sorted a second time.
        if (blendNeedsDraw(blendW, blendMode, mode)) {
            java.util.Random rng = new java.util.Random();
            blendW = Reco.blendWeights(mode, new double[]{st.sample(Events.SRC_FYP, rng), st.sample(Events.SRC_RELATED, rng), st.sample(Events.SRC_BACKUP, rng)});
            blendSeed = rng.nextLong();
            blendMode = mode;
        }
        double[] w = blendW;
        browse.setBlend(mode, w, blendSeed);
        Discover.STATS.set("browse mode", Reco.MODE_NAME[mode] + ", health " + health + (why.isEmpty() ? "" : " (" + why + ")")
                + String.format(java.util.Locale.US, ", blend ✦ %.2f ◈ %.2f ✧ %.2f", w[0], w[1], w[2]));
        String gl = browse.genderLine() + "; " + browse.topLine();     // Round 16 (F11, F17 f): once per change
        if (!gl.equals(lastGenderLine)) { lastGenderLine = gl; Diag.log(gl); }
        if (mode != before || src != lastSource) {
            lastSource = src;
            Diag.log("mode: " + Reco.MODE_NAME[before] + " -> " + Reco.MODE_NAME[mode] + (why.isEmpty() ? "" : " because " + why)
                    + ", health " + health + ", account state " + (meta[6].isEmpty() ? "?" : meta[6]));
        }
        if (order != Prefs.ORDER_FORYOU) return;
        picksWanted = true;
        if (src == Reco.SRC_ACCOUNT) {
            // Round 14 F25: with "tune" on, TikLive's learned picks (✧) stay below the account's own (◉, ✦). Round 15: blended
            // keeps them whatever "tune" says (that is what blended means).
            if (!prefs.tuneForYou() && mode != Reco.MODE_BLENDED) browse.clearPicks(Room.PICK_BACKUP);
            loadAccountPicks();
        } else {
            // Review M2: a check or one empty list is passing while the phone is still signed in: the account's picks of the
            // last minutes stay (still first); only a phone that is signed out or expired drops them.
            if (!stillSignedIn(meta[5], meta[6])) {
                browse.clearPicks(Room.PICK_FOLLOWING);
                browse.clearPicks(Room.PICK_FYP);
                fypAskAt = -10 * 60_000L;              // the next account list asks the For You page at once
            }
            loadBackupPicks();
        }
    }

    /** Two reasons in one line ("" when neither). Pure. */
    static String joinWhy(String a, String b) {
        a = a == null ? "" : a.trim();
        b = b == null ? "" : b.trim();
        return a.isEmpty() ? b : b.isEmpty() ? a : a + "; " + b;
    }

    /** Whether the phone is still signed in and TikTok has not called the sign-in expired (review M2). Pure. */
    static boolean stillSignedIn(String signed, String acct) {
        return "1".equals(signed) && !Reco.EXPIRED.equals(acct) && !Reco.OUT.equals(acct);
    }

    /** The source line for the orders other than "For you" (the same lives, ranked by viewers or as TikTok gave them). Pure. */
    static String otherOrderLine(int src, String name, String why, int order) {
        String n = Reco.cleanName(name).isEmpty() ? "" : " @" + Reco.cleanName(name);
        if (src == Reco.SRC_ACCOUNT) {
            return "Source: your TikTok account" + n + "'s LIVE feed, " + (order == Prefs.ORDER_TIKTOK ? "in TikTok's order"
                    : order == Prefs.ORDER_FEWEST ? "fewest viewers first" : "most viewers first") + ". ✦ For you puts your follows and For You page first.";
        }
        return "Source: TikTok's lives without your account's picks, because " + (why == null || why.isEmpty() ? "the account could not be used" : why) + ".";
    }

    /**
     * The account's picks for "For you": the live accounts Tj follows (each minute at most) and the lives his For You page
     * points at (each 10 minutes at most; the phone keeps its last reading for that long too). Its own thread: the For You
     * page can take the phone half a minute, and the two shared workers serve the grid and the chat.
     */
    private void loadAccountPicks() {
        long now = SystemClock.elapsedRealtime();
        if (acctPicksBusy || browse == null || !picksWanted) return;
        final boolean askFol = now - acctPicksAt >= ACCOUNT_PICKS_MS;
        // Review M4: the For You page takes the phone's page, which would end the phone's search for more lives: it waits
        // until that search has stopped (pollFeedInfo asks again then). force=1: the phone reads it afresh (review M3).
        // Round 23: a phone that reads it with calls (no page taken) is asked meanwhile too (in Tj's log it never got its turn).
        final boolean fypCalls = phoneFypCalls && (phoneLooking || phoneSweeping);
        final boolean askFyp = now - fypAskAt >= FYP_ASK_MS && (!phoneLooking || fypCalls);
        if (!askFol && !askFyp) return;
        if (askFol) acctPicksAt = now;
        if (askFyp) fypAskAt = now;            // set again when the answer comes (round 14 F7: a failed one retries sooner)
        acctPicksBusy = true;
        final String qs = "&quality=" + prefs.quality();
        new Thread(() -> {
            List<Room> fol = null, fy = null;
            String fyWhy = "";
            // Review H1: nopage=1: only the followed lives the phone has already seen (no page work behind a live Tj
            // may open now); each call can be cancelled when Browse closes, and none starts after that.
            List<Room> rel = null;
            if (askFol && picksWanted) {
                // Round 14 F29: n=40 (the phone gives at most 40 anyway).
                try { fol = link.rooms("/following?n=40&nopage=1" + qs, 30000, null, picksCall); }
                catch (Exception e) { if (picksWanted) Diag.log("account picks: following: " + e.getMessage()); }
                // Round 15 (study R4): what TikTok showed beside the lives Tj watched (no page work on the phone).
                if (picksWanted && !relatedUnsupported) {
                    try { rel = link.rooms("/related?n=40" + qs, 15000, null, picksCall); }
                    catch (PhoneLink.HelperError e) { if (String.valueOf(e.getMessage()).startsWith("unknown")) relatedUnsupported = true; }
                    catch (Exception e) { /* no link this minute */ }
                }
            }
            final List<Room> f3 = rel;
            if (askFyp && picksWanted) {
                String[] fm = {"", ""};
                try { fy = link.rooms("/foryoupage?n=40&force=1" + (fypCalls ? "&calls=1" : "") + qs, 50000, fm, picksCall); fyWhy = fm[0]; }
                catch (Exception e) { fyWhy = e.getMessage(); if (picksWanted) Diag.log("account picks: for you page: " + fyWhy); }
            }
            final List<Room> f1 = fol, f2 = fy;
            final String w = fyWhy;
            main.post(() -> {
                acctPicksBusy = false;
                long t = SystemClock.elapsedRealtime();
                // Round 14 F7: a For You reading that failed, or came back empty with a reason ("taken": the phone's page was
                // busy), is asked again in about a minute, not 10 (Tj's picks stayed missing that long).
                if (askFyp) fypAskAt = nextAskAt(t, f2 != null && (!f2.isEmpty() || w.isEmpty()), FYP_ASK_MS);
                if (destroyed || browse == null || !picksWanted) return;
                if (prefs.browseOrder() != Prefs.ORDER_FORYOU || !browse.accountSource()) return;    // the source changed meanwhile
                // Round 15 audit: one redraw for the three merges (each re-sorted the whole grid).
                if (f1 != null) {
                    List<Room> mine = new ArrayList<>();
                    for (Room r : f1) if (r.pick == Room.PICK_FOLLOWING || r.follow > 0) mine.add(r);    // not the favorites (★)
                    browse.mergePicks(mine, Room.PICK_FOLLOWING, t, false);
                }
                if (f2 != null) browse.mergePicks(f2, Room.PICK_FYP, t, false);
                if (f3 != null) browse.mergePicks(notHidden(f3), Room.PICK_RELATED, t, false);
                if (f1 != null || f2 != null || f3 != null) browse.rebuild();
                Diag.log("account picks: " + browse.pickCount(Room.PICK_FOLLOWING) + " followed live, " + browse.pickCount(Room.PICK_FYP)
                        + " from the For You page, " + browse.pickCount(Room.PICK_RELATED) + " like what you watched"
                        + (f2 != null && f2.isEmpty() && !w.isEmpty() ? " (" + w + ")" : ""));
                // Round 14 F25: then (never at the same time: the phone has one page) TikLive's learned searches, at most
                // every 10 minutes, and not while the phone is still looking for more lives.
                if ((prefs.tuneForYou() || browse.mode() == Reco.MODE_BLENDED) && !phoneLooking) loadBackupPicks();
            });
        }, "account-picks").start();
    }

    /** Round 14 F7: when the next ask counts from: now after a good answer, else so that it goes again in a minute. Pure. */
    static long nextAskAt(long now, boolean ok, long intervalMs) {
        return ok ? now : now - intervalMs + 60_000L;
    }

    /**
     * The backup's picks for "For you" (only when the account can't be used): one TikTok LIVE search per word TikLive
     * learned from the creators Tj watched longest and his favorites (at most 4, "p:" topic), at most every 10 minutes.
     */
    private void loadBackupPicks() {
        if (browse == null) return;
        long now = SystemClock.elapsedRealtime();
        // Review M6: once per 10 minutes whatever the words (they change with the live favorites' titles). Round 15: every
        // 5 minutes with /picks (it looks up the creators most likely live at this hour, a few at a time).
        long gap = picksUnsupported ? BACKUP_PICKS_MS : PICKS_MS;
        if (backupBusy || !picksWanted || now - backupAt < gap) return;
        // More words than are searched: picksTopic keeps only plain a-z / 0-9 ones (review, low).
        List<String> words = taste().searchWords(Reco.MAX_PICK_WORDS * 3, browse.favoriteTitles());
        // Round 16 (F12): the model's words, the newest searches and (with ♀ first on) a women's word come first, so what
        // TikLive learned reaches the phone's search (before, only the watched creators' words did).
        String women = prefs.browseFilter() == 3 || prefs.browseFilter() == Prefs.FILTER_WOMEN ? Reco.WOMEN_WORDS[(womenTurn++ & 0x7fffffff) % Reco.WOMEN_WORDS.length] : "";
        words = Reco.pickWordList(model().topWords(3), newestSearchWords(), women, words);
        final String id = Reco.picksTopic(words);
        if (id == null && picksUnsupported) { if (!"-".equals(backupTopic)) Diag.log("backup picks: nothing learned yet (watch a few lives or add favorites)"); backupTopic = "-"; return; }
        backupBusy = true;
        backupAt = now;
        backupTopic = id == null ? "-" : id;
        final String terms = Reco.pickTerms(words, tasteTags());
        if (!terms.equals(lastPickTerms)) { lastPickTerms = terms; Diag.log("picks search words: " + terms); }   // Round 16 (F12)
        final String qs = "&quality=" + prefs.quality();
        new Thread(() -> {
            List<Room> got = null, rel = null;
            final List<Room> fol = new ArrayList<>();
            String how = "";
            if (picksWanted && !picksUnsupported) {
                // Round 15 (S1 4.4): related lives, catalog creators likely live now and search calls, in one ask.
                String[] meta = {"", ""};
                try {
                    String path = "/picks?n=60&terms=" + Uri.encode(terms) + qs;
                    JSONObject o = new JSONObject(link.getText(path, 50000, picksCall));
                    if (!o.optBoolean("ok")) throw new PhoneLink.HelperError(o.optString("error"));
                    List<Room> all = PhoneLink.parseRooms(o);
                    rel = new ArrayList<>();
                    got = new ArrayList<>();
                    for (Room r : all) {
                        if (r.pick == Room.PICK_RELATED) rel.add(r);
                        else if (r.pick == Room.PICK_FOLLOWING || r.follow > 0) fol.add(r);     // audit: ◉ stays ◉, not ✧
                        else got.add(r);
                    }
                    how = o.optBoolean("search") ? "picks" : "picks+topic";
                } catch (PhoneLink.HelperError e) {
                    if (String.valueOf(e.getMessage()).startsWith("unknown")) { picksUnsupported = true; Diag.log("backup picks: the phone has an older TikLive (search topic used)"); }
                    else if (picksWanted) Diag.log("backup picks: " + e.getMessage());
                    how = "topic";
                } catch (Exception e) { if (picksWanted) Diag.log("backup picks: " + e.getMessage()); how = "topic"; }     // review T6: fall back
            } else how = "topic";
            // The old way (one search topic of learned words) when /picks could not search or the phone is older.
            // Round 15 audit: that page-load search is the phone's heaviest backup work: at most every 10 minutes, as
            // before /picks (it ran with every /picks, every 5 minutes, when the phone could not search).
            if (picksWanted && id != null && how.endsWith("topic") && SystemClock.elapsedRealtime() - topicAt >= BACKUP_PICKS_MS) {
                topicAt = SystemClock.elapsedRealtime();
                try {
                    List<Room> t = link.rooms("/topic?t=" + Uri.encode(id) + "&from=0&n=40&sort=0" + qs, 45000, null, picksCall);
                    if (got == null) got = new ArrayList<>();
                    got.addAll(t);
                } catch (Exception e) { if (picksWanted) Diag.log("backup picks: " + e.getMessage()); }
            }
            final List<Room> g = got, g2 = rel;
            final String h = how;
            main.post(() -> {
                backupBusy = false;
                if (g == null || destroyed || browse == null || !picksWanted) return;
                if (prefs.browseOrder() != Prefs.ORDER_FORYOU) return;
                if (browse.accountSource() && !prefs.tuneForYou() && browse.mode() != Reco.MODE_BLENDED) return;     // account, tuning off
                long t = SystemClock.elapsedRealtime();
                if (!fol.isEmpty()) browse.mergePicks(notHidden(fol), Room.PICK_FOLLOWING, t, false, false);     // review T1: add, never replace
                if (g2 != null) browse.mergePicks(notHidden(g2), Room.PICK_RELATED, t, false);
                browse.mergePicks(notHidden(g), Room.PICK_BACKUP, t);              // one redraw for all three
                Diag.log((browse.accountSource() ? "learned picks: " : "backup picks: ") + browse.pickCount(Room.PICK_BACKUP) + " lives"
                        + (g2 == null ? "" : ", " + browse.pickCount(Room.PICK_RELATED) + " like what you watched") + " (" + h + ", " + id + ")");
            });
        }, "backup-picks").start();
    }

    /** The lives of creators Tj did not hide (⊘ Not interested). */
    private List<Room> notHidden(List<Room> l) {
        List<Room> keep = new ArrayList<>();
        for (Room r : l) if (!prefs.isHidden(r.user)) keep.add(r);
        return keep;
    }

    /** Round 15: the room tags of the lives Tj watched well (taste model), most liked first: extra search terms. */
    private List<String> tasteTags() { return model().topTags(4); }
    private int womenTurn;
    private String lastPickTerms = "";

    /** Round 16 (F12): Tj's typed search words, newest first. */
    private List<String> newestSearchWords() {
        List<String> l = new ArrayList<>();
        for (String w : prefs.searchWords().split(",")) if (!w.isEmpty()) l.add(0, w);
        return l;
    }

    private volatile boolean picksUnsupported, relatedUnsupported;      // round 15 audit: set on worker threads
    static final long PICKS_MS = 5 * 60_000L;
    private volatile long topicAt = -10 * 60_000L;

    /** Round 13 (review H1): no more picks asks, and the one on its way ends (Browse closed, or TikLive left the screen). */
    private void stopPicks() {
        picksWanted = false;
        PhoneLink.cancel(picksCall);
    }

    /**
     * Let TikTok learn what Tj watches: while a live plays, the phone keeps that creator's live page open in its signed-in
     * page (video off), as the chat does. Only when the chat is not already doing it, the setting is on and the phone is not
     * known to be signed out; once 10 s into the live, then each minute while it plays.
     */
    private final Runnable watchPing = new Runnable() {
        @Override public void run() {
            if (destroyed || !started || watchSince == 0 || room == null || room.user.isEmpty() || browseOpen) return;
            main.postDelayed(this, 60_000);
            if (!prefs.learnOnTikTok() || "0".equals(phoneSigned)) return;
            if (prefs.showChat() && !chatHidden && room.user.equalsIgnoreCase(chatUser)) return;   // the chat keeps the page open
            long now = SystemClock.elapsedRealtime();
            if (now - lastWatchPingAt < 50_000) return;              // a pause and resume never asks more than once a minute
            lastWatchPingAt = now;
            final String user = room.user;
            new Thread(() -> {
                try {
                    JSONObject o = new JSONObject(link.getText("/watch?u=" + Uri.encode(user), 20000, watchCall));
                    String st = o.optString("state", "");
                    if ("not-signed-in".equals(st)) phoneSigned = "0";
                    if (!st.equals(lastWatchState)) { lastWatchState = st; Diag.log("let TikTok learn: @" + user + " " + st); }
                } catch (Exception e) { /* an older phone or no link: nothing to learn this minute */ }
            }, "watch").start();
        }
    };
    private volatile String lastWatchState = "";
    private long lastWatchPingAt = -60_000L;

    /** Round 13: a favorite added: TikLive's backup learns it at once (the live's words when it is in view). */
    private void learnFavorite(String user) {
        Room r = room != null && user.equalsIgnoreCase(room.user) ? room : null;
        if (r == null && browse != null) for (Room x : browse.shownRooms()) if (user.equalsIgnoreCase(x.user)) { r = x; break; }
        taste().favorite(user, r == null ? "" : r.title + " " + r.nick);
        tasteDirty = true;
    }

    private final java.util.HashSet<String> favWordsLearned = new java.util.HashSet<>();

    /** Round 12 F23: the phone's order for a Browse order (1 most, 2 fewest, 0 as TikTok served them). Pure. */
    /** The order the grid's list was asked in (round 15 audit), so the lives swiped past it follow the same order. */
    private int browseSort = -1;
    private int swipeSort() {
        int o = prefs.browseOrder();
        return o == Prefs.ORDER_FORYOU && browseSort >= 0 ? browseSort : phoneSort(o);
    }

    static int phoneSort(int order) {
        return order == Prefs.ORDER_FEWEST ? 2 : order == Prefs.ORDER_TIKTOK || order == Prefs.ORDER_FORYOU ? 0 : 1;
    }

    /** Round 12 F27: the line about the phone's sign-in ("0" not signed in, "1" signed in, "" an older phone). Pure. */
    static String signedNote(String signed, int order) {
        if ("0".equals(signed)) return "The phone is not signed in to TikTok, so these are TikTok's general lives. Sign in on the phone "
                + "(TikLive › Sign in to TikTok) for your account's LIVE feed.";
        if ("1".equals(signed) && order == Prefs.ORDER_TIKTOK) return "Signed in on the phone: TikTok's LIVE feed for your account, in TikTok's order.";
        return "";
    }

    private long dryLookAt = -10 * 60_000L;
    // Round 14 F22: 90 s (was 4 min). Reached only when Tj scrolled to the end of a dry list, and the look adds to the
    // grid instead of replacing it; the phone refuses it during a check, a sign-in or a 403/429 pause.
    static final long DRY_LOOK_MS = 90_000L;

    /** Looks in a row that brought nothing before the grid waits for Tj (a scroll at the end, or More lives). */
    static final int MAX_EMPTY_LOOKS = 3;
    /** More lives at a dry end looks at once, but not more often than this. */
    static final long TAP_LOOK_MS = 15_000L;
    private boolean dryEnd;                     // Browse "All": the last page came back empty (not a failure)
    private boolean lookUnsupported;            // the phone's TikLive is older and knows no looks
    private long lookHealedAt = -10 * 60_000L;
    private int emptyLooks;
    private final Runnable lookAgain = () -> { if (lookWait() == 0) startLook(); };

    /**
     * Round 22 F2: how long until a dry "All" list gets a fresh look by itself (0 now, -1 not at all): only on screen, near the
     * grid's end, every 90 s at most, and not after three that brought nothing. Whether the phone is "still looking" does not
     * matter: it always says so, because each page ask starts its search again (that is why the look never ran before). Pure.
     */
    static long lookDelay(boolean dryEnd, boolean nearBottom, boolean onScreen, int emptyLooks, long sinceLast) {
        if (!dryEnd || !nearBottom || !onScreen || emptyLooks >= MAX_EMPTY_LOOKS) return -1;
        return Math.max(0, DRY_LOOK_MS - sinceLast);
    }

    /** The grid of "All" is on the screen, idle, and the phone can be asked for a look. */
    private boolean lookOnScreen() {
        return started && !destroyed && browse != null && browseOpen && !profileOpen() && !browseLoading && !lookUnsupported
                && browseFetched > 0 && Topics.ALL.equals(prefs.browseTopic());
    }

    private long lookWait() {
        return lookDelay(dryEnd, browse != null && browse.nearBottom(), lookOnScreen(), emptyLooks, SystemClock.elapsedRealtime() - dryLookAt);
    }

    private void lookAgainSoon() {
        main.removeCallbacks(lookAgain);
        long d = lookWait();
        if (d >= 0) main.postDelayed(lookAgain, d);
    }

    private void startLook() {
        main.removeCallbacks(lookAgain);
        dryLookAt = SystemClock.elapsedRealtime();
        loadBrowse(false, 0, "look");
    }

    /** The More lives button: at a dry end it looks again now, else it asks for the next page. */
    private void moreTapped() {
        if (!started) return;
        emptyLooks = 0;
        if (dryEnd && lookOnScreen() && SystemClock.elapsedRealtime() - dryLookAt >= TAP_LOOK_MS) startLook();
        else loadBrowse(false);
    }

    /** An empty answer note for PhoneLink.rooms (what each place holds is said there). */
    private static String[] newMeta() {
        String[] m = new String[16];
        java.util.Arrays.fill(m, "");
        return m;
    }

    private static int metaInt(String s) { try { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; } }

    // ---------------------------------------------------------------- round 12 F26: live favorites in Browse "All"

    private long favLivesAt = -10 * 60_000L;
    private int favCursor;                      // where the next window of 40 favorites starts (rotates through all)
    private boolean favLivesBusy;

    /** The next {@code n} favorites from {@code cursor}, wrapping round (every favorite gets its turn). Pure. */
    static List<String> favWindow(List<String> favs, int cursor, int n) {
        List<String> out = new ArrayList<>();
        if (favs.isEmpty()) return out;
        int start = Math.floorMod(cursor, favs.size());
        for (int i = 0; i < Math.min(n, favs.size()); i++) out.add(favs.get((start + i) % favs.size()));
        return out;
    }

    /**
     * Asks the phone which of (up to 40 of) the favorites are live, with plain lookups only (favonly=1: no page load on the
     * phone), and puts the live ones at the top of "All" with their ★. At most once a minute; a window of 40 rotates
     * through all favorites. An older phone ignores favonly and answers its Following list, which merges the same way.
     */
    private void loadFavoriteLives() {
        List<String> favs = prefs.favorites();
        long now = SystemClock.elapsedRealtime();
        if (favs.isEmpty() || favLivesBusy || now - favLivesAt < 60_000 || browse == null) return;
        favLivesAt = now;
        favLivesBusy = true;
        final List<String> win = favWindow(favs, favCursor, 40);
        favCursor = (favCursor + win.size()) % Math.max(1, favs.size());
        final int gen = browseGen;
        // Round 14 F5: its own short thread (not the shared 2-worker pool, where a 40 s check held up Browse pages), with
        // a handle that onStop cancels; n=40 (the phone answered only 8 before, and every other live favorite was dropped).
        new Thread(() -> {
            List<Room> got = null;
            final String[] fm = new String[10];
            try { got = link.rooms("/following?favonly=1&n=40&fav=" + Uri.encode(TextUtils.join(",", win)), 40000, fm, favCall); }
            catch (Exception e) { Diag.log("favorites live: " + e.getMessage()); }
            final List<Room> g = got;
            main.post(() -> {
                favLivesBusy = false;
                if (g == null || destroyed || browse == null || !browseOpen || profileOpen()) return;
                List<String> checked = favChecked(win, fm[9]);
                browse.mergeFavorites(g, checked, SystemClock.elapsedRealtime());
                int live = 0;
                for (Room r : g) {
                    if (!r.isLive()) continue;
                    live++;
                    // Round 13: a live favorite teaches the backup (credit once, and what it streams about; once per run per favorite).
                    if (!r.user.isEmpty() && favWordsLearned.add(r.user.toLowerCase(Locale.ROOT))) { taste().favorite(r.user, r.title + " " + r.nick); tasteDirty = true; }
                }
                Diag.log("favorites live: " + live + " of " + win.size() + " asked, " + checked.size() + " answered" + (gen != browseGen ? " (grid reloaded meanwhile)" : ""));
            });
        }, "fav-live").start();
    }

    /**
     * Round 14 F5: the favorites whose "not live" may be believed: those the phone says it got an answer for ({@code said},
     * comma-separated, lower case), or the whole window from an older phone that does not say (null). A lookup that failed
     * or ran out of time leaves its ★ card alone. Pure, unit-tested.
     */
    static List<String> favChecked(List<String> win, String said) {
        List<String> out = new ArrayList<>();
        if (said == null) { for (String u : win) out.add(u.toLowerCase(Locale.ROOT)); return out; }
        java.util.Set<String> ok = new java.util.HashSet<>();
        for (String x : said.split(",")) if (!x.isEmpty()) ok.add(x.toLowerCase(Locale.ROOT));
        for (String u : win) { String l = u.toLowerCase(Locale.ROOT); if (ok.contains(l)) out.add(l); }
        return out;
    }

    /** Where a topic's lives came from, said plainly (the phone sends "search", "live" or "live-nomatch"). */
    static String viaNote(String via, String label) {
        switch (via == null ? "" : via) {
            case "live": return "TikTok search found none, so these are lives from the LIVE feed whose title, name or tags match " + label + ".";
            case "live-nomatch": return "No live matched " + label + " right now, so these are the newest lives from the LIVE feed.";
            default: return "";
        }
    }

    /** The phone's own words, or what to do when the phone's TikLive is older than the tablet's. */
    private static String phoneSays(String why) {
        if (why != null && why.startsWith("unknown")) return "The phone's TikLive is older than this one: press Update in ⚙ (it updates the phone too).";
        return "The phone says: " + why;
    }

    /** The "＋" chip: type the words of a new topic (kept in the app, at most four). */
    private void askTopic() {
        if (prefs.customTopics().size() >= Topics.MAX_CUSTOM) { toast("Four topics of your own are saved: hold one to remove it first."); return; }
        EditText in = new EditText(this);
        in.setSingleLine(true);
        in.setHint("Words, e.g. yoga");
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("New topic")
                .setView(in)
                .setPositiveButton("Add", (d, w) -> {
                    String id = prefs.addCustomTopic(in.getText().toString());
                    if (id == null) { toast("Use letters or numbers (up to 30)."); return; }
                    teachSearch(in.getText().toString(), "topic");     // Round 16 (F10)
                    browse.buildChips();
                    prefs.setBrowseTopic(id);
                    browse.clear();                    // the last topic's covers must not stay under the new name
                    browse.rebuild();
                    browseTopicChanged();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void removeTopic(String id) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Remove the topic “" + Topics.label(id) + "”?")
                .setPositiveButton("Remove", (d, w) -> {
                    boolean current = id.equals(prefs.browseTopic());
                    prefs.removeCustomTopic(id);
                    browse.buildChips();
                    browse.rebuild();
                    if (current) { browse.clear(); browseTopicChanged(); }
                })
                .setNegativeButton("Cancel", null).show();
    }

    /** Another Browse topic was chosen: forget the load in flight and ask for the new topic's first page. */
    private void browseTopicChanged() {
        browseGen++;
        PhoneLink.cancel(browseCall);          // the old topic's request stops at once instead of holding a worker
        browseLoading = false;
        browseFetched = 0;
        dryEnd = false;                        // round 22 (F2)
        emptyLooks = 0;
        main.removeCallbacks(lookAgain);
        loadBrowse(true);
    }

    /** A card was tapped: the grid, in the order shown, becomes the swipe list and the card plays. */
    private void browsePick(List<Room> shown, int index) {
        if (index < 0 || index >= shown.size()) return;
        listGen++;
        kind = "browse";
        query = "";
        list.clear();
        keys.clear();
        for (Room r : shown) if (keys.add(keyOf(r))) list.add(r);
        pos = Math.max(0, Math.min(index, list.size() - 1));
        // Round 14 F23: from Browse "All" swiping goes on past the grid's last card: more lives come from what the phone
        // holds (RAM only: no page load, nothing taken from chat). A topic's grid is still the whole list (it wraps).
        boolean endless = Topics.ALL.equals(prefs.browseTopic());
        pickTopic = prefs.browseTopic();           // round 14 F27
        pickWomen = !womenArg().isEmpty();         // round 23: the phone's list to go on with is the women's
        noteOpen(shown, index);                    // round 15: the cards Tj passed over, and the one he chose
        // Second review T2/T3: only the card Tj chose counts as a choice (strong "no" when left fast), and it counts for
        // the source comparison only when the comparison saw it (All + For you, not pinned), like noteOpen's looks.
        Room tap = shown.get(index);
        tappedKey = keyOf(tap);
        tappedSrc = Topics.ALL.equals(prefs.browseTopic()) && prefs.browseOrder() == Prefs.ORDER_FORYOU && !browse.pinned(tap);
        endOfList = !endless;
        swipeFrom = browseFetched;
        fetched = list.size();
        prefetchDry = false;
        loadingMore = false;
        pendingStep = false;
        fromShare = false;
        autoSkips = 0;
        Room r = list.get(pos);
        closeBrowse(false);
        playRoom(r);
        overlay.setVisibility(View.VISIBLE);
    }

    // ---------------------------------------------------------------- marks (female / male)

    /** Long-press on the video or on a card: mark the creator, or save them. */
    private void markMenu(Room r) {
        if (r == null || r.user.isEmpty()) return;
        final String u = r.user.toLowerCase(Locale.ROOT);
        final boolean fav = prefs.isFavorite(u);
        String[] items = {"♀  Mark as female", "♂  Mark as male (hide from the feed and search)", "Clear the mark",
                fav ? "Remove from favorites" : "Save to favorites", "Open in the TikTok app on the phone (to chat there)",
                "Profile, videos and photos",
                // Round 14 F28: hide this creator and show fewer lives like this one (a favorite must be removed first).
                fav ? "⊘ Not interested (remove from favorites first)" : "⊘ Not interested (hide this creator, show fewer like it)"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("@" + r.user)
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0: prefs.mark(u, Prefs.FEMALE); break;
                        case 1: prefs.mark(u, Prefs.MALE); break;
                        case 2: prefs.mark(u, Prefs.NONE); break;
                        case 4: openOnPhone(r.user); return;
                        case 5: openProfile(r.user); return;
                        case 6: {
                            if (fav) { toast("Remove @" + r.user + " from favorites first."); return; }
                            prefs.hideCreator(u);
                            noteAction("no", u);                       // round 15
                            taste().dislike(u, r.title + " " + r.nick);
                            tasteDirty = true;
                            saveTaste();
                            Diag.log("not interested: @" + u + " (" + prefs.hiddenCount() + " hidden, " + taste().dislikedCount() + " words less)");
                            toast("Hidden. TikLive will show fewer like it.");
                            if (browse != null) browse.rebuild();
                            if (!browseOpen && r == room) { markDead(r.key(), 3_600_000L); userStep(1); }
                            return;
                        }
                        default: if (fav) prefs.removeFavorite(u); else prefs.addFavorite(u); favoriteChanged(r.user, !fav);
                    }
                    if (browse != null) browse.rebuild();
                    showInfo();
                    if (w == 1 && !browseOpen && r == room && !prefs.showMarkedMale()) {
                        markDead(r.key(), 3_600_000L);   // not again soon, even in this list
                        userStep(1);
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    /** Asks the phone to open this creator's live in the TikTok app there (it leaves a notification as well). */
    private void openOnPhone(String user) {
        toast("Asking the phone…");
        new Thread(() -> {
            String r;
            try {
                JSONObject o = link.get("/openapp?u=" + Uri.encode(user), 8000);
                r = o.optBoolean("ok") ? o.optString("note", "Sent to the phone.") : phoneSays(o.optString("error"));
            } catch (Exception e) { r = "Can't reach the phone (" + e.getMessage() + ")."; }
            final String msg = r;
            main.post(() -> toast(msg));
        }, "open-app").start();
    }

    private CheckBox check(String label, boolean on, java.util.function.Consumer<Boolean> set) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(Color.WHITE);
        cb.setChecked(on);
        cb.setOnCheckedChangeListener((b, v) -> set.accept(v));
        return cb;
    }

    // ---------------------------------------------------------------- chat (read on the phone, shown here)

    /** Stops reading chat and clears the column (a different live, the grid, or the app left the screen). */
    private void stopChat() {
        chatGen++;
        chatUser = "";
        chatHidden = false;
        chatShown.clear();
        if (chatRows != null) { showChatLines(); setChatState(""); chatBox.setVisibility(View.GONE); }
    }

    /** Hold on the chat: hide it for this live; the phone is asked nothing more until it is shown again. */
    private void hideChat() {
        if (room == null) return;
        chatGen++;                                    // the reader stops at its next turn
        chatHidden = true;
        chatShown.clear();
        showChatLines();
        setChatState("💬 Chat hidden · tap to show");
        chatBox.setVisibility(View.VISIBLE);
    }

    private void showChatAgain() {
        chatHidden = false;
        chatUser = "";
        startChat();
    }

    /** A column as tall as its rows, but never taller than {@code maxH}; rows past that are clipped at the top. */
    static final class CappedColumn extends LinearLayout {
        int maxH;
        CappedColumn(android.content.Context c) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.BOTTOM);
        }
        @Override protected void onMeasure(int w, int h) {
            // Every row at its full height (an AT_MOST height would squeeze the newest, last rows to nothing) ...
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            // ... then the column is cut to maxH; with bottom gravity the oldest rows end above its top edge.
            if (maxH > 0 && getMeasuredHeight() > maxH) setMeasuredDimension(getMeasuredWidth(), maxH);
        }
    }

    private static final int[] NICK_COLORS = {0xFFFFD54F, 0xFF80DEEA, 0xFFF48FB1, 0xFFA5D6A7, 0xFFCE93D8, 0xFFFFAB91};
    static final int CHAT_MAX_CHARS = 70;      // about two lines of the 230 dp column: one long message can't fill it

    /** One chat line: the name in its own colour (the same name keeps its colour), then the text, cut to about 2 lines. */
    static CharSequence chatLine(String nick, String text) {
        String t = text.length() > CHAT_MAX_CHARS ? text.substring(0, CHAT_MAX_CHARS - 1) + "…" : text;
        if (nick.isEmpty()) return t;
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        b.append(nick);
        b.setSpan(new android.text.style.ForegroundColorSpan(NICK_COLORS[(nick.hashCode() & 0x7fffffff) % NICK_COLORS.length]),
                0, nick.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, nick.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.append("  ").append(t);
        return b;
    }

    /** What the state line says for the phone's chat state. */
    /**
     * Battery audit 2026-12-21 (B10d): the chat's one-line state is written only when it changed (the poll writes it every second on a busy chat; the same
     * text again redoes the layout and the redraw of a line over the video for nothing).
     */
    private void setChatState(String text) {
        CharSequence cur = chatState.getText();
        if (cur != null && text != null && text.contentEquals(cur)) return;
        chatState.setText(text);
    }

    static String chatStateText(String state, int lines) { return chatStateText(state, lines, ""); }

    /** {@code phoneWords}: the phone's own reason, for the "phone" state (it answered, but said no). */
    static String chatStateText(String state, int lines, String phoneWords) {
        switch (state) {
            case "loading": return "Chat: the phone is opening the live…";
            case "waiting": return lines > 0 ? "Chat · tap for more" : "Chat: connecting… no messages yet";
            case "none": return lines > 0 ? "Chat · tap for more" : "Chat: no messages found on the phone's page yet";
            case "busy": return "Chat: the phone's page is busy finding lives";
            case "signin": return "Chat: paused while you sign in on the phone";
            case "check": return "Chat: TikTok wants a check first";
            case "error": return "Chat: the phone's page failed to load";
            case "phone": return "Chat: the phone says " + (phoneWords == null || phoneWords.isEmpty() ? "no" : phoneWords);
            case "nouser": return "Chat: not available for this live";
            case "link": return "Chat: can't reach the phone";
            default: return lines > 0 ? "Chat · tap for more" : "Chat: waiting…";
        }
    }

    /** The newest messages (8, or 15 after a tap) in the bottom rows; the rest of the rows are hidden. */
    private void showChatLines() {
        int keep = chatBig ? CHAT_LINES_BIG : CHAT_LINES;
        int n = Math.min(keep, chatShown.size());
        int first = chatRowViews.size() - n;          // rows first..end show the newest n messages
        int skip = chatShown.size() - n, i = 0;
        for (int r = 0; r < first; r++) { chatRowViews.get(r).setText(""); chatRowViews.get(r).setVisibility(View.GONE); }
        int r = first;
        for (CharSequence l : chatShown) {
            if (i++ < skip) continue;
            TextView row = chatRowViews.get(r++);
            row.setText(l);
            row.setVisibility(View.VISIBLE);
        }
        chatRows.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
    }

    /**
     * Reads the chat of the live that plays: the phone opens the creator's live page and sends the lines it shows.
     * Started once the creator is known (after a lookup), and only after 2.5 s on the live, so a quick swipe past a
     * live costs the phone no page load. The phone waits up to 10 s for new lines; when the chat is missing or the
     * phone is busy the tablet asks less often. A new epoch from the phone (its page reloaded) restarts the count.
     */
    private void startChat() {
        if (prefs.showChat() && room != null && room.user.isEmpty() && !browseOpen && started && !destroyed) {
            // No creator name for this live (TikTok gave only a room number): say so instead of showing nothing.
            stopChat();
            setChatState(chatStateText("nouser", 0));
            chatBox.setVisibility(View.VISIBLE);
            return;
        }
        if (!prefs.showChat() || room == null || room.user.isEmpty() || browseOpen || !started || destroyed) { stopChat(); return; }
        if (room.user.equalsIgnoreCase(chatUser)) return;     // already reading this creator (a reconnect of the stream)
        if (chatHidden) return;                               // hidden by a hold on this live: stays hidden
        stopChat();
        final int gen = chatGen;
        final String user = room.user;
        chatUser = user;
        lastChatUser = user;              // saved in onStop (T15): a write of the whole settings file per live was too often
        chatBox.setVisibility(View.VISIBLE);
        setChatState(chatStateText("loading", 0));
        new Thread(() -> {
            try { Thread.sleep(2500); } catch (InterruptedException e) { return; }
            int since = 0;
            String epoch = "";
            int quiet = 0;
            int linkFails = 0;                        // asks in a row that could not reach the phone
            while (gen == chatGen && started && !destroyed) {
                long wait;
                final long askAt = SystemClock.elapsedRealtime();
                try {
                    // ep: the numbers "since" belongs to; a phone whose numbers started over sends its history again.
                    JSONObject o = new JSONObject(link.getText("/chat?u=" + Uri.encode(user) + "&since=" + since
                            + (epoch.isEmpty() ? "" : "&ep=" + Uri.encode(epoch)), 20000, chatCall));
                    if (gen != chatGen) return;
                    linkFails = 0;
                    String state = o.optString("state", "");
                    String phoneWords = "";
                    if (!o.optBoolean("ok")) { state = "phone"; phoneWords = o.optString("error", ""); }
                    String ep = o.optString("epoch", "");
                    final boolean reset = o.has("epoch") && !ep.equals(epoch);
                    if (reset) { epoch = ep; since = 0; }
                    since = Math.max(since, o.optInt("seq", since));
                    final List<CharSequence> add = new ArrayList<>();
                    org.json.JSONArray a = o.optJSONArray("lines");
                    // Only the newest lines are ever shown (15 at most): older ones in a big batch are not styled at all.
                    if (a != null) for (int i = Math.max(0, a.length() - CHAT_LINES_BIG); i < a.length(); i++) {
                        JSONObject l = a.getJSONObject(i);
                        String t = l.optString("t", "").trim();
                        if (!t.isEmpty()) add.add(chatLine(l.optString("n", "").trim(), t));
                    }
                    final String st = state, pw = phoneWords;
                    main.post(() -> {
                        if (gen != chatGen) return;
                        if (reset) chatShown.clear();           // the phone's numbers started over: its lines are a new list
                        for (CharSequence l : add) { chatShown.addLast(l); while (chatShown.size() > CHAT_LINES_BIG) chatShown.removeFirst(); }
                        if (!add.isEmpty() || reset) showChatLines();
                        setChatState(chatStateText(st, chatShown.size(), pw));
                    });
                    if (add.isEmpty()) quiet++; else quiet = 0;
                    wait = chatWait(o.optBoolean("ok"), state, o.optBoolean("open", true), quiet,
                            SystemClock.elapsedRealtime() - askAt);
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    if (gen != chatGen) return;
                    main.post(() -> { if (gen == chatGen) setChatState(chatStateText("link", chatShown.size())); });
                    wait = chatLinkWait(++linkFails);
                }
                if (wait > 0) try { Thread.sleep(wait); } catch (InterruptedException ie) { return; }
            }
        }, "chat").start();
    }

    /** The least time from the start of one /chat ask to the next (round 11): at most one ask a second on a busy chat. */
    static final long CHAT_MIN_GAP_MS = 1000;

    /**
     * How long the chat reader rests before its next /chat ask (round 11; pure, unit-tested). The phone holds an ask for
     * up to 10 s while nothing is new, but answers at once when one new line is there, so on a busy chat the asks used
     * to follow each other as fast as the lines came, each one a request, a turn of the phone's wake lock and a redraw
     * here. Now they are at least {@link #CHAT_MIN_GAP_MS} apart, counted from the start of the last ask, so a quiet
     * chat (already held by the phone) waits nothing more, and a busy one shows its new lines once a second, in a batch.
     * {@code ok}: the phone said yes; {@code open}: its page is on this live; {@code quiet}: answers in a row with no new
     * line; {@code askMs}: how long the last ask took. The waits per state are the ones from before round 11, except
     * that a "no" from the phone now always waits 8 s (it could drop to 3 s after three of them).
     */
    static long chatWait(boolean ok, String state, boolean open, int quiet, long askMs) {
        long wait;
        if (!ok) wait = 8000;                                             // the phone said no (locked, too old): later
        else if ("none".equals(state)) wait = 15000;                      // no chat box on this page: rarely ask again
        else if ("error".equals(state)) wait = 10000;
        else if ("busy".equals(state) || "signin".equals(state)) wait = 10000;
        else if (!open) wait = 4000;                                      // the phone's page is busy with a list
        else if (quiet >= 3) wait = Math.min(8000, 1000L * quiet);        // a quiet chat: the phone already waited 10 s
        else wait = 0;
        return Math.max(wait, CHAT_MIN_GAP_MS - Math.max(0, askMs));
    }

    /**
     * After {@code fails} asks in a row that could not reach the phone: 6 s, 12 s, then 20 s (round 11; it was 6 s every
     * time, and each try asks every route to the phone again). Pure, unit-tested.
     */
    static long chatLinkWait(int fails) {
        return Math.min(20_000L, 6000L << Math.max(0, Math.min(fails - 1, 2)));
    }

    // ---------------------------------------------------------------- round 12 F29: "For you" learns watch time

    private Taste tasteObj;
    private boolean tasteDirty;
    private long watchSince;                    // elapsedRealtime when the counted live started playing (0: not playing)
    private Room watchRoom;                     // the live being counted (room may already be the next one)
    private long watchLiveSecs;                 // seconds on watchRoom so far (its words are learned after 20 s)
    private long tasteSavedAt;

    /** Read from the settings once, on first use. */
    Taste taste() {
        if (tasteObj == null) { tasteObj = Taste.parse(prefs.taste()); tasteObj.parseNo(prefs.tasteNo()); }
        return tasteObj;
    }

    private void watchStart(Room r) {
        if (r == null || r.user.isEmpty()) return;
        if (watchRoom == null || !keyOf(watchRoom).equals(keyOf(r))) {
            watchStop();
            playEnded();                           // round 15: the last live's outcome, once
            watchRoom = r;
            watchLiveSecs = 0;
            watchGood = false;
            watchNo = false;
            watchFav = false;
            watchCounted = false;
            watchCountedGood = false;
            watchStalls = 0;
            watchKind = kind;
            // Second review T2/T3: was this the card tapped in the grid (not a live swiped to after it)? Once per tap.
            watchChosen = "browse".equals(kind) && tappedKey != null && tappedKey.equals(keyOf(r));
            watchSrcCount = watchChosen && tappedSrc;
            if (watchChosen) tappedKey = null;
            watchHour = hourNow();
            watchPos = pos;
            // Round 15 audit: the source the grid showed it as (its ✦/◈/✧ mark), not only what the phone said on it.
            watchSrc = "browse".equals(kind) && browse != null ? browse.srcFor(r) : Events.srcOf(r.pick, r.follow);
            // Round 14 F8: the last creator's 10 s ping goes (it fired 1 s into the next live and opened its page on the phone);
            // onIsPlayingChanged posts a fresh one for this live.
            main.removeCallbacks(watchPing);
        }
        if (watchSince == 0) watchSince = SystemClock.elapsedRealtime();
    }

    /** Adds the seconds since the live started playing (main thread; nothing is written here unless 5 minutes passed). */
    private void watchStop() {
        if (watchSince == 0 || watchRoom == null) return;
        long now = SystemClock.elapsedRealtime();
        long secs = (now - watchSince) / 1000;
        watchSince = 0;
        if (secs <= 0) return;
        long before = watchLiveSecs;
        watchLiveSecs += secs;
        String text = watchRoom.title + " " + watchRoom.nick;
        boolean known = taste().seconds(watchRoom.user) > 0;
        // Round 14 F26: a live skipped in under 5 s teaches nothing (a skip is not interest), unless TikLive knows the
        // creator already; once past 5 s the whole time counts.
        long credit = watchCredit(known, before, watchLiveSecs);
        if (credit > 0) {
            taste().add(watchRoom.user, credit, watchLiveSecs, text);
            // A creator TikLive knows, watched 5-20 s: this live's words are learned too (after 20 s add() does that).
            if (known && watchLiveSecs >= 5 && watchLiveSecs < Taste.WORDS_AFTER_S) taste().learnWords(watchRoom.user, text);
            tasteDirty = true;
        }
        // Round 14 F27: a live from a topic's grid watched 20 s counts for that topic chip (3 taps' worth), once.
        if ("browse".equals(kind) && !pickTopic.isEmpty() && !Topics.ALL.equals(pickTopic) && before < 20 && watchLiveSecs >= 20) {
            prefs.setTopicUse(BrowseView.bumpUse(prefs.topicUse(), pickTopic, 3));
        }
        if (credit <= 0) return;
        if (now - tasteSavedAt > 5 * 60_000L) saveTaste();
    }

    // ---------------------------------------------------------------- round 15: what Tj does with each source's lives

    private Events.Sources srcStats;
    private boolean srcDirty, watchGood, modelDirty;
    // Round 15 audit: ⊘ and ★ on the live that plays, its outcome already counted (left for Browse or Home, then maybe
    // back), stalls while it played, and where it was and what it was shown as when it started.
    private boolean watchNo, watchFav, watchCounted, watchCountedGood;
    private int watchStalls, watchPos = -1, watchSrc = -1;
    private Model modelObj;
    private int watchHour = -1;

    /** Round 15: the learned model (read once; a new one starts from Tj's stated interests and what Taste knew). */
    Model model() {
        if (modelObj == null) {
            String raw = prefs.model();
            modelObj = Model.parse(raw, prefs.modelNamed());
            if (raw.isEmpty()) { modelObj.seedFrom(taste()); modelDirty = true; }
            modelObj.decay(today());
        }
        return modelObj;
    }

    static long today() { return Model.today(); }

    static int hourNow() { return Model.hourNow(); }

    /** One example for the model, from a live as the grid showed it. */
    private int modelVersion, modelSentVersion = -1;
    private long tasteSentAt = -10 * 60_000L;
    private volatile boolean phoneRanks, tasteSending, tasteAgain;
    private volatile boolean tasteUnsupported, tasteAccepted, marksUnsupported;
    private int tasteFails;
    private long tasteHealedAt = -20 * 60_000L;
    private boolean olderPhoneSaid;

    /** Round 16 (F2): clear the "older phone" latches now? (pure, unit-tested) */
    static boolean tasteHealNow(boolean anyLatched, int phoneHealth, long now, long lastHeal) {
        return anyLatched && phoneHealth >= 0 && now - lastHeal >= 10 * 60_000L;
    }

    /** Round 16 (F2, R1-04): the phone's TikLive is older than this tablet's (pure, unit-tested). */
    static boolean phoneOlder(int phoneCode, int myCode) { return phoneCode > 0 && myCode > 0 && phoneCode < myCode; }

    /**
     * Round 15 (N1): the model goes to the phone (POST /taste) when it changed, at most every 2 minutes; the phone then
     * ranks "For you" over every live it holds (sort=3). An older phone answers "unknown": its "For you" stays as it was.
     */
    private void sendTaste() {
        if (tasteAccepted) sendMarks();             // Round 16 (F13): marks changed since (only sent when they did)
        long now = SystemClock.elapsedRealtime();
        if (tasteUnsupported || tasteSending || (modelSentVersion == modelVersion && phoneRanks) || now - tasteSentAt < 2 * 60_000L) return;
        tasteSending = true;
        tasteSentAt = now;
        final int v = modelVersion;
        final String body = model().save();
        new Thread(() -> {                         // its own thread: the shared workers may be busy waiting on Browse
            boolean ok = false;
            String why = "";
            try {
                JSONObject o = new JSONObject(link.postText("/taste", body, 8000));
                ok = o.optBoolean("ok");
                if (!ok) why = o.optString("error");
            } catch (Exception e) { why = String.valueOf(e.getMessage()); }
            final boolean good = ok;
            final String w = why;
            main.post(() -> {
                tasteSending = false;
                if (tasteAgain) { tasteAgain = false; tasteSentAt = -10 * 60_000L; main.post(this::sendTaste); }
                if (good) { tasteFails = 0; tasteAccepted = true; modelSentVersion = v; if (!phoneRanks) Diag.log("taste sent to the phone: " + body.length() + " bytes, the phone ranks For you"); phoneRanks = true; sendMarks(); }
                // An older phone answers "unknown", or (not reading the body) drops the connection: not again this run
                // (round 15 audit: it was sent again every 2 minutes).
                // Second review T5: a phone that took /taste this run is not older: a passing failure (Wi-Fi, a restart)
                // is tried again in 2 minutes, it does not turn the phone's ranking off for the run.
                else if (w.startsWith("unknown") || (!tasteAccepted && ++tasteFails >= 2)) {
                    phoneRanks = false; modelSentVersion = v; tasteUnsupported = true;
                    Diag.log("taste: the phone does not take TikLive's model (" + phoneSays(w) + ")"
                            + (w.startsWith("unknown") ? ": the phone's TikLive is older, press Update in ⚙" : "")
                            + "; For you stays in TikTok's order there");
                }
            });
        }, "taste").start();
    }

    /**
     * Round 16 (F13, W5/W6): Tj's ♀/♂ marks go to the phone (POST /marks) after the model, when they changed, so its For you
     * and catalog rank with them. Separate from /taste so an older phone never reads them as model lines; it answers
     * "unknown" and is not asked again until it reports its health (F2).
     */
    private void sendMarks() {
        if (marksUnsupported || marksSending) return;
        final String body = prefs.marksBody(150, 5_800);
        if (body.equals(marksSent)) return;
        marksSending = true;
        new Thread(() -> {
            String why = "";
            boolean ok = false;
            try {
                JSONObject o = new JSONObject(link.postText("/marks", body, 8000));
                ok = o.optBoolean("ok");
                if (!ok) why = o.optString("error");
            } catch (Exception e) { why = String.valueOf(e.getMessage()); }
            final boolean good = ok;
            final String w = why;
            main.post(() -> {
                marksSending = false;
                if (good) { marksSent = body; Diag.log("marks sent to the phone: " + body.length() + " bytes"); }
                else if (w.startsWith("unknown")) { marksUnsupported = true; Diag.log("marks: the phone's TikLive is older (" + phoneSays(w) + ")"); }
            });
        }, "marks").start();
    }
    private volatile boolean marksSending;
    private String marksSent = "";

    private void teach(Room r, boolean good, double weight) { teach(r, good, weight, hourNow(), srcOf(r)); }

    /** {@code hour}: when it was watched (the live's start for an outcome, now for ⊘ and ★); {@code src}: shown as. */
    private void teach(Room r, boolean good, double weight, int hour, int src) {
        if (r == null || r.user.isEmpty()) return;
        java.util.List<String> f = Model.features(r, prefs.markOf(r.user), hour, src);
        model().learn(f, good, weight);
        modelVersion++;
        if (good) model().recentGood(f, SystemClock.elapsedRealtime());
        modelDirty = true;
    }
    private String watchKind = "";
    private String tappedKey;
    private boolean tappedSrc, watchChosen, watchSrcCount;

    Events.Sources srcStats() {
        if (srcStats == null) srcStats = Events.Sources.parse(prefs.srcStats(), System.currentTimeMillis());
        return srcStats;
    }

    /** The source a live is shown as in the grid (its held pick), else what the phone said on it. */
    private int srcOf(Room r) { return browse != null ? browse.srcFor(r) : Events.srcOf(r.pick, r.follow); }

    /**
     * A card was tapped in Browse: the cards before it (at most 30) were seen and passed over (skip-above).
     * Round 15 audit: pinned cards (★, ◉ in For you) are not judged by being passed; each card counts as looked at once per
     * list, and only in "All" with "For you" (the comparison of sources); the model learns "the tapped one beats the one
     * passed over" (a pair: features both share, such as a topic's own word, do not move), each pair once per list.
     */
    private void noteOpen(List<Room> shown, int index) {
        if (browse == null || index < 0 || index >= shown.size()) return;
        Room tapped = shown.get(index);
        boolean forYou = Topics.ALL.equals(prefs.browseTopic()) && prefs.browseOrder() == Prefs.ORDER_FORYOU;
        Events.Sources st = srcStats();
        int hour = hourNow();
        List<String> tf = Model.features(tapped, prefs.markOf(tapped.user), hour, srcOf(tapped));
        int taught = 0;
        for (int i = index - 1; i >= Math.max(0, index - 30); i--) {
            Room x = shown.get(i);
            if (browse.pinned(x)) continue;
            String k = keyOf(x);
            if (forYou && browse.firstLook(k)) { st.look(srcOf(x)); srcDirty = true; }
            if (taught < 12 && i >= index - 12 && browse.firstPair(k)) {
                model().learnPair(tf, Model.features(x, prefs.markOf(x.user), hour, srcOf(x)), 0.2);
                modelVersion++;
                modelDirty = true;
                taught++;
            }
        }
        if (forYou) browse.firstLook(keyOf(tapped));        // played() counts its look
        // Round 16 (F3): the card just chosen is never taught later as the "worse" card of a tap further down.
        browse.firstPair(keyOf(tapped));
        Events.write(getFilesDir(), Events.line(System.currentTimeMillis(), "open", tapped.user, srcOf(tapped), index, tapped.viewers, 0,
                prefs.browseTopic() + "/" + prefs.browseOrder()));
    }

    /**
     * The live that played last was left (another one plays, Tj went back to Browse or Home, TikLive closes): its outcome.
     * Round 15 audit: counted when it is left (not only when the next live starts), once; if Tj comes back to it and it
     * becomes good, the good is added once. ⊘ on it is its outcome already (no good watch after it).
     */
    private void playEnded() {
        watchStop();
        Room r = watchRoom;
        if (r == null || watchLiveSecs <= 0) return;
        int src = watchSrc >= 0 ? watchSrc : Events.srcOf(r.pick, r.follow);
        boolean good = !watchNo && Events.good(watchLiveSecs, watchGood);
        boolean fromBrowse = watchChosen;          // second review T2: the tapped card only, not lives swiped to after it
        boolean countSrc = watchSrcCount;          // second review T3: plays counted where looks are counted
        int hour = watchHour >= 0 ? watchHour : hourNow();
        if (watchCounted) {
            if (!good || watchCountedGood) return;
            watchCountedGood = true;                         // back to it, and now a good watch: the good only
            if (countSrc) { srcStats().goodLater(src); srcDirty = true; }
            if (!watchFav) teach(r, true, 1, hour, src);
        } else {
            watchCounted = true;
            watchCountedGood = good;
            // Only lives that came from Browse count for the sources (a favorites list or a search says nothing about them).
            if (countSrc) { srcStats().played(src, good); srcDirty = true; }
            if (watchNo) { /* the ⊘ taught it already */ }
            else if (good) teach(r, true, watchFav ? 1 : watchGood ? 2 : 1, hour, src);      // a ★ taught +2 already
            else if (watchStalls == 0 && watchLiveSecs >= 2) {
                // Left soon: a clear no only for a card Tj chose in the grid (a live swiped past was served, not chosen);
                // a live that stalled says nothing about what it shows.
                teach(r, false, fromBrowse && watchLiveSecs < 8 ? 1 : 0.3, hour, src);
            }
        }
        Events.write(getFilesDir(), Events.line(System.currentTimeMillis(), "play", r.user, src, watchPos, r.viewers, watchLiveSecs,
                watchKind + (good ? " good" : "") + (watchNo ? " no" : "") + (r.tag.isEmpty() ? "" : " tag=" + r.tag)));
    }

    /** Round 15: a favorite or a chat during the live that plays makes its watch a good one; also written to the file. */
    private void noteAction(String ev, String user) {
        boolean playing = watchRoom != null && user != null && user.equalsIgnoreCase(watchRoom.user);
        // Round 15 audit: only ★ and chat make the watch good; ⊘ makes it a "no" (it used to set "good" too).
        if (playing && ("fav".equals(ev) || "chat".equals(ev))) watchGood = true;
        if (playing && "no".equals(ev)) { watchNo = true; watchGood = false; }
        if (playing && "fav".equals(ev)) watchFav = true;
        Room r = playing ? watchRoom : null;
        if (r == null && browse != null && user != null) for (Room x : browse.shownRooms()) if (user.equalsIgnoreCase(x.user)) { r = x; break; }
        if ("fav".equals(ev)) teach(r, true, 2);
        else if ("no".equals(ev)) teach(r, false, 3);
        Events.write(getFilesDir(), Events.line(System.currentTimeMillis(), ev, user, -1, -1, -1, 0, ""));
    }

    /** Round 14 F26: the seconds credited now: none while an unknown creator's live is under 5 s, then all of them. Pure. */
    static long watchCredit(boolean known, long before, long after) {
        if (after <= before) return 0;
        if (known) return after - before;
        if (after < 5) return 0;
        return before < 5 ? after : after - before;
    }

    private void saveTaste() {
        watchStop();
        if (srcDirty && srcStats != null) { srcDirty = false; prefs.setSrcStats(srcStats.save()); }
        if (modelDirty && modelObj != null) { modelDirty = false; modelObj.decay(today()); prefs.setModel(modelObj.save(Model.DIM), modelObj.saveNamed()); }
        if (!tasteDirty || tasteObj == null) return;
        tasteDirty = false;
        tasteSavedAt = SystemClock.elapsedRealtime();
        prefs.setTaste(tasteObj.save());
        prefs.setTasteNo(tasteObj.saveNo());       // round 14 F28
    }

    /** The creator whose chat was read last (round 11, T15): saved to the settings once, when TikLive leaves the screen. */
    private String lastChatUser = "";

    private String chatDraft = "";             // a message that did not go out is kept for the next try
    private String chatDraftUser = "";         // round 12 F24: whose live that draft was for (another creator starts empty)
    /** A message is on its way (the phone may take up to a minute): 💬 waits for its answer (review M2). Main thread. */
    private boolean chatSending;

    /** The 💬 button: type a message and send it through the phone's page. */
    private void askChat() {
        if (room == null || room.user.isEmpty()) { toast("Play a live first."); return; }
        if (chatSending) { toast("Still sending your last message (the phone waits up to a minute for TikTok)…"); return; }
        final String user = room.user;
        final String roomId = room.roomId;
        if (!user.equalsIgnoreCase(chatDraftUser)) chatDraft = "";      // round 12 F24: a draft belongs to its creator
        EditText in = new EditText(this);
        in.setSingleLine(true);
        in.setHint("Message");
        in.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(150)});    // TikTok's limit
        if (!chatDraft.isEmpty()) { in.setText(chatDraft); in.setSelection(chatDraft.length()); }
        final String base = "Sent by the phone's TikTok page: the phone must be signed in to TikTok and locked to this tablet.";
        AlertDialog cd = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Chat to @" + user)
                .setMessage(base)
                .setView(in)
                // Round 12 F24: when the tablet cannot send, the TikTok app on the phone can (opened on this live there).
                .setNeutralButton("On the phone", (d, w) -> openOnPhone(user))
                .setPositiveButton("Send", (d, w) -> {
                    final String text = in.getText().toString().trim();
                    if (text.isEmpty()) { chatDraft = ""; return; }
                    if (chatSending) { toast("Still sending your last message…"); return; }     // a second dialog
                    chatSending = true;
                    chatDraft = text;                  // kept until the phone says it was sent
                    chatDraftUser = user;
                    // This press's own id: the phone acts on it once, even if the request reaches it twice.
                    final String press = java.util.UUID.randomUUID().toString();
                    toast("Sending…");
                    new Thread(() -> {
                        String r = "The phone did not answer.", res = "";
                        boolean sent = false;
                        try {
                            // The room id lets the phone use TikTok's own chat request (round 10); one send per press.
                            JSONObject o = link.get("/say?u=" + Uri.encode(user) + "&text=" + Uri.encode(text)
                                    + (roomId.isEmpty() ? "" : "&r=" + Uri.encode(roomId)) + "&n=" + press, 60000);
                            res = o.optBoolean("ok") ? o.optString("result") : "";
                            sent = "sent".equals(res);
                            if (sent) main.post(() -> noteAction("chat", user));        // round 15: a chat makes the watch a good one
                            r = o.optBoolean("ok") ? (o.optString("note").isEmpty() ? "Sent." : o.optString("note")) : "The phone says: " + o.optString("error");
                        } catch (Exception e) {
                            r = "Can't reach the phone (" + e.getMessage() + ").";
                        } finally {
                            final String msg = r + (sent ? "" : " (Your message is kept: tap 💬 to try again.)");
                            final boolean ok = sent;
                            // Round 24: TikTok's check stands in the way: it opens here at once (Tj has just pressed Send).
                            final boolean check = "check".equals(res) || "check-after".equals(res), posted = "check-after".equals(res);
                            // Always: 💬 never stays waiting for an answer that will not come.
                            main.post(() -> {
                                chatSending = false;
                                if (ok && text.equals(chatDraft)) chatDraft = "";
                                toast(msg);
                                if (check) { checkChat = posted ? "" : user; checkPosted = posted; openCheck(); }
                            });
                        }
                    }, "chat-send").start();
                })
                .setNegativeButton("Cancel", null).create();
        cd.show();
        // Round 12 F24: what the phone says now (one small /ping, after the dialog is open: it never waits for it). A
        // failed ping adds nothing; Send always stays possible.
        bg.execute(() -> {
            String hint = "";
            try {
                JSONObject o = link.get("/ping", 2500);
                hint = chatHint(o.optBoolean("signedIn", true), o.optBoolean("locked", true), o.optBoolean("you", true), o.optBoolean("check"));
            } catch (Exception ignored) { }
            final String h = hint;
            if (!h.isEmpty()) main.post(() -> { if (cd.isShowing()) cd.setMessage(h); });
        });
    }

    /** Round 12 F24: why sending would fail now, with what to do ("" when nothing stands in the way). Pure. */
    static String chatHint(boolean signedIn, boolean locked, boolean lockedToYou, boolean check) {
        if (!signedIn) return "The phone is not signed in to TikTok. On the phone: TikLive › Sign in to TikTok. (Or tap On the phone.)";
        if (!locked) return "Sending needs the helper locked to this tablet: on the phone press “Lock the helper to my tablet”.";
        if (!lockedToYou) return "The phone is locked to another tablet: unlock it on the phone, then lock it to this one.";
        if (check) return "TikTok wants a check first. Press Send: the check opens here, and you send again when it is solved.";
        return "";
    }

    // ---------------------------------------------------------------- shares from the phone

    private void startShareWatch() {
        final int g = ++shareGen;       // an older watcher still waiting on the phone sees this change and stops
        new Thread(() -> {
            int since = Math.max(0, shareSeq);       // this watcher's place; the saved one moves only once a share played
            int fails = 0;
            while (started && g == shareGen) {
                try {
                    // Round 24: ck= the check the tablet knows of; the phone answers at once when that changes ("chk", 0 none).
                    JSONObject o = new JSONObject(link.getText("/wait?since=" + since + "&ck=" + checkKnown, 30000, shareCall));
                    if (g != shareGen) return;
                    if (!o.optBoolean("ok", true)) { Thread.sleep(5000); continue; }     // for example a locked phone: no spinning
                    int chk = o.optInt("chk", 0);
                    if (chk != checkKnown) { checkKnown = chk; main.post(this::showCheckBar); }
                    int seq = o.optInt("seq", 0);
                    int pv = o.optInt("pv", 0);              // the phone's version number
                    if (pv > myCode && pv > prefs.updatePrompted()) main.post(() -> offerUpdate(pv));
                    if (phoneOlder(pv, myCode) && !olderPhoneSaid) {     // Round 16 (F2, R1-04): once a run
                        olderPhoneSaid = true;
                        Diag.log("the phone runs TikLive " + pv + ", this tablet " + myCode + ": the phone is older");
                        main.post(() -> toast("The phone's TikLive is older than this tablet's: press Update in ⚙."));
                    }
                    boolean first = shareFirst;
                    shareFirst = false;
                    if (shareSeq < 0) { shareSeq = since = seq; prefs.setShareSeq(seq); continue; }   // never seen one: only learn where we are
                    if (seq < since) { shareSeq = since = seq; prefs.setShareSeq(seq); continue; }   // the phone restarted its count
                    if (seq > since) {
                        since = seq;
                        JSONObject ro = o.optJSONObject("room");
                        String target = o.optString("target", "");
                        int age = o.optInt("age", -1);
                        // Nothing to play (the phone restarted), or after the app was closed a share older than 10
                        // minutes: only remember that it was seen.
                        if ((ro == null && target.isEmpty()) || (first && (age < 0 || age > 600))) {
                            shareSeq = seq;
                            prefs.setShareSeq(seq);
                            continue;
                        }
                        Room r = ro != null ? Room.fromJson(ro) : new Room();
                        if (r.user.isEmpty() && target.startsWith("@")) r.user = target.substring(1);
                        if (r.roomId.isEmpty() && target.startsWith("#")) r.roomId = target.substring(1);
                        final int played = seq;
                        main.post(() -> {
                            // Saved only once it really plays: a share that arrives as the app leaves the screen is
                            // asked for again (and played, if still under 10 minutes old) when it comes back.
                            if (g != shareGen || !started || destroyed) return;
                            playShared(r);
                            shareSeq = Math.max(shareSeq, played);
                            prefs.setShareSeq(shareSeq);
                        });
                    }
                    fails = 0;
                } catch (Exception e) {
                    if (g != shareGen) return;
                    // The phone is away (or asleep with its link down): ask less and less often, up to every 30 s.
                    fails++;
                    try { Thread.sleep(Math.min(30_000L, 5000L << Math.min(fails - 1, 3))); } catch (InterruptedException ie) { return; }
                }
            }
        }, "share-watch").start();
    }

    // ---------------------------------------------------------------- round 24: TikTok's check, solved here by hand

    /** The number of the check on the phone's page (0 none), as its last /wait said; and the one Tj put off with Later. */
    private volatile int checkKnown;
    private int checkLater;
    private LinearLayout checkBar;               // the notice; made when it is first needed
    private CheckScreen checkScreen;             // the check itself, while it is open
    private String checkChat = "";               // the creator whose chat a message for waits behind the check ("" none)
    private boolean checkPosted;                 // the message was on its way when the check came

    /** Main thread: the notice over Browse, a live or a profile, only while the phone says that TikTok wants a check. */
    private void showCheckBar() {
        boolean on = started && !destroyed && CheckWire.notice(checkKnown, checkLater, checkScreen != null);
        if (!on) { if (checkBar != null) checkBar.setVisibility(View.GONE); return; }
        if (checkBar == null) {
            checkBar = new LinearLayout(this);
            checkBar.setGravity(Gravity.CENTER_VERTICAL);
            checkBar.setBackground(Ui.shape(Ui.dp(this, 16), 0xF0303030, 0xF0303030));
            checkBar.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
            checkBar.setClickable(true);
            TextView t = Ui.text(this, "TikTok wants a check", 15, Color.WHITE);
            checkBar.addView(t);
            Button go = Ui.button(this, "Solve it here", true), later = Ui.pill(this, "Later", true);
            go.setOnClickListener(v -> openCheck());
            later.setOnClickListener(v -> { checkLater = checkKnown; showCheckBar(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(Ui.dp(this, 10));
            checkBar.addView(go, lp);
            LinearLayout.LayoutParams lq = new LinearLayout.LayoutParams(lp);
            lq.setMarginStart(Ui.dp(this, 6));
            checkBar.addView(later, lq);
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            flp.topMargin = Ui.dp(this, 96);                     // under Browse's buttons and a live's title
            checkBar.setZ(Ui.dp(this, 20));                      // over a grid or a profile that is added later
            root.addView(checkBar, flp);
            Diag.log("the phone says that TikTok wants a check: shown here");
        }
        checkBar.setVisibility(View.VISIBLE);
    }

    /** Main thread: the check itself, over whatever is open; nothing under it is stopped. */
    private void openCheck() {
        if (checkScreen != null || !started || destroyed) return;
        checkScreen = new CheckScreen(this, new CheckScreen.Host() {
            @Override public PhoneLink.Stream open() throws Exception { return link.openCheck(); }
            @Override public void closed(boolean gone) { checkClosed(gone); }
        });
        checkScreen.setZ(Ui.dp(this, 30));
        root.addView(checkScreen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showCheckBar();
        checkScreen.start();
    }

    /** The check's screen closed: solved ({@code gone}), or put away with ✕ or Back (the notice stays then). */
    private void checkClosed(boolean gone) {
        final CheckScreen s = checkScreen;
        checkScreen = null;
        if (s != null) root.removeView(s);
        String chat = checkChat;
        checkChat = "";
        boolean posted = checkPosted;
        checkPosted = false;
        if (gone) checkKnown = 0;
        showCheckBar();
        if (!gone || !started || destroyed) return;
        if (!chat.isEmpty() && !browseOpen && !profileOpen() && room != null && chat.equalsIgnoreCase(room.user) && !chatDraft.isEmpty()) {
            toast("The check is gone. Press Send to send your message.");
            askChat();
            return;
        }
        toast(posted ? "The check is gone. Look at the chat first: TikTok may send your message by itself now." : "The check is gone. TikLive goes on.");
        if (!browseOpen || browse == null) return;
        if (browse.isEmpty() && !browseLoading) loadBrowse(true);
        else searchAgain();                          // the phone's background search, which the check had stopped
    }

    private void playShared(Room r) {
        if (!started) return;
        closeBrowse(false);                          // a share wins over the grid
        closeProfile(false);                         // and over a profile (round 10)
        Diag.log("share from phone: " + who(r));
        autoSkips = 0;
        pendingStep = false;
        String k = keyOf(r);
        if (kind.equals("feed") || kind.equals("search")) {
            // Put it next in the current list, so swiping goes on from there (or jump to it when it is already there).
            int at = -1;
            for (int i = 0; i < list.size(); i++) if (k.equals(keyOf(list.get(i)))) { at = i; break; }
            if (at >= 0) {
                list.set(at, r);
            } else {
                at = Math.max(0, pos + 1);
                list.add(at, r);
                keys.add(k);
            }
            pos = at;
            playRoom(r);
        } else {
            listGen++;
            kind = "shared";
            fromShare = true;
            list.clear();
            keys.clear();
            list.add(r);
            pos = 0;
            endOfList = true;
            playRoom(r);
        }
        overlay.setVisibility(View.VISIBLE);
    }

    // ---------------------------------------------------------------- search, favorites, settings

    private void askSearch() { askSearch(false); }

    /**
     * Round 12 F21: from the Browse grid the first choice is Accounts (find a viewer or creator, open their profile, their
     * pictures and videos, save them as a favorite); "Lives" searches lives. From the player it stays lives first.
     */
    private void askSearch(boolean fromGrid) {
        EditText e = new EditText(this);
        e.setHint(fromGrid ? "A name, a @name or words" : "Words, a topic or a @name");
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        int p = Ui.dp(this, 20);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(p, p / 2, p, 0);
        box.addView(e);
        java.util.function.Consumer<String> lives = q -> { if (q.trim().isEmpty()) toast("Type a name or words."); else doSearch(q); };
        java.util.function.Consumer<String> accounts = q -> { if (q.trim().isEmpty()) toast("Type a name or words."); else openAccounts(q); };
        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setView(box);
        if (fromGrid) {
            b.setTitle("Search").setPositiveButton("Accounts", (di, w) -> accounts.accept(e.getText().toString()))
                    .setNeutralButton("Lives", (di, w) -> lives.accept(e.getText().toString()));
        } else {
            b.setTitle("Search lives").setPositiveButton("Search", (di, w) -> lives.accept(e.getText().toString()))
                    .setNeutralButton("Accounts", (di, w) -> accounts.accept(e.getText().toString()));
        }
        AlertDialog d = b.setNegativeButton("Cancel", null).create();
        e.setOnEditorActionListener((v, a, ev) -> {
            (fromGrid ? accounts : lives).accept(e.getText().toString());
            d.dismiss();
            return true;
        });
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
    }

    private void doSearch(String q) {
        q = q.trim();
        if (q.isEmpty()) return;
        // Round 12 F21: from the grid, the grid steps aside first (nothing plays behind it, so the search would do nothing).
        if (browseOpen) closeBrowse(false);
        if (q.startsWith("@")) {
            String name = Prefs.cleanUser(q);
            if (name.isEmpty()) return;
            Room r = new Room();
            r.user = name;
            listGen++;
            pendingStep = false;
            kind = "shared";
            fromShare = false;
            autoSkips = 0;
            list.clear();
            keys.clear();
            list.add(r);
            pos = 0;
            endOfList = true;
            playRoom(r);
            return;
        }
        teachSearch(q, "search");
        loadList("search", q);
    }

    /**
     * Round 16 (F10, W3: "learned from ... searches"): up to 4 words of a typed search (or a topic of his own) become a weak
     * liked example for the model (weight 0.3: never an "example", weaker than a favorite) and go to the phone's search
     * words. Never from an @name, an empty query or an error. "Clear what TikLive learned" removes it.
     */
    private void teachSearch(String q, String from) {
        List<String> words = searchTeachWords(q);
        if (words.isEmpty()) return;
        model().teachWords(words, 0.3);
        modelVersion++;
        modelDirty = true;
        prefs.addSearchWords(words);
        Diag.log(from + " '" + (q.length() > 40 ? q.substring(0, 40) : q) + "' taught: " + String.join(", ", words));
        Events.write(getFilesDir(), Events.line(System.currentTimeMillis(), "search", "", -1, -1, -1, 0, String.join(" ", words)));
    }

    /** The words a search teaches: TikLive's own title words (the model's "w:" features), 20 letters at most, 4 at most. Pure. */
    static List<String> searchTeachWords(String q) {
        List<String> out = new ArrayList<>();
        if (q == null) return out;
        String t = q.trim();
        if (t.isEmpty() || t.startsWith("@")) return out;
        for (String w : Taste.words(t)) {
            if (w.length() > 20) continue;
            out.add(w);
            if (out.size() >= 4) break;
        }
        return out;
    }

    private void toggleFavorite() {
        if (room == null) return;
        // Round 12 F12: say why nothing happens (it used to return silently).
        if (room.user.isEmpty()) { toast("This live gave no creator name to save."); return; }
        String u = room.user.toLowerCase(Locale.ROOT);
        if (prefs.isFavorite(u)) {
            prefs.removeFavorite(u);
            toast("Removed @" + room.user + " from favorites");
            favoriteChanged(room.user, false);
        } else {
            prefs.addFavorite(u);
            toast("Saved @" + room.user);
            favoriteChanged(room.user, true);
        }
        showInfo();
        if (browse != null) browse.rebuild();        // round 12 F12: the ★ and the favorites-first order follow at once
    }

    private void showFavorites() {
        List<String> favs = prefs.favorites();
        if (favs.isEmpty()) { toast("No favorites yet. Tap ☆ or double-tap the video to save one."); return; }
        String[] items = new String[favs.size() + 1];
        items[0] = "▶ Swipe through all favorites (offline ones are skipped)";
        for (int i = 0; i < favs.size(); i++) items[i + 1] = "@" + favs.get(i);
        AlertDialog fd = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Favorites (hold a name to remove it)")
                .setItems(items, (d, w) -> {
                    if (w == 0) {
                        if (browseOpen) closeBrowse(false);      // round 12 F21: from the grid's ★ the swipe list plays
                        loadList("favorites", "");
                        return;
                    }
                    openProfile(favs.get(w - 1));           // round 10: their profile (Watch live is there when live)
                })
                .setNegativeButton("Close", null).create();
        fd.show();
        fd.getListView().setOnItemLongClickListener((parent, v, position, id) -> {
            if (position == 0) return false;
            String u = favs.get(position - 1);
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Remove @" + u + " from favorites?")
                    .setPositiveButton("Remove", (d2, w2) -> {
                        prefs.removeFavorite(u);
                        favoriteChanged(u, false);
                        fd.dismiss();
                        showInfo();
                        if (browse != null) browse.rebuild();
                        showFavorites();      // the shorter list (or a note when it is now empty)
                    })
                    .setNegativeButton("Cancel", null).show();
            return true;
        });
    }

    private void showSettings() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        col.setPadding(p, p / 2, p, 0);

        // PHONE: everything about the phone in one place (one /ping fills it), with its tests and the QR sign-in.
        EditText addr = new EditText(this);
        TextView phoneStatus = Ui.text(this, "Phone: asking…", 13, 0xFFBBBBBB);
        col.addView(heading("PHONE", false));
        col.addView(phoneStatus);
        testPhone(phoneStatus);              // one /ping: awake or asleep, signed in, locked, version, route, memory
        Button test = Ui.button(this, "Test the phone again", false);
        test.setOnClickListener(v -> { prefs.setPhoneAddress(addr.getText().toString()); testPhone(phoneStatus); });
        col.addView(test, topGap(8));
        TextView chatText = Ui.text(this, "", 13, 0xFFBBBBBB);
        Button chatTest = Ui.button(this, "Chat test (phone)", false);
        chatTest.setOnClickListener(v -> testChat(chatText, false));
        col.addView(chatTest, topGap(8));
        Button chatTestVideo = Ui.button(this, "Chat test with video (phone data ~25 s)", false);
        chatTestVideo.setOnClickListener(v -> testChat(chatText, true));
        col.addView(chatTestVideo, topGap(6));
        col.addView(chatText);
        Button qr = Ui.button(this, "Sign in with the TikTok app (code shown here)", false);
        col.addView(qr, topGap(8));
        col.addView(Ui.text(this, "Signs in TikLive's page on the phone: Browse ✦ For you then uses your TikTok account (For You, "
                + "the accounts you follow, TikTok's LIVE feed for you), and chat can be sent. Scan the code with TikTok on the phone, "
                + "or on the phone open TikLive › Sign in to TikTok. This tablet never signs in.", 12, 0xFF999999));

        col.addView(heading("PICTURE", true));
        if (!lastStreamText.isEmpty()) col.addView(Ui.text(this, "Last live: " + lastStreamText, 13, 0xFFBBBBBB));
        col.addView(Ui.text(this, "Quality (lower is smoother)", 15, Color.WHITE));
        int[] qs = {360, 480, 540, 720, 1080, 0};
        String[] names = {"360p", "480p", "540p", "720p", "1080p", "Best"};
        LinearLayout qcol = new LinearLayout(this);       // two rows of three, so "Best" is never cut off
        qcol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout qrow = null;
        List<Button> qbtns = new ArrayList<>();
        for (int i = 0; i < qs.length; i++) {
            final int q = qs[i];
            Button b = Ui.pill(this, names[i]);
            qbtns.add(b);
            b.setOnClickListener(v -> {
                if (q == prefs.quality()) return;
                prefs.setQuality(q);
                for (int j = 0; j < qbtns.size(); j++) Ui.select(qbtns.get(j), qs[j] == q);
                if (room != null && room.hasStreams()) playRoom(room);
            });
            Ui.select(b, prefs.quality() == q);
            if (i % 3 == 0) {
                qrow = new LinearLayout(this);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = Ui.dp(this, 6);
                qcol.addView(qrow, rlp);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMarginEnd(Ui.dp(this, 6));
            qrow.addView(b, lp);
        }
        col.addView(qcol);
        col.addView(Ui.text(this, "Stream (smooth keeps more video ready; low delay is closer to live but may pause)", 15, Color.WHITE));
        String[] modes = {"Smooth", "Normal", "Low delay"};
        LinearLayout mrow = new LinearLayout(this);
        List<Button> mbtns = new ArrayList<>();
        for (int i = 0; i < modes.length; i++) {
            final int m = i;
            Button b = Ui.pill(this, modes[i]);
            mbtns.add(b);
            Ui.select(b, prefs.streamMode() == m);
            b.setOnClickListener(v -> {
                if (m == prefs.streamMode()) return;
                prefs.setStreamMode(m);
                for (int j = 0; j < mbtns.size(); j++) Ui.select(mbtns.get(j), j == m);
                // The buffer sizes are fixed when the player is made: make it again for the live that plays.
                dropPlayer(false);
                if (room != null && !browseOpen) playRoom(room);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMarginEnd(Ui.dp(this, 6));
            mrow.addView(b, lp);
        }
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = Ui.dp(this, 6);
        col.addView(mrow, mlp);

        col.addView(heading("PHONE LINK", true));
        TextView addrLabel = Ui.text(this, "Phone address (leave empty to find it by itself). Now: " + link.host()
                + ". Test the phone (top) after changing it.", 15, Color.WHITE);
        col.addView(addrLabel);
        addr.setSingleLine(true);
        addr.setHint("e.g. 192.168.43.1");
        addr.setText(prefs.phoneAddress());
        col.addView(addr);

        col.addView(heading("BROWSE AND CHAT", true));
        col.addView(check("Open on Browse (instead of playing a random live)", prefs.openOnBrowse(), prefs::setOpenOnBrowse));
        col.addView(check("Show creators I marked ♂ in the LIVE feed and search", prefs.showMarkedMale(), prefs::setShowMarkedMale));
        col.addView(check("Guess ♀ from names and emoji (only orders “♀ first”; shown as a dim ♀?)", prefs.guessFemale(), on -> {
            prefs.setGuessFemale(on);
            if (browse != null) browse.rebuild();
        }));
        String stat = browse == null ? "" : browse.guessStat();
        if (!stat.isEmpty()) col.addView(Ui.text(this, stat, 13, 0xFFBBBBBB));
        col.addView(check("Show a recent picture of each live in Browse (made from the live's own small stream, only for the "
                + "cards on the screen while the grid stands still: uses some data and a little tablet battery)", prefs.liveStills(), on -> {
            prefs.setLiveStills(on);
            if (browse != null) browse.stillsToggled(on);
        }));
        col.addView(check("Show the live's chat (the phone reads it)", prefs.showChat(), on -> {
            prefs.setShowChat(on);
            if (on) startChat(); else stopChat();
        }));
        col.addView(check("Let TikTok learn what I watch: while a live plays, the phone keeps it open in its signed-in TikTok page "
                + "(video off, some phone battery), so your account's recommendations improve", prefs.learnOnTikTok(), on -> {
            prefs.setLearnOnTikTok(on);
            main.removeCallbacks(watchPing);
            if (on && watchSince != 0) main.postDelayed(watchPing, 10_000);
        }));
        col.addView(check("Also follow on TikTok when I add a favorite (and unfollow when I remove one TikLive followed). "
                + "Needs the phone signed in and locked to this tablet.", prefs.followOnFavorite(), prefs::setFollowOnFavorite));
        col.addView(check("Let me send chat (needs the phone signed in to TikTok and locked to this tablet)", prefs.sendChat(), on -> {
            prefs.setSendChat(on);
            chatBtn.setVisibility(on ? View.VISIBLE : View.GONE);
        }));
        // Round 14 F24/F25: TikLive's learning also orders the account's "For you" below its own picks.
        col.addView(check("Order the rest of For you by what TikLive learned (your TikTok account still leads: follows and "
                + "your For You page stay first; ✧ adds lives like the ones you watch)", prefs.tuneForYou(), on -> {
            prefs.setTuneForYou(on);
            // Round 15 audit: blended keeps ✧ whatever this says (that is what blended means).
            if (!on && browse != null && browse.accountSource() && browse.mode() != Reco.MODE_BLENDED) browse.clearPicks(Room.PICK_BACKUP);
            if (browse != null) browse.rebuild();
        }));
        // Round 14 F26: what was learned, in words.
        List<String> learnedWords = taste().searchWords(5, null);
        col.addView(Ui.text(this, "Learned: " + taste().size() + " creators" + (learnedWords.isEmpty() ? "" : " · " + TextUtils.join(", ", learnedWords))
                + (taste().dislikedCount() > 0 ? " · " + taste().dislikedCount() + " words shown less" : "")
                + modelLine(model().examples, model().trained(), model().topWords(3), model().topTags(3), prefs.searchesLearned()), 13, 0xFFBBBBBB));
        // Round 14 F28: the creators hidden with "Not interested", and the way back.
        if (prefs.hiddenCount() > 0) {
            Button unhide = Ui.button(this, "Hidden creators: " + prefs.hiddenCount() + " · Show them again", false);
            unhide.setOnClickListener(v -> {
                prefs.unhideAll();
                unhide.setText("Hidden creators: 0");
                unhide.setEnabled(false);
                if (browse != null) browse.rebuild();
                toast("They show again.");
            });
            col.addView(unhide, topGap(8));
        }
        // Round 12 F29: what the "For you" order learned (watch time per creator, a few words), kept on this tablet only.
        Button forget = Ui.button(this, "Clear what TikLive learned for For you (" + taste().size() + " creators)", false);
        forget.setOnClickListener(v -> {
            taste().clear();
            prefs.setTaste("");
            tasteDirty = false;
            // Round 14 F8: everything learned goes, not only the creators: the ✧ picks it searched and what it noted this run.
            if (browse != null) browse.clearPicks(Room.PICK_BACKUP);
            backupAt = -10 * 60_000L;
            backupTopic = "";
            favWordsLearned.clear();
            prefs.setTasteNo("");                   // round 14 F28: the "not interested" words
            // Round 15 (audit): the learned model starts again from the stated interests IN PLACE, so the grid (which holds
            // it) and the phone (sent at once) stop using the old one; the event file (creator history) goes too.
            model().clear();
            modelVersion++;
            modelDirty = true;
            prefs.setModel(modelObj.save(Model.DIM), modelObj.saveNamed());
            modelDirty = false;
            tasteSentAt = -10 * 60_000L;
            blendW = null;                          // Round 16 (F7)
            prefs.setSearchWords("");               // Round 16 (F10): the searches it learned from
            if (tasteSending) tasteAgain = true;    // Round 16 (R3-04): an upload on its way is followed by the cleared model
            else if (!tasteUnsupported) sendTaste();
            Events.clear(getFilesDir());
            prefs.setSrcStats("");
            srcStats = null;
            prefs.setTopicUse("");                  // round 14 F27: the topic chips' use
            watchLiveSecs = 0;
            if (watchSince != 0) watchSince = SystemClock.elapsedRealtime();
            forget.setText("Clear what TikLive learned for For you (0 creators)");
            if (browse != null) browse.rebuild();
            toast("Forgotten.");
        });
        col.addView(forget, topGap(8));

        col.addView(heading("UPDATE AND LOG", true));
        TextView updText = Ui.text(this, "", 13, 0xFFBBBBBB);
        Button upd = Ui.button(this, "Update TikLive (tablet and phone)", false);
        upd.setOnClickListener(v -> updateNow(updText, upd));
        col.addView(upd);
        col.addView(updText);
        Button diag = Ui.button(this, "Show log (tablet and phone)", false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 8);
        col.addView(diag, lp);

        col.addView(heading("ADVANCED", true));
        Button mode = Ui.button(this, "Use this device as the phone helper", false);
        col.addView(mode);
        col.addView(Ui.text(this, "\nTikLive " + BuildConfigVersion.name(this), 12, 0xFF999999));

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Settings").setView(sv)
                .setPositiveButton("Done", null)
                .create();
        final String original = prefs.phoneAddress();
        d.setOnDismissListener(di -> {
            prefs.setPhoneAddress(addr.getText().toString());
            if (!original.equals(prefs.phoneAddress()) && started && !destroyed) {
                // A different phone: forget the old share counter and, if nothing loaded yet, try the feed again.
                shareSeq = -1;
                prefs.setShareSeq(-1);
                shareFirst = true;
                startShareWatch();
                PhoneLink.cancel(browseCall);
                browseGen++;                   // answers from the old address are dropped
                browseLoading = false;
                if (list.isEmpty()) { listGen++; loadingMore = false; }
                if (browseOpen) loadBrowse(true);
                else if (list.isEmpty()) loadList("feed", "");
            }
        });
        diag.setOnClickListener(v -> { prefs.setPhoneAddress(addr.getText().toString()); d.dismiss(); showLog(); });
        qr.setOnClickListener(v -> { prefs.setPhoneAddress(addr.getText().toString()); d.dismiss(); showQrSignIn(); });
        mode.setOnClickListener(v -> new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Use this device as the phone helper? It stops being the player.")
                .setPositiveButton("Switch", (di, w) -> {
                    d.dismiss();
                    prefs.setMode("phone");
                    prefs.setHelperOn(true);
                    startActivity(new Intent(this, MainActivity.class));
                    finish();
                })
                .setNegativeButton("Cancel", null).show());
        d.show();
    }

    private LinearLayout.LayoutParams topGap(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, dp);
        return lp;
    }

    /** A small cyan heading in Settings. */
    private TextView heading(String text, boolean gap) {
        TextView t = Ui.text(this, text, 12, 0xFF25F4EE);
        t.setPadding(0, gap ? Ui.dp(this, 18) : 0, 0, Ui.dp(this, 4));
        return t;
    }

    /**
     * "Sign in with the TikTok app": the phone opens TikTok's QR sign-in page on its own page and sends the code here;
     * scanning it with the TikTok app on the phone signs the PHONE's page in (the tablet never signs in, it only shows
     * a picture). A new code every 90 s; /ping every 3 s says when it worked. Closing the dialog ends sign-in mode.
     */
    private void showQrSignIn() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 16);
        col.setPadding(p, p / 2, p, 0);
        TextView text = Ui.text(this, "Asking the phone for a sign-in code… (about 15 seconds)", 14, Color.WHITE);
        android.widget.ImageView img = new android.widget.ImageView(this);
        img.setAdjustViewBounds(true);
        img.setBackgroundColor(Color.WHITE);
        img.setVisibility(View.GONE);
        col.addView(text);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(this, 240), Ui.dp(this, 240));
        ilp.gravity = Gravity.CENTER_HORIZONTAL;
        ilp.topMargin = Ui.dp(this, 10);
        col.addView(img, ilp);
        TextView how = Ui.text(this, "On the phone open the TikTok app, tap the scan button (Profile › ☰ or the search bar's scan icon) and "
                + "point it at this code. This signs in TikLive's page on the phone only.", 13, 0xFFBBBBBB);
        how.setPadding(0, Ui.dp(this, 10), 0, 0);
        col.addView(how);
        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        final boolean[] open = {true};
        final boolean[] done = {false};
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Sign in with the TikTok app").setView(sv).setPositiveButton("Close", null).create();
        d.setOnDismissListener(di -> {
            open[0] = false;
            if (qrDialog == d) { qrDialog = null; qrKeepsScreen = false; }
            keepAwake(player != null && player.isPlaying());     // the usual screen rule again
            // Sign-in mode ends on the phone either way, so the tablet's lists are served again.
            new Thread(() -> { try { link.get("/loginqr?done=1", 8000); } catch (Exception ignored) { } }, "qr-done").start();
        });
        // Round 11: the code has to stay on the screen to be scanned, so the screen stays on while it shows (it used to
        // go dark after the tablet's timeout, and the loop below then went on in the background). If TikLive leaves the
        // screen anyway, onStop closes this dialog, which ends sign-in mode on the phone and the loop.
        qrDialog = d;
        qrKeepsScreen = true;
        main.removeCallbacks(letSleep);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        d.show();
        new Thread(() -> {
            long nextCode = 0, deadline = SystemClock.elapsedRealtime() + 10 * 60_000L;
            boolean first = true;
            while (open[0] && !destroyed && SystemClock.elapsedRealtime() < deadline) {
                try {
                    if (SystemClock.elapsedRealtime() >= nextCode) {
                        JSONObject o = link.get("/loginqr" + (first ? "" : "?fresh=1"), 30000);
                        first = false;
                        if (!open[0]) {
                            // Round 11 review: closed (or TikLive left the screen) while the phone was making this code.
                            // The dialog's own "done" may have reached the phone before this ask ended, which would leave
                            // sign-in mode on there (holding its rest off): end it once more, after this ask.
                            try { link.get("/loginqr?done=1", 8000); } catch (Exception ignored) { }
                            return;
                        }
                        nextCode = SystemClock.elapsedRealtime() + 90_000;
                        if (!o.optBoolean("ok")) {
                            final String e = o.optString("error", "the phone said no");
                            main.post(() -> { if (open[0]) text.setText("The phone says: " + e); });
                            nextCode = SystemClock.elapsedRealtime() + 15_000;
                        } else if (o.optBoolean("signedIn") && !o.has("png")) {
                            done[0] = true;
                        } else {
                            byte[] b = android.util.Base64.decode(o.optString("png", ""), android.util.Base64.DEFAULT);
                            final android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length);
                            final String what = o.optString("what", "");
                            Diag.log("sign-in code from the phone: " + what + ", " + b.length / 1024 + " KB");
                            main.post(() -> {
                                if (!open[0]) return;
                                if (bm != null) { img.setImageBitmap(bm); img.setVisibility(View.VISIBLE); }
                                text.setText(what.startsWith("code") ? "Scan this with the TikTok app on the phone. A new code comes every 90 s."
                                        : "The phone found no code element, so this is a picture of its sign-in page. If it shows a code, scan it.");
                            });
                        }
                    }
                    if (!done[0]) {
                        Thread.sleep(3000);
                        done[0] = link.get("/ping", 5000).optBoolean("signedIn");
                    }
                    if (done[0]) {
                        Diag.log("signed in on the phone with the TikTok app (QR)");
                        main.post(() -> {
                            if (!open[0]) return;
                            text.setText("Signed in on the phone. To send chat, also lock the helper to this tablet on the phone and switch on 'Let me send chat'.");
                            img.setVisibility(View.GONE);
                        });
                        try { link.get("/loginqr?done=1", 8000); } catch (Exception ignored) { }
                        return;
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    final String m = e.getMessage();
                    main.post(() -> { if (open[0]) text.setText(phoneProblem(m)); });
                    try { Thread.sleep(5000); } catch (InterruptedException ie) { return; }
                }
            }
            // Ten minutes and no sign-in (round 11): the phone's sign-in page closes (it rests again) and the tablet's
            // screen may sleep; the dialog says how to get a new code.
            if (open[0] && !destroyed && !done[0]) {
                try { link.get("/loginqr?done=1", 8000); } catch (Exception ignored) { }
                main.post(() -> {
                    if (!open[0]) return;
                    img.setVisibility(View.GONE);
                    text.setText("This code has run out. Close this and press the button again for a new one.");
                    if (qrDialog == d) qrKeepsScreen = false;
                    keepAwake(player != null && player.isPlaying());
                });
            }
        }, "qr-signin").start();
    }

    /** The QR sign-in dialog while it shows (round 11: closed when TikLive leaves the screen, so nothing polls the phone then). */
    private AlertDialog qrDialog;

    /** Settings "Chat test": the phone opens the playing creator's live page and says what chat it could read. */
    private void testChat(TextView out, boolean video) {
        final String user = room != null && !room.user.isEmpty() ? room.user : !lastChatUser.isEmpty() ? lastChatUser : prefs.lastCreator();
        if (user.isEmpty()) { out.setText("Play a live first, then press this."); return; }
        out.setText("The phone is opening @" + user + "'s live page" + (video ? " with its video" : "") + "… (about 15 seconds)");
        new Thread(() -> {
            String r;
            try {
                JSONObject o = link.get("/chatprobe?u=" + Uri.encode(user) + (video ? "&video=1" : ""), 40000);
                r = o.optBoolean("ok") ? o.optString("note") : "The phone says: " + o.optString("error");
            } catch (Exception e) { r = "Can't reach the phone (" + e.getMessage() + ")."; }
            final String text = r;
            Diag.log("chat test: " + text);
            main.post(() -> out.setText(text));
        }, "chat-test").start();
    }

    /** Settings: is the phone there, which version, how fast. */
    private void testPhone(TextView out) {
        out.setText("Asking the phone…");
        new Thread(() -> {
            String r;
            try {
                long t0 = SystemClock.elapsedRealtime();
                JSONObject o = link.get("/ping?full=1", 5000);
                long ms = SystemClock.elapsedRealtime() - t0;
                String st = o.optString("state", "");
                String route = link.route();
                r = "Phone found at " + link.host() + (route.isEmpty() ? "" : " (" + route + ")") + ": TikLive " + o.optString("version", "?")
                        + ", answered in " + ms + " ms."
                        + phoneRestText(o)
                        + ("asleep".equals(st) ? "\nResting: it wakes when TikLive asks for lives."
                            : "signin".equals(st) ? "\nSign-in open on the phone: lists wait until you press Done there."
                            : "awake".equals(st) ? "\nAwake." : "")
                        + (o.has("signedIn") ? "\n" + phoneAccountText(o.optBoolean("signedIn"), o.optString("acct", ""), o.optString("account", "")) : "")
                        + (o.optBoolean("check") ? "\nTikTok wants a check: tap the notice here, or open TikLive on the phone." : "")
                        + (!o.optBoolean("locked") ? "\nThe phone is not locked: any device on the network can use it, and sending chat"
                                + " or the sign-in code need the lock (on the phone press Lock the helper to my tablet)."
                                : o.optBoolean("you") ? "\nThe phone is locked to this tablet."
                                : "\nThe phone is locked to another tablet: on the phone press Unlock.")
                        + (wakeError.isEmpty() ? "" : "\nLast wake / sleep problem: " + wakeError)
                        + (linkNote.isEmpty() ? "" : "\nLinkMeter (bringing the phone back): " + linkNote)
                        + versionCompareText(o.optInt("code", 0), myCode)
                        + "\n" + tasteStateText(tasteUnsupported, tasteAccepted, o.optInt("examples", -1));
            } catch (Exception e) {
                r = phoneProblem(e) + (wakeError.isEmpty() ? "" : "\nLast wake / sleep problem: " + wakeError)
                        + (linkNote.isEmpty() ? "" : "\nLinkMeter (bringing the phone back): " + linkNote);
            }
            final String text = r;
            main.post(() -> out.setText(text));
        }, "phone-test").start();
    }

    /** Round 16 (F9 a, W3/W4): what the learned model holds, in words for the Settings "Learned" line. Pure. */
    static String modelLine(int examples, boolean trained, List<String> words, List<String> tags, int searches) {
        StringBuilder b = new StringBuilder("\nModel: ").append(examples).append(examples == 1 ? " example" : " examples")
                .append(trained ? " (orders For you)" : " (still learning)");
        if (words != null && !words.isEmpty()) b.append(" · words: ").append(String.join(", ", words));
        if (tags != null && !tags.isEmpty()) b.append(" · tags: ").append(String.join(", ", tags));
        if (searches > 0) b.append(" · learned from ").append(searches).append(searches == 1 ? " search" : " searches");
        return b.toString();
    }

    /** Round 16 (F2): how the phone's TikLive compares with this tablet's ("" when equal or unknown). Pure. */
    static String versionCompareText(int phoneCode, int myCode) {
        if (phoneCode <= 0 || myCode <= 0 || phoneCode == myCode) return "";
        return phoneCode < myCode ? "\nThe phone's TikLive (" + phoneCode + ") is older than this tablet's (" + myCode + "): press Update below."
                : "\nThe phone's TikLive (" + phoneCode + ") is newer than this tablet's (" + myCode + "): press Update below.";
    }

    /** Round 16 (F9 c): does the phone take TikLive's model? Pure. */
    static String tasteStateText(boolean unsupported, boolean accepted, int phoneExamples) {
        String s = unsupported ? "Takes TikLive's model: no (the phone's TikLive is older)"
                : accepted ? "Takes TikLive's model: yes" : "Takes TikLive's model: not sent yet";
        return s + (phoneExamples >= 0 ? " · the phone holds " + phoneExamples + " learned examples" : "");
    }

    /** Round 13: the Settings line about the phone's TikTok account (what Browse uses). Pure. */
    static String phoneAccountText(boolean signed, String acct, String name) {
        if (!signed) return "Not signed in to TikTok on the phone: Browse uses TikLive's backup picks (reading chat still works).";
        if (Reco.EXPIRED.equals(acct)) return "The phone's TikTok sign-in has expired: sign in again (below, or on the phone) so Browse uses your account.";
        String n = Reco.cleanName(name);
        return "Signed in to TikTok on the phone" + (n.isEmpty() ? "" : " as @" + n) + ": Browse ✦ For you uses your account, and chat can be sent.";
    }

    /** The phone's own figures from /ping (newer phones): its memory, threads, rest time and battery setting. */
    static String phoneRestText(JSONObject o) {
        StringBuilder b = new StringBuilder();
        if (o.has("pss")) {
            long mb = Math.round(o.optLong("pss") / 1024.0);
            long since = o.optLong("asleepSince", -1);
            b.append("\nPhone ").append(o.optBoolean("asleep") ? "asleep" : "awake").append(": ").append(mb).append(" MB, ")
                    .append(o.optInt("threads")).append(" threads");
            if (o.optBoolean("asleep") && since >= 0) b.append(", resting for ").append(since >= 60 ? since / 60 + " min" : since + " s");
            b.append('.');
        }
        if (o.has("batteryExempt") && !o.optBoolean("batteryExempt")) {
            b.append("\nThe phone may block wake-ups: on the phone allow TikLive to run in the background (the helper's button).");
        }
        return b.toString();
    }

    /**
     * Updates this tablet, and asks the phone to do the same (best effort). The tablet always shows Android's install
     * screen; it cannot install silently. {@code status} is a line in Settings, or null to report with a toast.
     */
    private void updateNow(TextView status, Button b) {
        if (!Updater.mayInstall(this)) {
            String need = Updater.NEEDS_ALLOW;
            if (status != null) status.setText(need); else toast(need);
            if (!Updater.openInstallSettings(this)) toast("This tablet has no settings page for that: Settings, Apps, Special access.");
            return;
        }
        if (b != null) b.setEnabled(false);
        if (status != null) status.setText("Checking GitHub…");
        new Thread(() -> {
            String phone;
            try {
                JSONObject uo = link.get("/update", 5000);
                String st = uo.optString("state");
                phone = !uo.optBoolean("ok", false) ? " The phone was not asked: " + uo.optString("error", "it said no") + "."
                        : "checking".equals(st) ? " The phone was asked to update too."
                        : "allow".equals(st) ? " The phone can't update yet: on the phone open TikLive, press Update, and allow installing."
                        : "";      // "busy": it was asked a moment ago
            } catch (Exception e) { phone = " (The phone was not reached, so it was not asked.)"; }
            final String r = Updater.update(getApplicationContext()) + phone;
            main.post(() -> {
                if (b != null) b.setEnabled(true);
                if (status != null) status.setText(r); else toast(r);
            });
        }, "update").start();
    }

    /** The phone reported a newer TikLive than this one: ask once per version. */
    private void offerUpdate(int phoneVersion) {
        if (!started || destroyed || prefs.updatePrompted() >= phoneVersion) return;
        prefs.setUpdatePrompted(phoneVersion);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Newer TikLive")
                .setMessage("The phone has a newer version of TikLive. Update this tablet now?")
                .setPositiveButton("Update", (d, w) -> updateNow(null, null))
                .setNegativeButton("Later", null).show();
    }

    static final int PHONE_LOG_CAP = 16_000;

    private void showLog() {
        TextView t = Ui.text(this, "Asking the phone…", 12, Color.WHITE);
        t.setTextIsSelectable(true);
        int p = Ui.dp(this, 16);
        t.setPadding(p, p, p, p);
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("TikLive log").setView(sv).setPositiveButton("Close", null)
                .setNeutralButton("Copy", (di, w) -> {      // the text is filled in later, so read it at click time
                    android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("TikLive log", t.getText()));
                }).show();
        Discover.STATS.set("what you did with each source (good = watched 1 min+, saved or chatted)", srcStats().summary());
        String mine = "TABLET\nTikLive " + BuildConfigVersion.name(this) + "\nphone address: " + link.base() + "\nplaying: " + label() + "\n\n" + Diag.dump()
                + "\n" + Discover.STATS.report();          // round 15: the tablet's own discovery summary (sources, learning)
        t.setText(mine + "\n\nPHONE\nAsking the phone…");
        // Its own thread: the shared pool may be busy waiting on the phone, which is when the log is needed.
        new Thread(() -> {
            String phone;
            try { phone = link.getText("/diag", 8000); } catch (Exception e) { phone = "Couldn't reach the phone: " + e.getMessage(); }
            if (phone.length() > PHONE_LOG_CAP) phone = "…\n" + phone.substring(phone.length() - PHONE_LOG_CAP);   // a huge TextView is slow on the Go tablet
            final String all = mine + "events file: " + Events.lines(getFilesDir()) + " lines\n\nPHONE\n" + phone;
            main.post(() -> t.setText(all));
        }, "log-fetch").start();
    }

    // ---------------------------------------------------------------- round 10: profiles, accounts, follow on favorite

    private ProfileView profile;
    /** TikLive came back with a profile over the grid: the grid's reload waits for the profile to close (T19). */
    private boolean gridWaits;

    private boolean profileOpen() { return profile != null && profile.getVisibility() == View.VISIBLE; }

    /** A creator's profile (live or not): their posts and photos, Favorite, and Watch live when they are live. */
    private void openProfile(String user) {
        String u = Prefs.cleanUser(user);
        if (u.isEmpty()) return;
        showProfileScreen();
        profile.showProfile(u, false);
    }

    /** The accounts TikTok finds for these words (the search dialog's Accounts button). */
    private void openAccounts(String q) {
        q = q == null ? "" : q.trim();
        if (q.isEmpty()) return;
        if (q.startsWith("@") && !q.contains(" ")) { openProfile(q); return; }      // a @name is one account
        showProfileScreen();
        profile.showAccounts(q);
    }

    /** Shows the profile screen over everything; nothing plays behind it (as with Browse: the live and its chat stop). */
    private void showProfileScreen() {
        if (profile == null) {
            profile = new ProfileView(this, prefs, link, new ProfileView.Listener() {
                @Override public void onWatchLive(String user) {
                    if (browseOpen) closeBrowse(false);       // first, so closing the profile does not wake the grid
                    closeProfile(false);
                    doSearch("@" + user);
                }
                @Override public void onClose() { closeProfile(true); }
                @Override public void onHome() { goHome(); }
                @Override public void onCloseApp() { exitApp("held ✕"); }
                @Override public void onFavorite(String user, boolean added) {
                    favoriteChanged(user, added);
                    showInfo();
                    if (browse != null) browse.rebuild();
                }
            });
            root.addView(profile, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        profile.bringToFront();
        profile.setVisibility(View.VISIBLE);
        if (browseOpen && browse != null) browse.onHide();      // the grid's covers wait under it (cache kept)
        stopChat();
        playGen++;                                    // a lookup still on its way must not start a stream behind it
        main.removeCallbacks(watchdog);
        bufferingSince = 0;
        dropPlayer(true);                             // after the profile is drawn (S1)
        keepAwake(false);
        say("");
    }

    /** Closes the profile screen (✕, Back from its first page, or another screen taking over). */
    void closeProfile(boolean resume) {
        if (profile == null || profile.getVisibility() != View.VISIBLE) return;
        profile.release();
        profile.setVisibility(View.GONE);
        if (browseOpen && browse != null) {                              // Browse under it shows again
            browse.onShow();
            // What onStart left for the grid while this profile covered it (T19): the reload of a stale list.
            if (gridWaits) {
                gridWaits = false;
                if (started && (browse.isEmpty() || SystemClock.elapsedRealtime() - browseAt > 60_000)) loadBrowse(true);
            }
            if (started && !browseLoading) searchAgain();          // round 23: the profile ended the phone's search
            lookAgainSoon();               // round 22 (F2): none ran under the profile
            return;
        }
        if (!resume) return;
        if (room != null && started) playRoom(room);
        else say("Tap Browse to pick a live, or LIVE for the feed.");
    }

    /** Browse "Following": the favorites go along, so the phone can say which of them are live. */
    private String followingExtra(String topic) {
        if (!Topics.FOLLOWING.equals(topic)) return "";
        List<String> f = prefs.favorites();
        return "&fav=" + Uri.encode(TextUtils.join(",", f.subList(0, Math.min(40, f.size()))));
    }

    /**
     * A favorite was added or removed (by the owner's own press). With "Also follow on TikTok" on, the phone follows
     * them on TikTok too; removing one unfollows only when TikLive itself made that follow. One request per press.
     */
    private void favoriteChanged(String user, boolean added) {
        final String u = Prefs.cleanUser(user);
        if (!u.isEmpty() && added) learnFavorite(u);         // round 13: the backup learns from favorites
        if (!u.isEmpty() && added) noteAction("fav", u);    // round 15
        if (u.isEmpty() || !prefs.followOnFavorite()) return;
        if (!added && !prefs.followedByApp(u)) return;      // followed by hand (or never): left as it is
        toast(added ? "Following @" + u + " on TikTok…" : "Unfollowing @" + u + " on TikTok…");
        final String press = java.util.UUID.randomUUID().toString();     // the phone acts on this press once
        new Thread(() -> { synchronized (FOLLOW_TURN) {        // two quick presses go one after the other, in order
            // Round 16 (F5 c): ★ then ✕ quickly: the removal is checked in turn, AFTER the follow it undoes was recorded.
            if (!added && !prefs.followedByApp(u)) return;
            // Round 16 (F5 b): an add that is no longer a favorite by its turn (✕ pressed meanwhile) follows nobody.
            if (added && !prefs.isFavorite(u.toLowerCase(java.util.Locale.ROOT))) return;
            String msg;
            try {
                JSONObject o = link.get("/follow?u=" + Uri.encode(u) + "&on=" + (added ? 1 : 0) + "&n=" + press, 45000);
                String r0 = o.optString("result");
                int wait = added && o.optBoolean("ok") && r0.startsWith("too-soon:") ? parseIntOr(r0.substring(9), 0) : 0;
                if (wait > 0 && wait <= 130) {          // the phone spaces follows: one more try after the gap, if still a favorite
                    Diag.log("follow on favorite @" + u + ": spaced by the phone, again in " + wait + " s");
                    final String n0 = o.optString("note", r0);
                    main.post(() -> { if (!destroyed) toast(n0); });
                    Thread.sleep((wait + 3) * 1000L);
                    if (destroyed || !prefs.isFavorite(u.toLowerCase(java.util.Locale.ROOT))) return;
                    o = link.get("/follow?u=" + Uri.encode(u) + "&on=1&n=" + press + "b", 45000);
                }
                if (!o.optBoolean("ok")) msg = phoneSays(o.optString("error"));
                else {
                    String r = o.optString("result");
                    msg = o.optString("note", r);
                    // Only a follow TikLive made of an account positively not followed before is ever undone later
                    // (review M4): never one the owner may have made by hand, nor one an older phone reports.
                    if (added && TikTokWeb.followMadeByApp(r)) prefs.setFollowedByApp(u, true);
                    if (!added && ("not-following".equals(r) || "already".equals(r))) prefs.setFollowedByApp(u, false);
                }
            } catch (Exception e) { msg = "Can't reach the phone to follow on TikTok (" + e.getMessage() + ")."; }
            Diag.log("follow on favorite @" + u + ": " + msg);
            final String m = msg;
            main.post(() -> { if (!destroyed) toast(m); });
        } }, "follow").start();
    }

    private static final Object FOLLOW_TURN = new Object();

    static int parseIntOr(String s, int d) { try { return Integer.parseInt(s.trim()); } catch (Exception e) { return d; } }
}
