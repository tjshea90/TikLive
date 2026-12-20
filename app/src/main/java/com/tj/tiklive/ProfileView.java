package com.tj.tiklive;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Tablet (round 10): accounts and profiles, live or not, as in the TikTok app. Two pages: the accounts a search found
 * (TikTok's own account search, made by the phone's signed-in page) and one creator's profile (picture, name, bio,
 * counts, Favorite, Watch live when live, and a grid of their posts). A post opens full screen: a video plays here in
 * its own small player (the phone fetches the file with its TikTok cookies: /media), a photo post shows its pictures
 * one at a time (tap the sides). Nothing plays behind it (the activity stops the live first). Everything it holds is
 * bounded: 300 accounts, 300 posts, covers in the loader's 4 MB, one picture of at most a million pixels, and the
 * player only while a video is open. Leaving the screen stops the video and the downloads.
 */
final class ProfileView extends FrameLayout {
    interface Listener {
        /** "Watch live" on a profile: play this creator's live. */
        void onWatchLive(String user);
        /** Back from the first page: close this screen (what was under it comes back). */
        void onClose();
        /** ✕ (round 10): close this screen and go to the home screen. */
        void onHome();
        /** Round 14 F21: ✕ held down: close TikLive. */
        default void onCloseApp() { }
        /** The ★ on a profile changed (already saved in Prefs). */
        void onFavorite(String user, boolean added);
    }

    static final int MAX_USERS = 300, MAX_POSTS = 300;

    private final Prefs prefs;
    private final PhoneLink link;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService bg = worker();

    private final TextView title, status;
    private final Button back;
    private final ListView accountsList;
    private final LinearLayout profilePane, header;
    private final GridView grid;
    private CoverLoader covers;
    /**
     * The size avatars are decoded for (round 11 review): the header's 72 dp, also in the accounts list (48 dp). Both use
     * the same picture address and the loader keeps one picture per address, so a list-sized avatar was shown blurred,
     * scaled up, in the header of the profile opened from that list.
     */
    private final int avatarPx;
    /** The header's avatar while a profile shows (its picture is asked again when TikLive comes back). */
    private ImageView headerAv;

    // Accounts page.
    private final List<TikTokWeb.User> users = new ArrayList<>();
    private String usersQ = "";
    private boolean usersMore, usersLoading;
    private int usersGen;
    private final BaseAdapter usersAdapter;

    // Profile page.
    private TikTokWeb.User user;
    private String profileName = "";
    private final List<TikTokWeb.Post> posts = new ArrayList<>();
    private String cursor = "0";
    private boolean postsMore, postsLoading, fromAccounts;
    // Round 12 F25: what a tap on the status line tries again (a failed profile, accounts or posts load); one tap = one ask.
    static final int RETRY_NONE = 0, RETRY_PROFILE = 1, RETRY_USERS = 2, RETRY_POSTS = 3;
    private int retry = RETRY_NONE;
    /** Round 12 F25: the post viewer's Next post asked the phone for more (replaces a test on the viewer's text). */
    private boolean waitingNext;
    private int profileGen;
    private final BaseAdapter postsAdapter;

    // The post viewer.
    private final FrameLayout viewer;
    private final SurfaceView surface;
    private final ImageView photo;
    private final TextView vInfo, vCount;
    private final Button vPrev, vNext;
    private ExoPlayer player;
    private int postIdx = -1, imgIdx;
    private Bitmap shownBitmap;
    /** Bumped by every new post or picture; volatile: a queued picture fetch reads it before it starts. */
    private volatile int viewGen;
    /** How many times the open post video has played in a row (it waits for a tap after {@link #POST_PLAYS}). */
    private int plays;

