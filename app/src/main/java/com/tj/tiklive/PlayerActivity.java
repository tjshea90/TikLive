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
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    private final ExecutorService bg = Executors.newFixedThreadPool(2);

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
    private int listGen;                 // bumps when the list is replaced, so late answers are dropped

    // Playing.
    private Room room;
    private List<Room.Source> sources = new ArrayList<>();
    private int sourceIdx;
    private boolean reResolved;
    private int playGen;
    private long bufferingSince;
    private final Map<String, Long> deadUntil = new HashMap<>();

    private volatile boolean started;
    private int shareSeq = -1;
    private Thread shareThread;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        link = new PhoneLink(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        Diag.log("tablet player opened; phone at " + link.base());
        loadList("feed", "");
    }

    // ---------------------------------------------------------------- screen

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        surface = new SurfaceView(this);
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
        headline = Ui.text(this, "", 17, Color.WHITE);
        headline.setShadowLayer(6, 0, 0, Color.BLACK);
        title = Ui.text(this, "", 14, 0xFFEEEEEE);
        title.setShadowLayer(6, 0, 0, Color.BLACK);
        title.setMaxLines(2);
        ov.addView(where);
        ov.addView(headline);
        ov.addView(title);

        View spacer = new View(this);
        ov.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button forYou = Ui.pill(this, "LIVE feed");
        Button search = Ui.pill(this, "Search");
        Button favs = Ui.pill(this, "Favorites");
        favBtn = Ui.pill(this, "☆ Save");
        muteBtn = Ui.pill(this, "");
        Button next = Ui.pill(this, "Next ▲");
        Button settings = Ui.pill(this, "⚙");
        for (Button x : new Button[]{forYou, search, favs, favBtn, muteBtn, next, settings}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(Ui.dp(this, 8));
            bar.addView(x, lp);
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(bar);
        ov.addView(hs);
        overlay = ov;
        root.addView(ov, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        forYou.setOnClickListener(v -> loadList("feed", ""));
        search.setOnClickListener(v -> askSearch());
        favs.setOnClickListener(v -> showFavorites());
        favBtn.setOnClickListener(v -> toggleFavorite());
        muteBtn.setOnClickListener(v -> setMuted(!prefs.muted()));
        next.setOnClickListener(v -> step(1));
        settings.setOnClickListener(v -> showSettings());
        updateMute();

        GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                overlay.setVisibility(overlay.getVisibility() == View.VISIBLE ? View.INVISIBLE : View.VISIBLE);
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e) { toggleFavorite(); return true; }
            @Override public boolean onFling(MotionEvent a, MotionEvent e, float vx, float vy) {
                if (a == null) return false;
                float dy = e.getY() - a.getY(), dx = e.getX() - a.getX();
                if (Math.abs(dy) > Ui.dp(PlayerActivity.this, 60) && Math.abs(dy) > Math.abs(dx)) {
                    step(dy < 0 ? 1 : -1);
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
        muteBtn.setText(prefs.muted() ? "🔇 Sound off" : "🔊 Sound on");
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
        makePlayer();
        if (room != null) playRoom(room);
        startShareWatch();
    }

    @Override
    protected void onStop() {
        started = false;
        playGen++;
        if (player != null) { player.release(); player = null; }
        main.removeCallbacks(watchdog);
        if (shareThread != null) shareThread.interrupt();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        bg.shutdownNow();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_MEDIA_NEXT) { step(1); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) { step(-1); return true; }
        return super.onKeyDown(code, e);
    }

    // ---------------------------------------------------------------- the player

    private void makePlayer() {
        if (player != null) return;
        DefaultLoadControl lc = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(1500, 8000, 700, 1200)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        DefaultRenderersFactory rf = new DefaultRenderersFactory(this).setEnableDecoderFallback(true);
        player = new ExoPlayer.Builder(this, rf).setLoadControl(lc).build();
        player.setVideoSurfaceView(surface);
        player.setVolume(prefs.muted() ? 0f : 1f);
        player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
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
                } else {
                    bufferingSince = 0;
                }
                if (state == Player.STATE_READY) say("");
                if (state == Player.STATE_ENDED) {
                    Diag.log("stream ended: " + label());
                    failSource("the stream ended");
                }
            }
            @Override public void onRenderedFirstFrame() { say(""); }
            @Override public void onPlayerError(PlaybackException e) {
                Diag.log("play error on " + label() + ": " + e.getErrorCodeName() + " " + e.getMessage());
                failSource(e.getErrorCodeName());
            }
        });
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
                    .setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(3000).build()).build();
            return new HlsMediaSource.Factory(ds).createMediaSource(item);
        }
        return new ProgressiveMediaSource.Factory(ds).createMediaSource(MediaItem.fromUri(Uri.parse(s.url)));
    }

    /** Starts the room: looks it up on the phone first when we have no stream addresses yet. */
    private void playRoom(Room r) {
        room = r;
        reResolved = false;
        int gen = ++playGen;
        showInfo();
        if (player == null) return;
        player.stop();
        player.clearMediaItems();
        videoW = videoH = 0;
        if (r.hasStreams()) {
            startSources(gen);
        } else {
            say("Opening @" + r.user + "…");
            resolve(r, gen);
        }
    }

    private void resolve(Room r, int gen) {
        String t = !r.user.isEmpty() ? "@" + r.user : "#" + r.roomId;
        bg.execute(() -> {
            Room fresh = null;
            String why = "";
            try {
                List<Room> got = link.rooms("/room?t=" + Uri.encode(t), 30000);
                if (!got.isEmpty()) fresh = got.get(0);
            } catch (Exception e) { why = e.getMessage(); }
            final Room f = fresh;
            final String w = why;
            main.post(() -> {
                if (gen != playGen || !started) return;
                if (f == null) { skip(phoneProblem(w)); return; }
                if (f.status == 4 || (!f.hasStreams() && !f.isLive())) { skip("@" + r.user + " isn't live now."); return; }
                if (!f.hasStreams()) { skip("TikTok didn't give a stream for @" + r.user + "."); return; }
                copyInto(r, f);
                showInfo();
                startSources(gen);
            });
        });
    }

    private static void copyInto(Room to, Room from) {
        if (!from.roomId.isEmpty()) to.roomId = from.roomId;
        if (!from.user.isEmpty()) to.user = from.user;
        if (!from.nick.isEmpty()) to.nick = from.nick;
        if (!from.title.isEmpty()) to.title = from.title;
        if (from.viewers >= 0) to.viewers = from.viewers;
        to.status = from.status;
        to.streams.clear();
        to.streams.addAll(from.streams);
    }

    private void startSources(int gen) {
        sources = room.sources(prefs.quality());
        sourceIdx = 0;
        if (sources.isEmpty()) { skip("No stream this tablet can play for @" + room.user + "."); return; }
        playSource(gen);
    }

    private void playSource(int gen) {
        if (gen != playGen || player == null) return;
        Room.Source s = sources.get(sourceIdx);
        Diag.log("play @" + room.user + " " + s.label);
        say("Loading @" + room.user + "…");
        player.setPlaybackParameters(PlaybackParameters.DEFAULT);
        player.setMediaSource(mediaFor(s));
        player.prepare();
        player.setPlayWhenReady(true);
        bufferingSince = SystemClock.elapsedRealtime();
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, 1000);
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
            player.stop();
            say("Reconnecting @" + room.user + "…");
            room.streams.clear();
            resolve(room, gen);
        } else {
            skip("@" + room.user + " won't play (" + why + ").");
        }
    }

    /** Every second: catch up if the video drifts behind live, and treat a long stall as a failure. */
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (player == null || room == null) return;
            long ahead = player.getTotalBufferedDuration();
            float speed = player.getPlaybackParameters().speed;
            if (player.getPlaybackState() == Player.STATE_READY) {
                if (ahead > 5000 && speed == 1f) player.setPlaybackParameters(new PlaybackParameters(1.08f));
                else if (ahead < 2000 && speed != 1f) player.setPlaybackParameters(PlaybackParameters.DEFAULT);
                if (ahead > 15000) player.seekTo(player.getBufferedPosition() - 2000);
            }
            if (bufferingSince > 0 && SystemClock.elapsedRealtime() - bufferingSince > STALL_MS) {
                bufferingSince = 0;
                Diag.log("stalled: " + label());
                failSource("it stalled");
            }
            main.postDelayed(this, 1000);
        }
    };

    private void skip(String why) {
        Diag.log("skip: " + why);
        if (room != null) deadUntil.put(room.key(), SystemClock.elapsedRealtime() + 120_000);
        Toast.makeText(this, why, Toast.LENGTH_SHORT).show();
        if (kind.equals("shared") || list.size() <= 1) { say(why + "\nSwipe up for the LIVE feed."); return; }
        step(1);
    }

    // ---------------------------------------------------------------- the list

    private void showInfo() {
        String w;
        switch (kind) {
            case "search": w = "Search: " + query; break;
            case "favorites": w = "Favorites"; break;
            case "shared": w = "From your phone"; break;
            default: w = "LIVE feed";
        }
        if (pos >= 0 && !list.isEmpty()) w += "  ·  " + (pos + 1) + (endOfList ? " of " + list.size() : "");
        where.setText(w);
        if (room == null) { headline.setText(""); title.setText(""); favBtn.setText("☆ Save"); return; }
        headline.setText(room.headline());
        title.setText(room.title);
        favBtn.setText(prefs.favorites().contains(room.user.toLowerCase()) ? "★ Saved" : "☆ Save");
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
        room = null;
        playGen++;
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

    private void fetchMore(int gen, boolean playFirst) {
        if (loadingMore || endOfList) return;
        loadingMore = true;
        String path = kind.equals("search")
                ? "/search?q=" + Uri.encode(query) + "&from=" + list.size() + "&n=8"
                : "/feed?from=" + list.size() + "&n=8";
        bg.execute(() -> {
            List<Room> got = null;
            String why = "";
            try { got = link.rooms(path, 35000); } catch (Exception e) { why = e.getMessage(); }
            final List<Room> g = got;
            final String w = why;
            main.post(() -> {
                if (gen != listGen) return;
                loadingMore = false;
                if (g == null) {
                    if (pendingStep) { pendingStep = false; say(phoneProblem(w)); }
                    if (list.isEmpty()) say(phoneProblem(w) + "\n\nTap ⚙ for settings, or LIVE feed to try again.");
                    return;
                }
                int before = list.size();
                for (Room r : g) addRoom(r);
                if (list.size() == before) endOfList = true;
                if (list.isEmpty()) {
                    say(kind.equals("search") ? "No lives found for “" + query + "”." : "The phone found no lives. TikTok may want a check: open TikLive on the phone.");
                    return;
                }
                showInfo();
                if (playFirst && pos < 0) step(1);
                else if (pendingStep) { pendingStep = false; say(""); step(1); }
            });
        });
    }

    private void addRoom(Room r) {
        if (r.status == 4) return;
        String k = r.user.isEmpty() ? r.key() : "@" + r.user.toLowerCase();
        if (keys.add(k)) list.add(r);
    }

    private void step(int d) {
        if (list.isEmpty()) { if (!kind.equals("favorites")) loadList("feed", ""); return; }
        int n = pos;
        for (int tries = 0; tries < list.size(); tries++) {
            n += d;
            if (n < 0) { Toast.makeText(this, "This is the first one.", Toast.LENGTH_SHORT).show(); return; }
            if (n >= list.size()) {
                if (endOfList) { n = 0; if (list.size() == 1) break; }
                else { say("Finding more lives…"); fetchMore(listGen, false); pendingStep = true; return; }
            }
            Long dead = deadUntil.get(list.get(n).key());
            if (dead == null || dead < SystemClock.elapsedRealtime()) break;
        }
        pos = Math.max(0, Math.min(n, list.size() - 1));
        playRoom(list.get(pos));
        if (!endOfList && list.size() - pos <= 3) fetchMore(listGen, false);
    }

    private boolean pendingStep;

    private String phoneProblem(String why) {
        return "Can't reach the phone at " + link.host() + ".\nIs the TikLive helper on, and is this tablet on the phone's hotspot?"
                + (why == null || why.isEmpty() ? "" : "\n(" + why + ")");
    }

    // ---------------------------------------------------------------- shares from the phone

    private void startShareWatch() {
        if (shareThread != null && shareThread.isAlive()) return;
        shareThread = new Thread(() -> {
            while (started && !Thread.currentThread().isInterrupted()) {
                try {
                    JSONObject o = link.get("/wait?since=" + Math.max(0, shareSeq), 30000);
                    int seq = o.optInt("seq", 0);
                    if (shareSeq < 0) { shareSeq = seq; continue; }      // first answer: only learn where we are
                    if (seq > shareSeq) {
                        shareSeq = seq;
                        JSONObject ro = o.optJSONObject("room");
                        String target = o.optString("target", "");
                        Room r = ro != null ? Room.fromJson(ro) : new Room();
                        if (r.user.isEmpty() && target.startsWith("@")) r.user = target.substring(1);
                        if (r.roomId.isEmpty() && target.startsWith("#")) r.roomId = target.substring(1);
                        main.post(() -> playShared(r));
                    }
                } catch (Exception e) {
                    try { Thread.sleep(5000); } catch (InterruptedException ie) { return; }
                }
            }
        }, "share-watch");
        shareThread.start();
    }

    private void playShared(Room r) {
        if (!started) return;
        Diag.log("share from phone: @" + r.user);
        if (kind.equals("feed") || kind.equals("search")) {
            // Put it next in the current list, so swiping goes on from there.
            int at = Math.max(0, pos + 1);
            list.add(at, r);
            keys.add("@" + r.user.toLowerCase());
            pos = at;
            playRoom(r);
        } else {
            listGen++;
            kind = "shared";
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

    private void askSearch() {
        EditText e = new EditText(this);
        e.setHint("Words, a topic or a @name");
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        int p = Ui.dp(this, 20);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(p, p / 2, p, 0);
        box.addView(e);
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Search lives").setView(box)
                .setPositiveButton("Search", (di, w) -> doSearch(e.getText().toString()))
                .setNegativeButton("Cancel", null).create();
        e.setOnEditorActionListener((v, a, ev) -> { doSearch(e.getText().toString()); d.dismiss(); return true; });
        d.show();
    }

    private void doSearch(String q) {
        q = q.trim();
        if (q.isEmpty()) return;
        if (q.startsWith("@")) {
            Room r = new Room();
            r.user = Prefs.cleanUser(q);
            listGen++;
            kind = "shared";
            list.clear();
            keys.clear();
            list.add(r);
            pos = 0;
            endOfList = true;
            playRoom(r);
            return;
        }
        loadList("search", q);
    }

    private void toggleFavorite() {
        if (room == null || room.user.isEmpty()) return;
        String u = room.user.toLowerCase();
        if (prefs.favorites().contains(u)) {
            prefs.removeFavorite(u);
            Toast.makeText(this, "Removed @" + room.user + " from favorites", Toast.LENGTH_SHORT).show();
        } else {
            prefs.addFavorite(u);
            Toast.makeText(this, "Saved @" + room.user, Toast.LENGTH_SHORT).show();
        }
        showInfo();
    }

    private void showFavorites() {
        List<String> favs = prefs.favorites();
        if (favs.isEmpty()) { loadList("favorites", ""); return; }
        String[] items = new String[favs.size() + 1];
        items[0] = "▶ Swipe through all favorites (offline ones are skipped)";
        for (int i = 0; i < favs.size(); i++) items[i + 1] = "@" + favs.get(i);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Favorites")
                .setItems(items, (d, w) -> {
                    if (w == 0) { loadList("favorites", ""); return; }
                    doSearch("@" + favs.get(w - 1));
                })
                .setNegativeButton("Close", null).show();
    }

    private void showSettings() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        col.setPadding(p, p / 2, p, 0);

        col.addView(Ui.text(this, "Picture quality (lower is smoother)", 15, Color.WHITE));
        int[] qs = {360, 480, 540, 720, 1080, 0};
        String[] names = {"360p", "480p", "540p", "720p", "1080p", "Best"};
        LinearLayout qrow = new LinearLayout(this);
        List<Button> qbtns = new ArrayList<>();
        for (int i = 0; i < qs.length; i++) {
            final int q = qs[i];
            Button b = Ui.pill(this, names[i]);
            qbtns.add(b);
            b.setOnClickListener(v -> {
                prefs.setQuality(q);
                for (int j = 0; j < qbtns.size(); j++) qbtns.get(j).setAlpha(qs[j] == q ? 1f : 0.5f);
                if (room != null && room.hasStreams()) playRoom(room);
            });
            b.setAlpha(prefs.quality() == q ? 1f : 0.5f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(Ui.dp(this, 6));
            qrow.addView(b, lp);
        }
        HorizontalScrollView qs2 = new HorizontalScrollView(this);
        qs2.addView(qrow);
        col.addView(qs2);

        TextView addrLabel = Ui.text(this, "\nPhone address (leave empty to find it by itself). Now: " + link.host(), 15, Color.WHITE);
        col.addView(addrLabel);
        EditText addr = new EditText(this);
        addr.setSingleLine(true);
        addr.setHint("e.g. 192.168.43.1");
        addr.setText(prefs.phoneAddress());
        col.addView(addr);

        Button diag = Ui.button(this, "Show log (tablet and phone)", false);
        Button mode = Ui.button(this, "Use this device as the phone helper", false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 12);
        col.addView(diag, lp);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = Ui.dp(this, 8);
        col.addView(mode, lp2);
        col.addView(Ui.text(this, "\nTikLive " + BuildConfigVersion.name(this), 12, 0xFF999999));

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Settings").setView(sv)
                .setPositiveButton("Done", (di, w) -> prefs.setPhoneAddress(addr.getText().toString()))
                .create();
        diag.setOnClickListener(v -> { prefs.setPhoneAddress(addr.getText().toString()); d.dismiss(); showLog(); });
        mode.setOnClickListener(v -> {
            d.dismiss();
            prefs.setMode("phone");
            startActivity(new Intent(this, MainActivity.class));
            finish();
        });
        d.show();
    }

    private void showLog() {
        TextView t = Ui.text(this, "Asking the phone…", 12, Color.WHITE);
        t.setTextIsSelectable(true);
        int p = Ui.dp(this, 16);
        t.setPadding(p, p, p, p);
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("TikLive log").setView(sv).setPositiveButton("Close", null).show();
        String mine = "TABLET\nphone address: " + link.base() + "\nplaying: " + label() + "\n\n" + Diag.dump();
        bg.execute(() -> {
            String phone;
            try { phone = link.getText("/diag", 8000); } catch (Exception e) { phone = "Couldn't reach the phone: " + e.getMessage(); }
            final String all = mine + "\n\nPHONE\n" + phone;
            main.post(() -> t.setText(all));
        });
    }
}