    ProfileView(Context c, Prefs prefs, PhoneLink link, Listener listener) {
        super(c);
        this.prefs = prefs;
        this.link = link;
        this.listener = listener;
        avatarPx = Ui.dp(c, 72);
        setBackgroundColor(Color.BLACK);
        setClickable(true);                                // the video gestures under it stay quiet

        LinearLayout pageCol = new LinearLayout(c);
        pageCol.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(c, 10);
        pageCol.setPadding(p, Ui.dp(c, 12), p, p);
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        back = Ui.pill(c, "‹", true);
        back.setContentDescription("Back");
        title = Ui.text(c, "", 16, Color.WHITE);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 8), 0);
        Button close = Ui.pill(c, "✕", true);
        close.setContentDescription("Close");
        bar.addView(back);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(close);
        pageCol.addView(bar);
        status = Ui.text(c, "", 13, 0xFFAAAAAA);
        status.setPadding(Ui.dp(c, 2), Ui.dp(c, 6), 0, Ui.dp(c, 6));
        pageCol.addView(status);

        FrameLayout body = new FrameLayout(c);
        pageCol.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        addView(pageCol, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Accounts.
        accountsList = new ListView(c);
        accountsList.setDivider(new android.graphics.drawable.ColorDrawable(0x22FFFFFF));
        accountsList.setDividerHeight(1);
        usersAdapter = new BaseAdapter() {
            @Override public int getCount() { return users.size(); }
            @Override public Object getItem(int i) { return users.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View cv, ViewGroup parent) {
                Row row = cv instanceof Row ? (Row) cv : new Row(parent.getContext());
                row.bind(users.get(i));
                return row;
            }
        };
        accountsList.setAdapter(usersAdapter);
        accountsList.setOnItemClickListener((pa, v, pos, id) -> {
            if (pos >= 0 && pos < users.size()) showProfile(users.get(pos).user, true);
        });
        accountsList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) { }
            @Override public void onScroll(AbsListView v, int first, int vis, int total) {
                if (total > 0 && first + vis >= total - 4 && usersMore && !usersLoading) v.post(() -> loadUsers(false));
            }
        });
        body.addView(accountsList, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Profile: a header, then the posts.
        profilePane = new LinearLayout(c);
        profilePane.setOrientation(LinearLayout.VERTICAL);
        header = new LinearLayout(c);
        header.setOrientation(LinearLayout.VERTICAL);
        profilePane.addView(header);
        grid = new GridView(c);
        grid.setNumColumns(3);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(Ui.dp(c, 3));
        grid.setVerticalSpacing(Ui.dp(c, 3));
        postsAdapter = new BaseAdapter() {
            @Override public int getCount() { return posts.size(); }
            @Override public Object getItem(int i) { return posts.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View cv, ViewGroup parent) {
                Cell cell = cv instanceof Cell ? (Cell) cv : new Cell(parent.getContext());
                // Before the first layout the grid has no width yet: the screen's width stands in for it.
                int gw = grid.getWidth() > 0 ? grid.getWidth() : getResources().getDisplayMetrics().widthPixels;
                int w = Math.max(1, gw / 3);
                ViewGroup.LayoutParams lp = cell.getLayoutParams();
                if (lp == null || lp.height != w * 4 / 3) {      // the same size on most binds: no new params, no re-layout
                    cell.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, w * 4 / 3));
                }
                cell.bind(posts.get(i), w);
                return cell;
            }
        };
        grid.setAdapter(postsAdapter);
        grid.setOnItemClickListener((pa, v, pos, id) -> openPost(pos));
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) { }
            @Override public void onScroll(AbsListView v, int first, int vis, int total) {
                if (total > 0 && first + vis >= total - 6 && postsMore && !postsLoading) v.post(ProfileView.this::loadMorePosts);
            }
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        glp.topMargin = Ui.dp(c, 8);
        profilePane.addView(grid, glp);
        body.addView(profilePane, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // The post viewer, over everything.
        viewer = new FrameLayout(c);
        viewer.setBackgroundColor(Color.BLACK);
        viewer.setClickable(true);
        surface = new SurfaceView(c);
        viewer.addView(surface, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        photo = new ImageView(c);
        photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        viewer.addView(photo, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        vInfo = Ui.text(c, "", 14, Color.WHITE);
        vInfo.setShadowLayer(6, 0, 0, Color.BLACK);
        vInfo.setMaxLines(4);
        vInfo.setEllipsize(TextUtils.TruncateAt.END);
        int vp = Ui.dp(c, 16);
        vInfo.setPadding(vp, vp, vp, Ui.dp(c, 72));
        viewer.addView(vInfo, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        vCount = Ui.text(c, "", 14, Color.WHITE);
        vCount.setShadowLayer(6, 0, 0, Color.BLACK);
        LayoutParams clp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        clp.setMargins(vp, vp + Ui.dp(c, 8), 0, 0);
        viewer.addView(vCount, clp);
        Button vClose = Ui.pill(c, "✕");
        vClose.setContentDescription("Close the post");
        LayoutParams xlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        xlp.setMargins(0, vp, vp, 0);
        viewer.addView(vClose, xlp);
        LinearLayout nav = new LinearLayout(c);
        nav.setGravity(Gravity.CENTER);
        vPrev = Ui.pill(c, "‹ Before");
        vNext = Ui.pill(c, "Next ›");
        Button older = Ui.pill(c, "▲ Post before");
        Button newer = Ui.pill(c, "Next post ▼");
        for (Button b : new Button[]{vPrev, older, newer, vNext}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(Ui.dp(c, 4), 0, Ui.dp(c, 4), 0);
            nav.addView(b, lp);
        }
        LayoutParams nlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        nlp.bottomMargin = vp;
        viewer.addView(nav, nlp);
        viewer.setVisibility(GONE);
        addView(viewer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        back.setOnClickListener(v -> back());
        close.setOnClickListener(v -> listener.onHome());
        vClose.setOnClickListener(v -> listener.onHome());       // ✕ always goes home; Back closes only the post
        // Round 14 F21: holding ✕ closes TikLive from here too (one touch, as ✕ on Browse).
        close.setOnLongClickListener(v -> { listener.onCloseApp(); return true; });
        vClose.setOnLongClickListener(v -> { listener.onCloseApp(); return true; });
        vPrev.setOnClickListener(v -> showImage(imgIdx - 1));
        vNext.setOnClickListener(v -> showImage(imgIdx + 1));
        older.setOnClickListener(v -> { if (postIdx > 0) openPost(postIdx - 1); });
        newer.setOnClickListener(v -> {
            if (postIdx + 1 < posts.size()) openPost(postIdx + 1);
            else if (postsMore) { waitingNext = true; loadMorePosts(); vInfo.setText("Asking the phone for more posts…"); }
        });
        surface.setOnClickListener(v -> {
            if (player == null) return;
            if (player.getPlaybackState() == Player.STATE_ENDED) { plays = 1; player.seekTo(0); player.setPlayWhenReady(true); }
            else player.setPlayWhenReady(!player.getPlayWhenReady());
        });
        photo.setOnClickListener(v -> {});        // taps on the picture itself do nothing (the buttons move)
        status.setOnClickListener(v -> {
            int r = retry;
            if (r == RETRY_NONE) return;
            retry = RETRY_NONE;
            if (covers != null) covers.clearFailed();     // pictures refused a moment ago are asked for again too
            if (r == RETRY_PROFILE) loadProfile();
            else if (r == RETRY_USERS) loadUsers(true);
            else if (r == RETRY_POSTS && user != null) { postsMore = true; cursor = "0"; loadMorePosts(); }
        });
        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitVideo());
        accountsList.setVisibility(GONE);
        profilePane.setVisibility(GONE);
    }

    // ---------------------------------------------------------------- what the activity asks

    /** The accounts TikTok finds for these words (live or not). */
    void showAccounts(String q) {
        closeViewer();
        usersQ = q;
        users.clear();
        usersMore = false;
        fromAccounts = false;
        usersAdapter.notifyDataSetChanged();
        profilePane.setVisibility(GONE);
        accountsList.setVisibility(VISIBLE);
        title.setText("Accounts: " + q);
        back.setVisibility(GONE);
        loadUsers(true);
    }

    /** One creator's profile. {@code fromList}: Back returns to the accounts page. */
    void showProfile(String name, boolean fromList) {
        closeViewer();
        fromAccounts = fromList && accountsList.getVisibility() == VISIBLE;
        profileName = Prefs.cleanUser(name);
        user = null;
        posts.clear();
        cursor = "0";
        postsMore = false;
        postsLoading = false;           // a more-posts answer still on its way belongs to the last profile (review M6)
        postsAdapter.notifyDataSetChanged();
        header.removeAllViews();
        headerAv = null;
        accountsList.setVisibility(GONE);
        profilePane.setVisibility(VISIBLE);
        back.setVisibility(fromAccounts ? VISIBLE : GONE);
        title.setText("@" + profileName);
        loadProfile();
    }

    /** Back: the post viewer closes, then the profile goes back to the accounts, then the screen closes. */
    void back() {
        if (viewer.getVisibility() == VISIBLE) { closeViewer(); return; }
        if (profilePane.getVisibility() == VISIBLE && fromAccounts) {
            profileGen++;
            postsLoading = false;       // its answer is dropped now, so nothing would ever clear it (M6)
            profilePane.setVisibility(GONE);
            accountsList.setVisibility(VISIBLE);
            back.setVisibility(GONE);
            title.setText("Accounts: " + usersQ);
            status.setText(users.isEmpty() ? "" : users.size() + " accounts");
            return;
        }
        listener.onClose();
    }

    /** Stops everything (the screen is closed): the player, the pictures, the requests still on their way. */
    void release() {
        closeViewer();
        if (covers != null) { String st = covers.takeStats(); if (!st.isEmpty()) Diag.log("profile screen " + st); }   // F25
        usersGen++;
        profileGen++;
        usersLoading = false;           // answers still on their way are dropped (M6)
        postsLoading = false;
        if (covers != null) { covers.shutdown(); covers = null; }
        bg.shutdownNow();
        bg = worker();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        // The app left the screen: the video stops (and its phone download with it), pictures stop loading.
        if (visibility != VISIBLE) {
            waitingNext = false;                // round 14 F10: a late "more posts" answer must not start a post off screen
            if (player != null) { stopVideo(); vInfo.setText(postText() + "\n(Stopped. Tap Next post or ✕.)"); }
            // Round 11 (T16): the picture loader goes, as Browse's does: no 4 MB of covers kept in the background. Before,
            // it was only paused, and nothing asked again when TikLive came back, so a cover whose cell was drawn
            // meanwhile, or whose download was waiting, stayed an empty box until it was scrolled away and back.
            if (covers != null) { covers.shutdown(); covers = null; }
        } else if (getVisibility() == VISIBLE) {
            // Back on the screen: the cells shown ask for their pictures again (from the disk cache, no phone needed).
            usersAdapter.notifyDataSetChanged();
            postsAdapter.notifyDataSetChanged();
            if (headerAv != null && user != null) covers().load(user.avatar, headerAv, avatarPx, avatarPx);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    /** One worker thread that ends by itself after 20 idle seconds (nothing lingers while the screen is unused). */
    private static ExecutorService worker() {
        java.util.concurrent.ThreadPoolExecutor t = new java.util.concurrent.ThreadPoolExecutor(1, 1, 20, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>());
        t.allowCoreThreadTimeOut(true);
        return t;
    }

    private CoverLoader covers() {
        if (covers == null) covers = new CoverLoader(getContext().getCacheDir());
        return covers;
    }

    // ---------------------------------------------------------------- talking to the phone

    private void loadUsers(boolean fresh) {
        if (usersLoading && !fresh) return;
        usersLoading = true;
        final int g = ++usersGen;
        final int from = fresh ? 0 : users.size();
        final String q = usersQ;
        retry = RETRY_NONE;
        status.setText(fresh ? "Asking TikTok for accounts… (the phone searches as you)" : "Finding more accounts…");
        bg.execute(() -> {
            String err = "";
            List<TikTokWeb.User> got = new ArrayList<>();
            boolean more = false;
            String why = "";
            try {
                JSONObject o = link.get("/users?q=" + android.net.Uri.encode(q) + "&from=" + from, 40000);
                if (!o.optBoolean("ok")) err = phoneSays(o.optString("error"));
                else {
                    JSONArray a = o.optJSONArray("users");
                    if (a != null) for (int i = 0; i < a.length(); i++) got.add(TikTokWeb.User.fromJson(a.optJSONObject(i)));
                    more = o.optBoolean("more");
                    why = o.optString("why", "");
                }
            } catch (Exception e) { err = "Can't reach the phone (" + e.getMessage() + ")."; }
            final String fe = err, fw = why;
            final boolean fm = more;
            main.post(() -> {
                if (g != usersGen) return;
                usersLoading = false;
                if (!fe.isEmpty()) {
                    usersMore = false;
                    if (users.isEmpty()) retryText(fe, RETRY_USERS); else status.setText(fe);
                    return;
                }
                int before = users.size();
                for (TikTokWeb.User u : got) {
                    boolean dup = false;
                    for (TikTokWeb.User x : users) if (x.user.equalsIgnoreCase(u.user)) { dup = true; break; }
                    if (!dup && users.size() < MAX_USERS) users.add(u);
                }
                usersMore = fm && users.size() > before && users.size() < MAX_USERS;
                usersAdapter.notifyDataSetChanged();
                status.setText(users.isEmpty() ? (fw.isEmpty() ? "No accounts found." : fw)
                        : users.size() + " accounts" + (usersMore ? " · scroll for more" : ""));
            });
        });
    }

    private void loadProfile() {
        final int g = ++profileGen;
        final String name = profileName;
        retry = RETRY_NONE;
        status.setText("Opening @" + name + " on the phone… (about 10 seconds)");
        bg.execute(() -> {
            String err = "";
            TikTokWeb.User u = null;
            List<TikTokWeb.Post> got = new ArrayList<>();
            String cur = "0";
            boolean more = false;
            try {
                JSONObject o = link.get("/profile?u=" + android.net.Uri.encode(name), 40000);
                if (!o.optBoolean("ok")) err = phoneSays(o.optString("error"));
                else {
                    u = TikTokWeb.User.fromJson(o.optJSONObject("user"));
                    readPosts(o, got);
                    cur = o.optString("cursor", "0");
                    more = o.optBoolean("more");
                }
            } catch (Exception e) { err = "Can't reach the phone (" + e.getMessage() + ")."; }
            final String fe = err, fc = cur;
            final TikTokWeb.User fu = u;
            final boolean fm = more;
            main.post(() -> {
                if (g != profileGen) return;
                if (fu == null) { retryText(fe.isEmpty() ? "The phone could not open this profile." : fe, RETRY_PROFILE); return; }
                user = fu;
                if (!fu.user.isEmpty()) profileName = fu.user;
                addPosts(got);
                cursor = fc;
                postsMore = fm;
                drawHeader();
                postStatus();
            });
        });
    }

    private void loadMorePosts() {
        if (postsLoading || !postsMore || user == null) return;
        postsLoading = true;
        final int g = profileGen;
        final String name = profileName, cur = cursor;
        retry = RETRY_NONE;
        status.setText("Finding more posts…");
        bg.execute(() -> {
            String err = "";
            List<TikTokWeb.Post> got = new ArrayList<>();
            String next = cur;
            boolean more = false;
            try {
                JSONObject o = link.get("/videos?u=" + android.net.Uri.encode(name) + "&cursor=" + android.net.Uri.encode(cur), 35000);
                if (!o.optBoolean("ok")) err = phoneSays(o.optString("error"));
                else {
                    readPosts(o, got);
                    next = o.optString("cursor", cur);
                    more = o.optBoolean("more");
                    if (got.isEmpty()) err = o.optString("why", "");
                }
            } catch (Exception e) { err = "Can't reach the phone (" + e.getMessage() + ")."; }
            final String fe = err, fn = next;
            final boolean fm = more;
            main.post(() -> {
                if (g != profileGen) return;
                postsLoading = false;
                int before = posts.size();
                addPosts(got);
                // Nothing new, or the same place again: no more asking by itself (a person can open the profile again).
                postsMore = fm && posts.size() > before && !fn.equals(cur) && posts.size() < MAX_POSTS;
                cursor = fn;
                if (!fe.isEmpty() && posts.size() == before) {
                    if (posts.isEmpty()) retryText(fe, RETRY_POSTS); else status.setText(fe);
                }
                else postStatus();
                boolean wanted = waitingNext;
                waitingNext = false;
                // Round 14 F10: and the window is still on the screen (the view's own flag stays VISIBLE after TikLive left).
                if (wanted && viewer.getVisibility() == VISIBLE && getWindowVisibility() == VISIBLE) {
                    if (postIdx + 1 < posts.size() && posts.size() > before) openPost(postIdx + 1);
                    else vInfo.setText(postText() + "\n(" + (fe.isEmpty() ? "No more posts." : fe) + ")");
                }
            });
        });
    }

    private static void readPosts(JSONObject o, List<TikTokWeb.Post> out) {
        JSONArray a = o.optJSONArray("posts");
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) {
            TikTokWeb.Post p = TikTokWeb.Post.fromJson(a.optJSONObject(i));
            if (!p.id.isEmpty()) out.add(p);
        }
    }

    private void addPosts(List<TikTokWeb.Post> got) {
        for (TikTokWeb.Post p : got) {
            boolean dup = false;
            for (TikTokWeb.Post x : posts) if (x.id.equals(p.id)) { dup = true; break; }
            if (!dup && posts.size() < MAX_POSTS) posts.add(p);
        }
        postsAdapter.notifyDataSetChanged();
    }

    private void postStatus() {
        if (user == null) return;
        if (posts.isEmpty()) {
            status.setText(user.isPrivate ? "This account is private: its posts show only to people it accepted."
                    : user.videos == 0 ? "No posts yet." : "");
            // Round 12 F25: a profile with posts that came without them was a dead end (scrolling needs some): tap to ask.
            if (!user.isPrivate && user.videos != 0) retryText("TikTok sent no posts to the phone (it may want a sign-in or a check on the phone).", RETRY_POSTS);
        } else {
            status.setText(posts.size() + (user.videos > 0 ? " of " + user.videos : "") + " posts" + (postsMore ? " · scroll for more" : ""));
        }
    }

    private void retryText(String msg, int kind) {
        retry = kind;
        status.setText(msg + "\nTap here to try again.");
    }

    private static String phoneSays(String e) {
        if (e != null && e.startsWith("unknown")) return "The phone's TikLive is older than this one: press Update in ⚙ (it updates the phone too).";
        return "The phone says: " + e;
    }

    // ---------------------------------------------------------------- the profile header

    private void drawHeader() {
        Context c = getContext();
        header.removeAllViews();
        headerAv = null;
        if (user == null) return;
        title.setText(user.nick.isEmpty() ? "@" + user.user : user.nick);
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView av = new ImageView(c);
        av.setScaleType(ImageView.ScaleType.CENTER_CROP);
        av.setBackgroundColor(0xFF333333);
        int s = avatarPx;
        top.addView(av, new LinearLayout.LayoutParams(s, s));
        headerAv = av;
        covers().load(user.avatar, av, s, s);
        LinearLayout names = new LinearLayout(c);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setPadding(Ui.dp(c, 12), 0, 0, 0);
        TextView nick = Ui.text(c, (user.nick.isEmpty() ? "@" + user.user : user.nick) + (user.verified ? "  ✓" : ""), 17, Color.WHITE);
        nick.setSingleLine(true);
        nick.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(nick);
        names.addView(Ui.text(c, "@" + user.user + (user.live() ? "   ● LIVE now" : ""), 13, user.live() ? 0xFFFF4D6D : 0xFFBBBBBB));
        names.addView(Ui.text(c, countsLine(user), 13, 0xFFBBBBBB));
        top.addView(names, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(top);
        if (!user.bio.isEmpty()) {
            TextView bio = Ui.text(c, user.bio, 13, 0xFFDDDDDD);
            bio.setMaxLines(3);
            bio.setEllipsize(TextUtils.TruncateAt.END);
            bio.setPadding(0, Ui.dp(c, 6), 0, 0);
            header.addView(bio);
        }
        LinearLayout btns = new LinearLayout(c);
        btns.setPadding(0, Ui.dp(c, 8), 0, 0);
        final String u = user.user;
        Button fav = Ui.pill(c, "", true);
        Runnable favText = () -> fav.setText(prefs.isFavorite(u.toLowerCase(Locale.ROOT)) ? "★ Favorite" : "☆ Add to favorites");
        favText.run();
        fav.setOnClickListener(v -> {
            boolean was = prefs.isFavorite(u.toLowerCase(Locale.ROOT));
            if (was) prefs.removeFavorite(u.toLowerCase(Locale.ROOT)); else prefs.addFavorite(u.toLowerCase(Locale.ROOT));
            favText.run();
            listener.onFavorite(u, !was);
        });
        btns.addView(fav);
        if (user.live()) {
            Button watch = Ui.pill(c, "● Watch live", true);
            Ui.select(watch, true, true);
            watch.setOnClickListener(v -> listener.onWatchLive(u));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(Ui.dp(c, 8));
            btns.addView(watch, lp);
        }
        header.addView(btns);
        String rel = relationText(user.relation);
        if (!rel.isEmpty()) header.addView(Ui.text(c, rel, 12, 0xFF999999));
    }

    /** "12K followers · 300 following · 1.2M likes" (parts TikTok did not give are left out; pure, unit-tested). */
    static String countsLine(TikTokWeb.User u) {
        List<String> parts = new ArrayList<>();
        if (u.followers >= 0) parts.add(TikTokWeb.shortCount(u.followers) + " followers");
        if (u.following >= 0) parts.add(TikTokWeb.shortCount(u.following) + " following");
        if (u.likes >= 0) parts.add(TikTokWeb.shortCount(u.likes) + " likes");
        return String.join(" · ", parts);
    }

    /** What the signed-in phone's TikTok says about following this account ("" when it does not say). */
    static String relationText(int relation) {
        switch (relation) {
            case 1: return "You follow them on TikTok.";
            case 2: return "You follow each other on TikTok.";
            case 4: return "You asked to follow them on TikTok.";
            default: return "";
        }
    }

    // ---------------------------------------------------------------- the post viewer

    private String mediaUrl(TikTokWeb.Post p, String kind, int n) {
        return link.base() + "/media?id=" + android.net.Uri.encode(p.id) + "&k=" + kind + (n >= 0 ? "&n=" + n : "");
    }

    private void openPost(int idx) {
        if (idx < 0 || idx >= posts.size()) return;
        stopVideo();
        postIdx = idx;
        imgIdx = 0;
        viewGen++;
        TikTokWeb.Post p = posts.get(idx);
        viewer.setVisibility(VISIBLE);
        vInfo.setText(postText());
        boolean ph = p.photo();
        vPrev.setVisibility(ph ? VISIBLE : GONE);
        vNext.setVisibility(ph ? VISIBLE : GONE);
        if (ph) { surface.setVisibility(GONE); photo.setVisibility(VISIBLE); showImage(0); }
        else { photo.setVisibility(GONE); clearPhoto(); surface.setVisibility(VISIBLE); playVideo(p); }
    }

    private String postText() {
        if (postIdx < 0 || postIdx >= posts.size()) return "";
        TikTokWeb.Post p = posts.get(postIdx);
        String stats = (p.plays >= 0 ? "▶ " + TikTokWeb.shortCount(p.plays) + "   " : "") + (p.likes >= 0 ? "♥ " + TikTokWeb.shortCount(p.likes) : "");
        return (p.desc.isEmpty() ? "" : p.desc + "\n") + stats;
    }

    /** A post video plays this many times in a row, then waits for a tap (review M7: no endless downloads or screen). */
    static final int POST_PLAYS = 3;

    /**
     * How much of a post video the player keeps behind where it plays: the whole post when it is a minute or shorter
     * (so playing it again reads nothing more through the phone), none for longer ones (memory: the tablet has 128 MB).
     * Pure, unit-tested.
     */
    static int backBufferMs(int durationSec) {
        return durationSec > 0 && durationSec <= 60 ? durationSec * 1000 + 2000 : 0;
    }

    private void playVideo(TikTokWeb.Post p) {
        vCount.setText("Loading the video through the phone…");
        plays = 1;
        if (player == null) {
            // Plays once, then again from what it holds (POST_PLAYS times), never a looping re-download through the
            // phone (ExoPlayer's repeat mode reads the file again on every loop).
            int back = backBufferMs(p.duration);
            ExoPlayer.Builder b = new ExoPlayer.Builder(getContext());
            if (back > 0) b.setLoadControl(new DefaultLoadControl.Builder().setBackBuffer(back, true).build());
            player = b.build();
            // Round 12 F14: as the live player does: a call or another app's sound pauses it, and so do unplugged headphones.
            player.setHandleAudioBecomingNoisy(true);
            player.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder().setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
            player.setVideoSurfaceView(surface);
            player.setVolume(prefs.muted() ? 0f : 1f);
            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY) vCount.setText((postIdx + 1) + " / " + posts.size() + "   (tap to pause)");
                    else if (state == Player.STATE_ENDED && player != null) {
                        if (plays < POST_PLAYS) { plays++; player.seekTo(0); player.setPlayWhenReady(true); }
                        else vCount.setText((postIdx + 1) + " / " + posts.size() + "   (tap to play it again)");
                    }
                }
                // The tablet's screen stays on while a post video plays, and may sleep again once it stops (L10).
                @Override public void onIsPlayingChanged(boolean playing) { surface.setKeepScreenOn(playing); }
                @Override public void onVideoSizeChanged(VideoSize s) {
                    if (s.width > 0 && s.height > 0) { videoW = Math.round(s.width * s.pixelWidthHeightRatio); videoH = s.height; fitVideo(); }
                }
                @Override public void onPlayerError(PlaybackException e) {
                    Diag.log("post video failed: " + e.getErrorCodeName());
                    vCount.setText("This video won't play (" + e.getErrorCodeName() + "). Try Next post.");
                }
            });
        }
        Map<String, String> h = new HashMap<>();
        h.put("X-TL-Key", prefs.tabletKey());          // the phone's /media answers only the TikLive tablet app
        DefaultHttpDataSource.Factory ds = new DefaultHttpDataSource.Factory()
                .setUserAgent(Net.UA)
                .setDefaultRequestProperties(h)
                .setConnectTimeoutMs(10000)
                .setReadTimeoutMs(20000);
        videoW = videoH = 0;
        player.setMediaSource(new ProgressiveMediaSource.Factory(ds).createMediaSource(MediaItem.fromUri(mediaUrl(p, "v", -1))));
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private int videoW, videoH;

    private void fitVideo() {
        int w = viewer.getWidth(), h = viewer.getHeight();
        if (w == 0 || h == 0) return;
        int vw = w, vh = h;
        if (videoW > 0 && videoH > 0) {
            float s = Math.min(w / (float) videoW, h / (float) videoH);
            vw = Math.round(videoW * s);
            vh = Math.round(videoH * s);
        }
        LayoutParams lp = (LayoutParams) surface.getLayoutParams();
        if (lp.width != vw || lp.height != vh) {
            lp.width = vw;
            lp.height = vh;
            lp.gravity = Gravity.CENTER;
            surface.setLayoutParams(lp);
        }
    }

    private void stopVideo() {
        if (player != null) { player.release(); player = null; }
        surface.setKeepScreenOn(false);
    }

    private void closeViewer() {
        waitingNext = false;
        stopVideo();
        viewGen++;
        clearPhoto();
        postIdx = -1;
        viewer.setVisibility(GONE);
    }

    private void clearPhoto() {
        photo.setImageDrawable(null);
        if (shownBitmap != null) { shownBitmap.recycle(); shownBitmap = null; }
    }

    /** Picture {@code i} of the open photo post, fetched through the phone and decoded for this screen (≤1 MP). */
    private void showImage(int i) {
        if (postIdx < 0 || postIdx >= posts.size()) return;
        TikTokWeb.Post p = posts.get(postIdx);
        if (p.images.isEmpty()) return;
        final int n = Math.max(0, Math.min(i, p.images.size() - 1));
        imgIdx = n;
        vCount.setText((n + 1) + " / " + p.images.size() + "   loading…");
        vPrev.setEnabled(n > 0);
        vNext.setEnabled(n + 1 < p.images.size());
        final int g = ++viewGen;
        final String url = mediaUrl(p, "img", n);
        final int wantW = Math.max(1, getWidth()), wantH = Math.max(1, getHeight());
        final String key = prefs.tabletKey();
        bg.execute(() -> {
            if (g != viewGen) return;              // a newer picture was asked for meanwhile: this one is not fetched (L9)
            Bitmap b = null;
            String err = "";
            try { b = fetchBitmap(url, key, wantW, wantH); } catch (Exception e) { err = e.getMessage(); }
            final Bitmap fb = b;
            final String fe = err;
            main.post(() -> {
                if (g != viewGen) { if (fb != null) fb.recycle(); return; }
                // Round 12 F17: the previous picture goes too, so the failed one is never mistaken for it.
                if (fb == null) { clearPhoto(); vCount.setText((n + 1) + " / " + p.images.size() + "   (the phone could not fetch this picture" + (fe == null || fe.isEmpty() ? "" : ": " + fe) + ")"); return; }
                clearPhoto();
                shownBitmap = fb;
                photo.setImageBitmap(fb);
                vCount.setText((n + 1) + " / " + p.images.size());
            });
        });
    }

    /** The most bytes one picture may have (a TikTok photo is well under 1 MB). */
    static final int MAX_PICTURE_BYTES = 8 * 1024 * 1024;

    /** At most 8 MB read; decoded at most screen-sized and at most a million pixels (RGB_565). */
    private static Bitmap fetchBitmap(String url, String key, int wantW, int wantH) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(20000);
            c.setUseCaches(false);
            c.setRequestProperty("X-TL-Key", key);
            int code = c.getResponseCode();
            if (code != 200 && code != 206) throw new IllegalStateException("answer " + code);
            byte[] data;
            try (InputStream in = c.getInputStream()) { data = readCapped(in, c.getContentLengthLong(), MAX_PICTURE_BYTES); }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) throw new IllegalStateException("not a picture");
            int s = CoverLoader.capPixels(o.outWidth, o.outHeight, CoverLoader.sampleSize(o.outWidth, o.outHeight, wantW, wantH));
            if (s < 0) throw new IllegalStateException("too big");
            o.inJustDecodeBounds = false;
            o.inSampleSize = s;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } finally {
            c.disconnect();
        }
    }

    /**
     * All of {@code in}, at most {@code cap} bytes (more throws "too big"). With the length known ({@code len} >= 0) it
     * is read into one array of exactly that size (no doubling buffer and copy: review L9, the tablet has 128 MB);
     * otherwise into a growing buffer, still capped. Pure, unit-tested.
     */
    static byte[] readCapped(InputStream in, long len, int cap) throws java.io.IOException {
        if (len > cap) throw new IllegalStateException("too big");
        if (len >= 0) {
            byte[] data = new byte[(int) len];
            int off = 0;
            while (off < data.length) {
                int k = in.read(data, off, data.length - off);
                if (k < 0) break;
                off += k;
            }
            if (off < data.length) return java.util.Arrays.copyOf(data, off);     // the answer ended early
            return data;
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(64 * 1024);
        byte[] buf = new byte[16384];
        int k;
        while ((k = in.read(buf)) > 0) {
            if (out.size() + k > cap) throw new IllegalStateException("too big");
            out.write(buf, 0, k);
        }
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- rows and cells

    private final class Row extends LinearLayout {
        private final ImageView av;
        private final TextView name, sub;

        Row(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            int p = Ui.dp(c, 8);
            setPadding(p, p, p, p);
            av = new ImageView(c);
            av.setScaleType(ImageView.ScaleType.CENTER_CROP);
            av.setBackgroundColor(0xFF333333);
            int s = Ui.dp(c, 48);
            addView(av, new LayoutParams(s, s));
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(VERTICAL);
            col.setPadding(Ui.dp(c, 10), 0, 0, 0);
            name = Ui.text(c, "", 15, Color.WHITE);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            sub = Ui.text(c, "", 12, 0xFFAAAAAA);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(name);
            col.addView(sub);
            addView(col, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        void bind(TikTokWeb.User u) {
            name.setText((u.nick.isEmpty() ? "@" + u.user : u.nick) + (u.verified ? " ✓" : ""));
            sub.setText(accountLine(u));
            sub.setTextColor(u.live() ? 0xFFFF4D6D : 0xFFAAAAAA);
            covers().load(u.avatar, av, avatarPx, avatarPx);     // the header's size (round 11 review): one picture for both
        }
    }

    /** "@name · 12K followers · ● LIVE" for the accounts list (pure, unit-tested). */
    static String accountLine(TikTokWeb.User u) {
        String t = "@" + u.user;
        if (u.followers >= 0) t += " · " + TikTokWeb.shortCount(u.followers) + " followers";
        if (u.live()) t += " · ● LIVE";
        return t;
    }

    private final class Cell extends FrameLayout {
        private final ImageView img;
        private final TextView stat, pin;

        Cell(Context c) {
            super(c);
            setBackgroundColor(0xFF222222);
            img = new ImageView(c);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(img, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            stat = Ui.text(c, "", 12, Color.WHITE);
            stat.setShadowLayer(5, 0, 0, Color.BLACK);
            LayoutParams slp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
            slp.setMargins(Ui.dp(c, 5), 0, 0, Ui.dp(c, 4));
            addView(stat, slp);
            pin = Ui.text(c, "📌", 12, Color.WHITE);
            LayoutParams plp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            plp.setMargins(Ui.dp(c, 4), Ui.dp(c, 4), 0, 0);
            addView(pin, plp);
        }

        void bind(TikTokWeb.Post p, int widthPx) {
            stat.setText(cellText(p));
            pin.setVisibility(p.pinned ? VISIBLE : GONE);
            covers().load(p.cover, img, widthPx, widthPx * 4 / 3);     // the cell is 3:4
        }
    }

    /** A post cell's line: "📷 5" for a photo post, "▶ 12K" for a video (pure, unit-tested). */
    static String cellText(TikTokWeb.Post p) {
        if (p.photo()) return "📷 " + p.images.size();
        return "▶ " + (p.plays >= 0 ? TikTokWeb.shortCount(p.plays) : "");
    }
}
