package com.tj.tiklive;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.AbsListView;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * Tablet: the Browse screen. A grid of the lives the phone found for the chosen topic (All = TikTok's LIVE feed, or
 * GTA 6 / Cats / Chatting = several TikTok searches merged), most or fewest viewers first, each with its cover picture.
 * Scrolling near the end asks for more by itself. Nothing plays while it is open. It only draws and keeps the list;
 * the activity does the asking and playing.
 */
final class BrowseView extends LinearLayout {
    interface Listener {
        /** A card was tapped: play it, and let the swipe list be {@code shown} (already in the order on screen). */
        void onPick(List<Room> shown, int index);
        void onRefresh();
        void onMore();
        void onClose();
        void onSettings();
        void onHold(Room r);
        /** Another topic was chosen (already saved in Prefs): load its first page. */
        default void onTopic(String id) { }
        /** The "＋" chip: ask for the words of a new topic. */
        default void onAddTopic() { }
        /** A typed topic's chip was held: offer to remove it. */
        default void onHoldTopic(String id) { }
        /** Most / fewest was switched: the phone sorts its whole list, so All asks again. */
        default void onSort() { }
        /** Round 23: "Women" was switched on or off in All: the phone hands out another list. */
        default void onFilter() { }
        /** Round 23: the count line was tapped: the lives found meanwhile, sorted in with the others. */
        default void onMixIn() { }
        /** Round 12 F21: the 🔍 pill (search accounts or lives). */
        default void onSearch() { }
        /** Round 12 F21: the ★ pill (the saved favorites). */
        default void onFavorites() { }
        /** Round 22 F2: a finger scroll came to rest at the end of the grid. */
        default void onBottom() { }
        /** Round 22 F2: the More lives button (Tj asks himself, unlike the automatic {@link #onMore}). */
        default void onMoreTap() { onMore(); }
    }

    private static final String[] FILTERS = {"Hide ♂", "♀ only", "Show all", "♀ first (♂ hidden)", "♀ Women"};

    private final Prefs prefs;
    private final Listener listener;
    private final LinkedHashMap<String, Room> all = new LinkedHashMap<>();
    private final List<Room> shown = new ArrayList<>();
    private int hidden;                                   // live rooms the filter hides (set by rebuild)
    private final TextView info;
    private final Button filterBtn, refreshBtn, moreBtn, sortBtn;
    private final List<Button> topicBtns = new ArrayList<>();
    private final List<String> topicIds = new ArrayList<>();
    private String styledTopic;                   // the chip drawn as chosen (chips are restyled only when it changes)
    // Per topic: how many lives and viewers it had last time (this run only), to put the busiest chips first.
    private final java.util.HashMap<String, Long> topicScore = new java.util.HashMap<>();
    // Each shown room's mark, looked up once per rebuild instead of on every bind while scrolling.
    private final java.util.HashMap<String, Integer> marks = new java.util.HashMap<>();
    // Round 12 F26: live favorites the phone checked one by one (not from the feed), shown in "All" when the feed lacks
    // them; kept apart from the feed's list and its paging, each for 10 minutes after it was last seen live.
    private final LinkedHashMap<String, Room> favRooms = new LinkedHashMap<>();
    private final java.util.HashMap<String, Long> favSeenAt = new java.util.HashMap<>();
    static final long FAV_KEEP_MS = 10 * 60_000L;
    private int favLive;                          // live favorites at the top of the grid now (set by rebuild)
    private Taste taste;                          // round 12 F29: "For you" (set by the activity)
    // Round 13: lives Tj's own TikTok account picked (◉ accounts he follows, ✦ his For You page) or the backup picked (✧),
    // shown in "All" with "For you" and kept 10 minutes after they were last seen; each kind is replaced by its next list.
    private final LinkedHashMap<String, Room> picks = new LinkedHashMap<>();
    private final java.util.HashMap<String, Long> pickSeenAt = new java.util.HashMap<>();
    // Round 14 F7: 15 min, not 10 (the For You page is read every 10 minutes and that read takes up to 50 s, so its
    // picks fell out a moment before each new reading; a failed reading is now retried within a minute).
    static final long PICK_KEEP_MS = 15 * 60_000L;
    private boolean accountSource;               // "For you" from the account (TikTok's order) or the backup (Taste)
    private String sourceLine = "";              // which source Browse uses, said plainly (top line of the info)
    /** Round 12 F19: card colours made once (no float array and colour maths on every bind). */
    private static final int[] PALETTE = palette(12, 0.45f, 0.35f);

    /** {@code n} hues round the colour wheel at this saturation and value, as opaque colours (plain maths: unit-testable). */
    static int[] palette(int n, float sat, float val) {
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            float h = i * 360f / n / 60f, c = val * sat, x = c * (1 - Math.abs(h % 2 - 1)), m = val - c;
            float r, g, b;
            int sector = (int) h;
            if (sector == 0) { r = c; g = x; b = 0; } else if (sector == 1) { r = x; g = c; b = 0; }
            else if (sector == 2) { r = 0; g = c; b = x; } else if (sector == 3) { r = 0; g = x; b = c; }
            else if (sector == 4) { r = x; g = 0; b = c; } else { r = c; g = 0; b = x; }
            out[i] = 0xFF000000 | Math.round((r + m) * 255) << 16 | Math.round((g + m) * 255) << 8 | Math.round((b + m) * 255);
        }
        return out;
    }
    private LinearLayout chips;
    private boolean end;                          // the phone had nothing more: no automatic asking until a reload
    // Pages in a row that added no card the filter shows: up to three more are asked by themselves (a short grid has
    // no scroll to trigger them), then the More button is left to the owner.
    private int emptyPages;
    static final int AUTO_MORE = 3;
    private final BaseAdapter adapter;
    private final GridView grid;
    private CoverLoader covers;
    private boolean loading;
    private String message = "";
    private String note = "";
    /** The cover area's height on a card (150 dp); covers are decoded for this and the column's width (round 11). */
    private final int artH;

    BrowseView(Context c, Prefs prefs, Listener listener) {
        super(c);
        this.prefs = prefs;
        this.listener = listener;
        artH = Ui.dp(c, 150);
        stillsOn = prefs.liveStills();
        setOrientation(VERTICAL);
        setBackgroundColor(Color.BLACK);
        setClickable(true);                       // swallow touches, so the video gestures under it stay quiet
        int p = Ui.dp(c, 10);
        setPadding(p, Ui.dp(c, 12), p, p);

        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(c, "Browse", 16, Color.WHITE);     // 16: the seven buttons fit beside it at 600 px, font 1.2
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        filterBtn = Ui.pill(c, "", true);
        refreshBtn = Ui.pill(c, "⟳", true);
        Button settings = Ui.pill(c, "⚙", true);
        Button close = Ui.pill(c, "✕", true);
        refreshBtn.setContentDescription("Refresh");
        settings.setContentDescription("Settings");
        close.setContentDescription("Close TikLive (the phone helper rests)");
        filterBtn.setContentDescription("Which creators to show");
        sortBtn = Ui.pill(c, "", true);
        sortBtn.setContentDescription("Order of the lives");
        // Round 12 F21 (wish 1): search and favorites from the home screen (they were only on the player's bar).
        Button searchBtn = Ui.pill(c, "🔍", true);
        Button favBtn = Ui.pill(c, "★", true);
        searchBtn.setContentDescription("Search accounts or lives");
        favBtn.setContentDescription("Favorites");
        searchBtn.setOnClickListener(v -> listener.onSearch());
        favBtn.setOnClickListener(v -> listener.onFavorites());
        for (Button b : new Button[]{searchBtn, favBtn, sortBtn, filterBtn, refreshBtn, settings, close}) {
            b.setPadding(Ui.dp(c, 11), 0, Ui.dp(c, 11), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(Ui.dp(c, 6));
            bar.addView(b, lp);
        }
        addView(bar);

        // Second row: the topics, then the order. Scrolls sideways if the tablet is too narrow for all of it.
        chips = new LinearLayout(c);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        buildChips();
        HorizontalScrollView chipScroll = new HorizontalScrollView(c);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setHorizontalFadingEdgeEnabled(true);           // the fade says more topics are off the edge
        chipScroll.setFadingEdgeLength(Ui.dp(c, 24));
        chipScroll.addView(chips);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dp(c, 8);
        addView(chipScroll, clp);

        info = Ui.text(c, "", 13, 0xFFAAAAAA);
        info.setPadding(Ui.dp(c, 2), Ui.dp(c, 6), 0, Ui.dp(c, 6));
        info.setOnClickListener(v -> mixIn());
        addView(info);

        grid = new GridView(c);
        grid.setNumColumns(prefs.browseCols());
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(Ui.dp(c, 6));
        grid.setVerticalSpacing(Ui.dp(c, 8));
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0x33FFFFFF));
        adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public Object getItem(int i) { return shown.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View cv, ViewGroup parent) {
                Cell cell = cv instanceof Cell ? (Cell) cv : new Cell(parent.getContext());
                cell.bind(shown.get(i));
                return cell;
            }
        };
        grid.setAdapter(adapter);
        addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        moreBtn = Ui.button(c, "More lives", false);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = Ui.dp(c, 8);
        addView(moreBtn, mlp);

        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            private int scrollState = SCROLL_STATE_IDLE, prefetchedTo = -1;
            private boolean byFinger;
            @Override public void onScrollStateChanged(AbsListView v, int state) {
                scrollState = state;
                gridScrollState = state;
                if (state == SCROLL_STATE_TOUCH_SCROLL) byFinger = true;
                else if (state == SCROLL_STATE_IDLE && byFinger) { byFinger = false; if (nearBottom()) listener.onBottom(); }
                if (state == SCROLL_STATE_IDLE) prefetchBelow(v.getFirstVisiblePosition() + v.getChildCount());
                // Round 18 (F9): live stills only for cards the grid stopped on, never during a scroll or a fling.
                if (state == SCROLL_STATE_IDLE) scheduleStills();
                else { removeCallbacks(stillsRun); if (thumbs != null) thumbs.cancelQueued(); }
            }
            @Override public void onScroll(AbsListView v, int first, int visible, int total) {
                // Near the end of what is shown: ask the phone for more, as "More lives" would.
                if (nearEnd(first, visible, total) && !loading && !end) {
                    v.post(() -> { if (!loading && !end) listener.onMore(); });   // not from inside a layout pass
                }
                // Round 14 F14: the covers of the next two rows load before they scroll in (not during a fling, whose
                // rows fly past; the stop of a fling does it once).
                if (scrollState != SCROLL_STATE_FLING && visible > 0 && first + visible != prefetchedTo) prefetchBelow(first + visible);
            }
            private void prefetchBelow(int from) {
                prefetchedTo = from;
                if (covers == null) return;
                int cols = Math.max(1, grid.getNumColumns() > 0 ? grid.getNumColumns() : prefs.browseCols());
                int w = coverWidth();
                for (int i = from; i < Math.min(shown.size(), from + 2 * cols); i++) covers.prefetch(shown.get(i).cover, w, artH);
            }
        });
        grid.setOnItemClickListener((parent, v, pos, id) -> listener.onPick(new ArrayList<>(shown), pos));
        grid.setOnItemLongClickListener((parent, v, pos, id) -> {
            if (pos < 0 || pos >= shown.size()) return false;      // the list changed under the finger
            listener.onHold(shown.get(pos));
            return true;
        });
        filterBtn.setOnClickListener(v -> filterMenu());
        refreshBtn.setOnClickListener(v -> listener.onRefresh());
        moreBtn.setOnClickListener(v -> { end = false; listener.onMoreTap(); });
        sortBtn.setOnClickListener(v -> orderMenu());
        settings.setOnClickListener(v -> listener.onSettings());
        close.setOnClickListener(v -> listener.onClose());
        rebuild();
    }

    /** The filter button: pick who to show, the grid size, auto ♀, or mark every shown creator ♀ at once. */
    private void filterMenu() {
        Context c = getContext();
        int f = prefs.browseFilter();
        String[] items = new String[FILTERS.length + 3];
        for (int i = 0; i < FILTERS.length; i++) items[i] = (FILTER_MENU[i] == f ? "● " : "○ ") + FILTER_TEXT[FILTER_MENU[i]];
        items[FILTERS.length] = "Mark all shown as ♀ (" + unmarkedShown().size() + " unmarked)";
        items[FILTERS.length + 1] = (prefs.autoFemale() ? "☑" : "☐") + " Count creators TikTok calls female as ♀";
        items[FILTERS.length + 2] = prefs.browseCols() == 3 ? "Bigger covers (2 columns)" : "More covers (3 columns)";
        new android.app.AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Show")
                .setItems(items, (d, w) -> {
                    if (w < FILTERS.length) {
                        boolean was = womenOnly(), all0 = Topics.ALL.equals(prefs.browseTopic());
                        prefs.setBrowseFilter(FILTER_MENU[w]);
                        rebuild();
                        if (all0 && was != womenOnly()) listener.onFilter();
                        return;
                    }
                    if (w == FILTERS.length) {
                        List<String> u = unmarkedShown();
                        if (!u.isEmpty()) prefs.markAllFemale(u);
                        rebuild();
                    } else if (w == FILTERS.length + 1) {
                        prefs.setAutoFemale(!prefs.autoFemale());
                        rebuild();
                    } else {
                        prefs.setBrowseCols(prefs.browseCols() == 3 ? 2 : 3);
                        grid.setNumColumns(prefs.browseCols());
                        // Kept covers were decoded for the old cell size: bigger cells would show them blurred.
                        if (covers != null) covers.clearMemory();
                        LiveStills.clear();             // round 18 (F9): made for the old card size too
                        adapter.notifyDataSetChanged();
                        scheduleStills();
                    }
                })
                .setNegativeButton("Close", null).show();
    }

    /** Round 12 F23: the order menu (was a most / fewest toggle). */
    static final String[] ORDER_SHORT = {"▼ Most", "▲ Fewest", "◎ TikTok", "✦ For you"};
    private static final String[] ORDER_TEXT = {
            "▼ Most viewers first",
            "▲ Fewest viewers first (smaller streamers)",
            "◎ TikTok's own order (your account's LIVE feed when the phone is signed in)",
            "✦ For you: your TikTok account first (◉ accounts you follow, ✦ your For You page, ◈ lives like the one you "
                    + "watched, then TikTok's order for you); TikLive's learned picks (✧) after those, mixed in when your "
                    + "account's picks are not working well"};

    private void orderMenu() {
        int o = prefs.browseOrder();
        String[] items = new String[ORDER_TEXT.length];
        for (int i = 0; i < items.length; i++) items[i] = (i == o ? "● " : "○ ") + ORDER_TEXT[i];
        new android.app.AlertDialog.Builder(getContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Order")
                .setItems(items, (d, w) -> {
                    if (w == prefs.browseOrder()) return;
                    prefs.setBrowseOrder(w);
                    for (Room r : all.values()) r.batch = 0;          // round 23: a new order sorts the whole list
                    batch = 0;
                    rebuild();
                    listener.onSort();
                })
                .setNegativeButton("Close", null).show();
    }

    private static final String[] FILTER_TEXT = {"Hide creators marked ♂", "Only creators marked ♀", "Show everyone", "♀ first, then the rest (♂ hidden)",
            "Women only: your ♀ marks, women's names and lives found by searching for women (a guess: “Show everyone” has the rest)"};
    /** The menu's order (round 23: Women first, then the others as they were). */
    private static final int[] FILTER_MENU = {Prefs.FILTER_WOMEN, 0, 1, 2, 3};

    /** Round 23: Browse shows only women's lives (Tj: "I just want women"). */
    boolean womenOnly() { return prefs.browseFilter() == Prefs.FILTER_WOMEN; }

    /**
     * Whether the filter shows a live of the topic. "Women" looks for a sign of a woman in All and ♀ Women; in a topic Tj chose
     * (GTA 6, Cats) it only leaves out the ones marked ♂. Pure, unit-tested.
     */
    static boolean passes(int filter, String topic, Room r, int mark) {
        if (filter == Prefs.FILTER_WOMEN && (Topics.ALL.equals(topic) || Topics.WOMEN.equals(topic))) return Women.shown(r, mark);
        return Prefs.visible(filter, mark);
    }

    /** Round 23: the later pages of a list stay below the ones before them, whatever the order inside each. Stable. Pure. */
    static void byBatch(List<Room> l) {
        int max = 0;
        boolean sorted = true;
        for (int i = 0; i < l.size(); i++) {
            int b = l.get(i).batch;
            if (i > 0 && b < l.get(i - 1).batch) sorted = false;
            max = Math.max(max, b);
        }
        if (sorted) return;
        List<List<Room>> by = new ArrayList<>(max + 1);
        for (int i = 0; i <= max; i++) by.add(null);
        for (Room r : l) { if (by.get(r.batch) == null) by.set(r.batch, new ArrayList<>()); by.get(r.batch).add(r); }
        l.clear();
        for (List<Room> b : by) if (b != null) l.addAll(b);
    }

    private List<String> unmarkedShown() {
        List<String> out = new ArrayList<>();
        for (Room r : shown) if (!r.user.isEmpty() && markFor(r) == Prefs.NONE) out.add(r.user);
        return out;
    }

    private int markFor(Room r) {
        Integer m = marks.get(r.user);
        return m != null ? m : prefs.effectiveMark(r);
    }

    /** The topic chips (busiest first, typed ones last) and a "＋" to type a new one. */
    void buildChips() {
        Context c = getContext();
        chips.removeAllViews();
        topicBtns.clear();
        topicIds.clear();
        topicIds.addAll(orderedTopics());
        for (int i = 0; i < topicIds.size(); i++) {
            final String id = topicIds.get(i);
            Button b = Ui.pill(c, Topics.label(id), true);
            b.setContentDescription("Topic: " + Topics.label(id));
            b.setOnClickListener(v -> chooseTopic(id));
            if (Topics.isCustom(id)) b.setOnLongClickListener(v -> { listener.onHoldTopic(id); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.setMarginStart(Ui.dp(c, 6));
            chips.addView(b, lp);
            topicBtns.add(b);
        }
        Button plus = Ui.pill(c, "＋", true);
        plus.setContentDescription("Add a topic");
        plus.setOnClickListener(v -> listener.onAddTopic());
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.setMarginStart(Ui.dp(c, 6));
        chips.addView(plus, plp);
        styledTopic = null;
    }

    /** Built-in topics after All in order of how busy they were (lives, then viewers), typed ones last as added. */
    List<String> orderedTopics() {
        List<String> built = new ArrayList<>(java.util.Arrays.asList(Topics.IDS).subList(1, Topics.IDS.length));
        // Round 14 F27: the topics Tj uses (taps, and lives from them watched 20 s+) first, kept across runs; then busyness.
        final java.util.Map<String, Integer> use = parseUse(prefs.topicUse());
        Collections.sort(built, (a, b) -> {
            int ua = use.containsKey(a) ? use.get(a) : 0, ub = use.containsKey(b) ? use.get(b) : 0;
            return ua != ub ? Integer.compare(ub, ua) : Long.compare(score(b), score(a));     // stable: unknown ones keep their place
        });
        List<String> out = new ArrayList<>();
        out.add(Topics.ALL);
        out.add(Topics.FOLLOWING);                 // right after All: the owner's own lives, never pushed down
        out.addAll(built);
        out.addAll(prefs.customTopics());
        return out;
    }

    private long score(String id) { Long v = topicScore.get(id); return v == null ? 0 : v; }

    /** Round 14 F27: "id=n,..." to a map (a damaged part is skipped). Pure, unit-tested. */
    static java.util.Map<String, Integer> parseUse(String csv) {
        java.util.LinkedHashMap<String, Integer> m = new java.util.LinkedHashMap<>();
        if (csv == null) return m;
        for (String part : csv.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            try { m.put(part.substring(0, eq), Math.max(0, Integer.parseInt(part.substring(eq + 1)))); } catch (NumberFormatException ignored) { }
        }
        return m;
    }

    /** Round 14 F27: {@code csv} with {@code id} counted {@code by} more; every count halves past 200 in all; at most 16 ids. Pure. */
    static String bumpUse(String csv, String id, int by) {
        if (id == null || id.isEmpty() || id.indexOf(',') >= 0 || id.indexOf('=') >= 0) return csv == null ? "" : csv;
        java.util.Map<String, Integer> m = parseUse(csv);
        m.put(id, (m.containsKey(id) ? m.get(id) : 0) + by);
        int total = 0;
        for (int v : m.values()) total += v;
        if (total > 200) for (java.util.Map.Entry<String, Integer> e : m.entrySet()) e.setValue(e.getValue() / 2);
        m.values().removeIf(v -> v <= 0);
        while (m.size() > 16) {                       // the least used goes
            String least = null;
            for (java.util.Map.Entry<String, Integer> e : m.entrySet()) if (!e.getKey().equals(id) && (least == null || e.getValue() < m.get(least))) least = e.getKey();
            m.remove(least);
        }
        StringBuilder b = new StringBuilder();
        for (java.util.Map.Entry<String, Integer> e : m.entrySet()) b.append(b.length() > 0 ? "," : "").append(e.getKey()).append('=').append(e.getValue());
        return b.toString();
    }

    /** A page came that added nothing the filter shows: ask for the next by itself, three times at most in a row. */
    static boolean shouldAskAgain(boolean addedVisible, boolean pageHadLives, boolean end, int emptyPagesSoFar) {
        return !addedVisible && pageHadLives && !end && emptyPagesSoFar < AUTO_MORE;
    }

    /** Records how busy a topic was: viewers × 1000 + lives (people watching count first, the number of lives breaks ties). */
    static long scoreOf(java.util.Collection<Room> rooms) {     // round 12 F18: any collection, so no copy per page
        long views = 0;
        for (Room r : rooms) if (r.viewers > 0) views += r.viewers;
        return Math.min(views, 999_999_999_999L) * 1000L + Math.min(rooms.size(), 999);
    }

    // ---------------------------------------------------------------- what the activity tells it

    /**
     * Round 14 F16: whether the grid is near enough to its end to ask the phone for the next page: about one screen
     * ahead (12 cards: four rows at 3 columns), not 6, so the next page has time to come before the last row shows.
     * Pure, unit-tested.
     */
    static boolean nearEnd(int first, int visible, int total) {
        return total > 0 && visible > 0 && first + visible >= total - 12;
    }

    /** Round 22 F2: the grid shows its end (or nothing at all): the place where a fresh look is wanted. */
    boolean nearBottom() {
        return shown.isEmpty() || nearEnd(grid.getFirstVisiblePosition(), grid.getChildCount(), shown.size());
    }

    /** Shown again: pictures may load (the covers kept while a live played are still there). */
    void onShow() {
        if (covers == null) covers = new CoverLoader(getContext().getCacheDir()); else covers.resume();
        shownNow = true;
        if (stillsOn && thumbs == null) thumbs = new LiveThumbLoader(this::onStill);
        adapter.notifyDataSetChanged();
        scheduleStills();
    }

    /** Hidden behind a live: no new downloads, but the small cover cache stays, so going back to the grid is instant. */
    void onHide() {
        shownNow = false;
        removeCallbacks(stillsRun);
        if (thumbs != null) thumbs.pause();             // round 18 (F9): a live starts: still-making stops now
        LiveThumbDecoder.awaitIdleIfHardware(250);      // only a hardware decoder could meet the player's
        if (covers != null) { logCoverStats(); covers.pause(); }
        else logStillStats();
    }

    // ---------------------------------------------------------------- round 18 (F9/F10): live stills on the cards

    private LiveThumbLoader thumbs;
    private boolean stillsOn, shownNow;
    private int gridScrollState = AbsListView.OnScrollListener.SCROLL_STATE_IDLE;
    private final Runnable stillsRun = this::requestStills;

    /** Asks for stills of the cards on the screen a moment after the grid settled (a later change moves it on). */
    private void scheduleStills() {
        removeCallbacks(stillsRun);
        if (stillsOn && shownNow && gridScrollState == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) postDelayed(stillsRun, 400);
    }

    private void requestStills() {
        if (!stillsOn || !shownNow || thumbs == null || shown.isEmpty()) return;
        if (gridScrollState != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) return;
        int first = Math.max(0, grid.getFirstVisiblePosition()), n = grid.getChildCount();
        if (n <= 0 || first >= shown.size()) return;
        thumbs.request(new ArrayList<>(shown.subList(first, Math.min(shown.size(), first + n))), coverWidth(), artH);
    }

    /** Main thread: a still is ready; the card showing that live (if any is on the screen) shows it. */
    private void onStill(String key) {
        if (!stillsOn) return;
        android.graphics.Bitmap b = LiveStills.get(key);
        if (b == null) return;
        for (int i = 0; i < grid.getChildCount(); i++) {
            View v = grid.getChildAt(i);
            if (v instanceof Cell) ((Cell) v).showStill(key, b);
        }
    }

    /** Settings: live stills on or off. Off: every card goes back to its cover now. */
    void stillsToggled(boolean on) {
        stillsOn = on;
        if (!on) {
            removeCallbacks(stillsRun);
            if (thumbs != null) { logStillStats(); thumbs.shutdown(); thumbs = null; }
            LiveStills.clear();
        } else if (thumbs == null) thumbs = new LiveThumbLoader(this::onStill);
        adapter.notifyDataSetChanged();
        scheduleStills();
    }

    /**
     * Round 18 (F10): a picture copied from the player (the live Tj just watched), cut to the card's shape and size and
     * kept as its still. {@code src} is the caller's (not kept, not recycled here).
     */
    void keepStill(String key, android.graphics.Bitmap src) {
        if (!stillsOn || key == null || src == null) return;
        int w = coverWidth(), h = artH;
        int[] win = LiveThumbDecoder.window(src.getWidth(), src.getHeight(), w, h);
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565);
        new android.graphics.Canvas(b).drawBitmap(src, new android.graphics.Rect(win[0], win[1], win[0] + win[2], win[1] + win[3]),
                new android.graphics.Rect(0, 0, w, h), new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        LiveStills.put(key, b);
        onStill(key);
    }

    private void logStillStats() {
        String st = thumbs == null ? "" : thumbs.takeStats();
        if (!st.isEmpty()) Diag.log(st);
    }

    /** Round 14 F29: how the grid's covers went since the last report (refused ones would point at the phone's relay). */
    private void logCoverStats() {
        String st = covers == null ? "" : covers.takeStats();
        if (!st.isEmpty()) Diag.log("browse " + st);
        logStillStats();
        if (rebuilds > 0) Diag.log(rebuildLine(rebuilds, slowestMs, slowestLives));
        rebuilds = 0;
        slowestMs = 0;
        slowestLives = 0;
    }

    // Round 18 (F4): grid rebuilds since the last report, and the slowest one (decides whether MAX_KEPT may grow).
    private int rebuilds, slowestLives;
    private long slowestMs;

    /** Round 18 (F4): the log line for the grid's rebuild times. Pure, unit-tested. */
    static String rebuildLine(int n, long ms, int lives) {
        return "browse rebuilds: " + n + ", slowest " + ms + " ms at " + lives + " lives";
    }

    /** The app left the screen or memory is short: stop the picture work and give back its memory. */
    void release() {
        shownNow = false;
        removeCallbacks(stillsRun);
        if (covers != null) { logCoverStats(); covers.shutdown(); covers = null; }
        if (thumbs != null) { logStillStats(); thumbs.shutdown(); thumbs = null; }
    }

    /** Memory runs low while the grid shows: drop half the kept covers (and half the live stills). */
    void trimCovers() { if (covers != null) covers.trim(); LiveStills.trim(); }

    boolean isEmpty() { return all.isEmpty(); }

    /**
     * The width covers are decoded for: the column's, at least 130 dp (no allocation: read on every bind). Before the
     * grid's first layout its width is 0 (GridView binds the first card while measuring): the screen's width stands in,
     * as on the profile screen. Round 11 review: covers are now decoded no bigger than the cell, so a card bound then
     * would have kept a 130 dp picture in a ~188 px column (scaled up, blurred). A guard: the grid is normally laid out
     * empty before its first list comes.
     */
    private int coverWidth() {
        int cols = Math.max(1, grid.getNumColumns());
        int gw = grid.getWidth() > 0 ? grid.getWidth() : getResources().getDisplayMetrics().widthPixels;
        return Math.max(Ui.dp(getContext(), 130), gw / cols);
    }

    int shownCount() { return shown.size(); }

    /** The rooms in the order the grid shows them. */
    List<Room> shownRooms() { return new ArrayList<>(shown); }

    void clear() { all.clear(); batch = 0; end = false; emptyPages = 0; newList(); rebuild(); }

    void setTaste(Taste t) { taste = t; }

    private Model model;                          // round 15: the learned model (set by the activity)
    void setModel(Model m) { model = m; }

    /**
     * Round 15 audit: the half-hour part of the model reads one clock per Browse list (a plain redraw never reorders
     * near-equal cards); the activity moves it on a fresh list and when Tj comes back from a live.
     */
    private long sessionNow;
    void touchSession() { sessionNow = android.os.SystemClock.elapsedRealtime(); }

    // Round 15 audit: the cards counted as looked at, and the passed-over cards the model learned from, in this list (a card
    // above every tap counted again on each tap).
    private final java.util.HashSet<String> looked = new java.util.HashSet<>(), paired = new java.util.HashSet<>();
    boolean firstLook(String key) { return looked.add(key); }
    boolean firstPair(String key) { return paired.add(key); }
    private void newList() { looked.clear(); paired.clear(); }

    /** Round 18 (F3): how many lives the phone holds now (Browse "All"; 0 = not known): shown on the count line. */
    private int phoneTotal;
    void setPhoneTotal(int n) {
        if (n == phoneTotal) return;
        phoneTotal = n;
        updateInfo();
    }

    /** The source a card is shown as (its held pick when it has one): what its looks and plays are counted as. */
    int srcFor(Room r) { return Events.srcOf(pickOf(r), r.follow); }

    /**
     * Round 15 audit: cards that sit at the top because of where they come from, not because Tj judged them on this
     * screen (★ favorites, and ◉ follows in For you): passing over them says nothing.
     */
    boolean pinned(Room r) {
        if (isFav(r)) return true;
        return prefs.browseOrder() == Prefs.ORDER_FORYOU && Topics.ALL.equals(prefs.browseTopic()) && Reco.rank(pickOf(r), r.follow) == 0;
    }

    private final Model.Marks gridMarks = new Model.Marks() {
        @Override public int of(Room r) { return markFor(r); }
        @Override public int src(Room r) { return srcFor(r); }
    };

    /** Round 13: which source "For you" uses ({@code account}: the account leads in TikTok's order) and the line saying so. */
    void setSource(boolean account, String line) {
        String l = line == null ? "" : line;
        if (account == accountSource && l.equals(sourceLine)) return;
        accountSource = account;
        sourceLine = l;
        rebuild();
    }

    boolean accountSource() { return accountSource; }

    // Round 15 (S1 R3, N9): the mode and the blend of TikTok's picks with TikLive's (✧), fixed for one Browse session.
    private int mode = Reco.MODE_ACCOUNT;
    private double[] blend;                       // weights of ✦ For You page, ◈ like this, ✧ TikLive (null: no blending)
    private long blendSeed;

    /** The mode and this session's blend weights (from the sources' Thompson samples); redraws keep one order. */
    void setBlend(int mode, double[] weights, long seed) {
        boolean same = this.mode == mode && blendSeed == seed && java.util.Arrays.equals(blend, weights);
        this.mode = mode;
        blend = weights;
        blendSeed = seed;
        // Round 15 audit: only For you with the account uses the blend; other orders need no redraw.
        if (!same && accountSource && prefs.browseOrder() == Prefs.ORDER_FORYOU) rebuild();
    }

    int mode() { return mode; }
    String sourceLine() { return sourceLine; }

    /**
     * Round 13: the lives of one pick kind ({@link Room#PICK_FOLLOWING}, PICK_FYP, PICK_BACKUP), replacing that kind's
     * earlier ones; any older than {@link #PICK_KEEP_MS} go too.
     */
    void mergePicks(List<Room> rooms, int kind, long now) { mergePicks(rooms, kind, now, true); }

    /** {@link #mergePicks}; {@code redraw} false when the caller merges more kinds and redraws once (round 15 audit). */
    void mergePicks(List<Room> rooms, int kind, long now, boolean redraw) { mergePicks(rooms, kind, now, redraw, true); }

    /**
     * {@link #mergePicks}; {@code replace} false only adds and refreshes (second review T1: /picks brings the few followed
     * creators it happened to look up, which must not drop the ◉ lives /following merged a moment before).
     */
    void mergePicks(List<Room> rooms, int kind, long now, boolean redraw, boolean replace) {
        java.util.HashSet<String> keep = new java.util.HashSet<>();
        for (Room r : rooms) {
            if (r == null || r.user.isEmpty() || !r.isLive()) continue;
            String k = PlayerActivity.keyOf(r);
            // Round 15 audit: a weaker kind never takes a live a stronger one holds (✦ stays ✦ when ◈ or ✧ also has it);
            // that kind's own merge decides when it goes.
            Room old = picks.get(k);
            Long at = pickSeenAt.get(k);
            if (old != null && old.pick != kind && at != null && now - at <= PICK_KEEP_MS
                    && Reco.rank(old.pick, 0) < Reco.rank(kind, 0)) continue;
            r.pick = kind;
            keep.add(k);
            picks.put(k, r);
            pickSeenAt.put(k, now);
        }
        java.util.Iterator<java.util.Map.Entry<String, Room>> it = picks.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, Room> e = it.next();
            Long at = pickSeenAt.get(e.getKey());
            if ((replace && e.getValue().pick == kind && !keep.contains(e.getKey())) || at == null || now - at > PICK_KEEP_MS) {
                pickSeenAt.remove(e.getKey());
                it.remove();
            }
        }
        if (redraw) rebuild();
    }

    /** Round 13: drops one pick kind (another source took over). No redraw when there were none. */
    void clearPicks(int kind) {
        boolean any = false;
        java.util.Iterator<java.util.Map.Entry<String, Room>> it = picks.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, Room> e = it.next();
            if (e.getValue().pick == kind) { pickSeenAt.remove(e.getKey()); it.remove(); any = true; }
        }
        if (any) rebuild();
    }

    /** How many lives of a pick kind are held (for the log). */
    int pickCount(int kind) {
        int n = 0;
        for (Room r : picks.values()) if (r.pick == kind) n++;
        return n;
    }

    /** The live favorites' titles the grid knows (the backup learns their words). */
    List<String> favoriteTitles() {
        List<String> out = new ArrayList<>();
        for (Room r : favRooms.values()) out.add(r.title + " " + r.nick);
        return out;
    }

    /** Why the account recommends a live: the held pick for its key, else what the phone said on it. */
    private int pickOf(Room r) {
        Room p = picks.isEmpty() ? null : picks.get(PlayerActivity.keyOf(r));
        return p != null ? p.pick : r.pick;
    }

    /**
     * Round 12 F26: live favorites the phone checked one by one. They show in "All" when the feed has not brought them
     * (with the ★ and at the top), and are kept 10 minutes after they were last seen live. Never part of the paging.
     */
    void mergeFavorites(List<Room> rooms, java.util.Collection<String> checked, long now) {
        // A favorite checked just now and not live any more leaves at once (not after the 10 minutes).
        java.util.HashSet<String> liveNow = new java.util.HashSet<>();
        for (Room r : rooms) if (r != null && r.isLive()) liveNow.add(r.user.toLowerCase(Locale.ROOT));
        if (checked != null) {
            java.util.Iterator<java.util.Map.Entry<String, Room>> ri = favRooms.entrySet().iterator();
            while (ri.hasNext()) {
                java.util.Map.Entry<String, Room> e = ri.next();
                String u = e.getValue().user.toLowerCase(Locale.ROOT);
                if (checked.contains(u) && !liveNow.contains(u)) { favSeenAt.remove(e.getKey()); ri.remove(); }
            }
        }
        for (Room r : rooms) {
            if (r == null || r.user.isEmpty() || !r.isLive()) continue;
            String k = PlayerActivity.keyOf(r);
            favRooms.put(k, r);
            favSeenAt.put(k, now);
        }
        java.util.Iterator<java.util.Map.Entry<String, Long>> it = favSeenAt.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, Long> e = it.next();
            if (now - e.getValue() > FAV_KEEP_MS || !prefs.isFavorite(favRooms.get(e.getKey()).user.toLowerCase(Locale.ROOT))) {
                favRooms.remove(e.getKey());
                it.remove();
            }
        }
        rebuild();
    }

    /** The phone had no more lives for this topic: stop asking by itself (the More button still asks). */
    void setEnd(boolean e) { end = e; }

    /** Round 14 F22: whether the grid stopped asking for more (an empty page or a failure). */
    boolean isEnd() { return end; }

    /** Round 14 F22: the most lives the grid keeps in one list. */
    static final int MAX_KEPT = 2000;

    /** Removes the oldest entries past {@code max}, keeping {@code keep} (may be null). Pure, unit-tested. */
    static void trimOldest(LinkedHashMap<String, Room> m, int max, String keep) {
        java.util.Iterator<String> it = m.keySet().iterator();
        while (m.size() > max && it.hasNext()) {
            String k = it.next();
            if (!k.equals(keep)) it.remove();
        }
    }

    private void chooseTopic(String id) {
        if (id.equals(prefs.browseTopic())) return;
        prefs.setBrowseTopic(id);
        phoneTotal = 0;                                // round 18 (F3): the next All list says it again
        infoLines(false);
        if (!Topics.ALL.equals(id)) prefs.setTopicUse(bumpUse(prefs.topicUse(), id, 1));     // round 14 F27
        note = "";
        all.clear();
        batch = 0;
        end = false;
        emptyPages = 0;
        newList();
        rebuild();
        listener.onTopic(id);
    }

    /** A reload: the new first page replaces the old list, and the card at the top of the screen stays there if it is still live. */
    void replaceAll(List<Room> rooms) {
        sortedTotal = phoneTotal;
        infoLines(false);
        all.clear();
        batch = 0;
        end = false;
        emptyPages = 0;
        for (Room r : rooms) all.put(PlayerActivity.keyOf(r), r);
        firstTop = maxViewers(rooms);                 // Round 16 (F17 f)
        topicScore.put(prefs.browseTopic(), scoreOf(rooms));
        touchSession();
        newList();
        rebuild();                                    // keeps the card at the top of the screen (round 15 audit: in rebuild)
        // Round 12 F11: a first page the filter hides completely left a grid with nothing to scroll, so nothing asked
        // for more; it now asks by itself, as a later empty page does (three at most, then the More button).
        if (shouldAskAgain(!shown.isEmpty(), !rooms.isEmpty(), end, 0)) {
            emptyPages = 1;
            post(() -> { if (!loading && !end) listener.onMore(); });
        }
    }

    /** Adds a later page. True when Tj sees more by it (a full grid swaps its oldest lives for the new ones). */
    boolean addAll(List<Room> rooms) {
        // New lives sort in among the old ones: keep the card at the top of the screen where it is, not its row number.
        int first = grid.getFirstVisiblePosition();
        // Round 16 (R9-12): the top card is kept from the trim at the very top of the grid too (first == 0).
        String topKey = first >= 0 && first < shown.size() ? PlayerActivity.keyOf(shown.get(first)) : null;
        int before = shown.size();
        boolean fresh = false;
        batch++;                                      // round 23: this page's lives go below the ones before
        final boolean pickShown = prefs.browseOrder() == Prefs.ORDER_FORYOU && Topics.ALL.equals(prefs.browseTopic());
        for (Room r : rooms) {                        // a newer copy replaces the older (fresh stream addresses), in its page
            Room old = all.put(PlayerActivity.keyOf(r), r);
            // One already on the grid as a pick stays where it is.
            r.batch = old != null ? old.batch : pickShown && picks.containsKey(PlayerActivity.keyOf(r)) ? 0 : batch;
            if (old == null) fresh = true;
        }
        // Round 14 F22: an endless list stays bounded on the 2 GB tablet: past MAX_KEPT the oldest kept lives go first
        // (never the card at the top of the screen). About 2-3 MB at most.
        boolean full = all.size() > MAX_KEPT;
        trimOldest(all, MAX_KEPT, topKey);
        String topic = prefs.browseTopic();
        topicScore.put(topic, Math.max(score(topic), scoreOf(all.values())));
        rebuild();                                    // keeps the card at the top of the screen
        if (shouldAskAgain(shown.size() > before, !rooms.isEmpty(), end, emptyPages)) {
            emptyPages++;
            post(() -> { if (!loading && !end) listener.onMore(); });
        } else if (shown.size() > before) emptyPages = 0;
        return shown.size() > before || full && fresh;
    }

    void setLoading(boolean on, String text) {
        loading = on;
        message = text == null ? "" : text;
        refreshBtn.setEnabled(!on);
        moreBtn.setEnabled(!on);
        moreBtn.setText(on ? "Loading…" : "More lives");
        updateInfo();
    }

    private int batch;                                // round 23: later pages added to the list so far
    private String rebuiltTopic = "";

    /**
     * Draws again after a mark or a filter changed. Round 15 audit: the card at the top of the screen stays there when it
     * is still shown (merges of picks come every minute and used to shift the grid under the finger); not on a topic change.
     */
    void rebuild() {
        int first = grid.getFirstVisiblePosition();
        String topic0 = prefs.browseTopic();
        String topKey = first > 0 && first < shown.size() && topic0.equals(rebuiltTopic) ? PlayerActivity.keyOf(shown.get(first)) : null;
        android.view.View c0 = grid.getChildAt(0);
        int topPx = c0 == null ? 0 : c0.getTop();       // second review T9: the same pixel offset, not a jump of up to a row
        rebuiltTopic = topic0;
        scheduleStills();                               // round 18 (F9): cards may have changed under a still grid
        long t0 = android.os.SystemClock.elapsedRealtime();
        try {
            rebuildNow();
        } finally {
            // Round 18 (F4): how long the filter/sort/variety pass takes on the UI thread (logged once per hide, see logCoverStats).
            long ms = android.os.SystemClock.elapsedRealtime() - t0;
            rebuilds++;
            if (ms >= slowestMs) { slowestMs = ms; slowestLives = all.size(); }
        }
        if (topKey != null && (first >= shown.size() || !topKey.equals(PlayerActivity.keyOf(shown.get(first))))) {
            for (int i = 0; i < shown.size(); i++) {
                if (topKey.equals(PlayerActivity.keyOf(shown.get(i)))) { grid.setSelectionFromTop(i, topPx); break; }
            }
        }
    }

    private void rebuildNow() {
        shown.clear();
        int f = prefs.browseFilter();
        if (f < 0 || f >= FILTERS.length) f = 0;
        hidden = 0;
        marks.clear();
        // Round 12 F19: settings read once per rebuild, each creator's own mark looked up once (it was three lookups).
        boolean autoOn = prefs.autoFemale();
        final String topicNow = prefs.browseTopic();
        final boolean forYou = prefs.browseOrder() == Prefs.ORDER_FORYOU;
        java.util.HashMap<String, Integer> own = new java.util.HashMap<>();
        // Round 12 F22 (wish 1): live favorites go first, with a ★, whatever the filter (the owner chose them).
        List<Room> favTop = new ArrayList<>();
        java.util.HashSet<String> favUsers = new java.util.HashSet<>();
        List<Room> rooms = new ArrayList<>(all.values());
        if (Topics.ALL.equals(prefs.browseTopic())) {                   // F26: checked favorites the feed lacks
            for (java.util.Map.Entry<String, Room> e : favRooms.entrySet()) if (!all.containsKey(e.getKey())) rooms.add(e.getValue());
            // Round 13: "For you" adds the account's (or the backup's) picks the feed has not brought.
            if (prefs.browseOrder() == Prefs.ORDER_FORYOU) {
                long now = android.os.SystemClock.elapsedRealtime();
                for (java.util.Map.Entry<String, Room> e : picks.entrySet()) {
                    Long at = pickSeenAt.get(e.getKey());
                    if (at == null || now - at > PICK_KEEP_MS) continue;     // review M3: likely ended by now
                    if (!all.containsKey(e.getKey()) && !favRooms.containsKey(e.getKey())) rooms.add(e.getValue());
                }
            }
        }
        int gf = 0, gm = 0;
        for (Room r : rooms) {
            if (!r.isLive()) continue;                       // ended lives are not "hidden by the filter"
            if (r.gender == 2) gf++; else if (r.gender == 1) gm++;      // Round 16 (F11, R1-20): how often TikTok says
            int o = r.user.isEmpty() ? Prefs.NONE : prefs.markOf(r.user);
            int m = prefs.effectiveMark(r, o, autoOn);
            if (!r.user.isEmpty()) { marks.put(r.user, m); own.put(r.user, o); }
            // Round 23: an account Tj follows or a pick of his For You page belongs to the top, whichever page brought it.
            if (r.batch > 0 && forYou && Reco.rank(pickOf(r), r.follow) <= 1) r.batch = 0;
            if (isFav(r)) {
                if (favUsers.add(r.user.toLowerCase(Locale.ROOT))) favTop.add(r);    // one card per favorite
                continue;
            }
            // Round 14 F28: "Not interested" creators are not shown (counted with the hidden ones).
            if (!r.user.isEmpty() && prefs.isHidden(r.user)) { hidden++; continue; }
            if (passes(f, topicNow, r, m)) shown.add(r); else hidden++;
        }
        genderF = gf;
        genderM = gm;
        liveCount = rooms.size();
        int order = prefs.browseOrder();
        if (f == 3) sortFor(shown, order);
        sortFor(favTop, order);
        guessOn = prefs.guessFemale();
        guessAgree = guessMarked = 0;
        if (guessOn) {
            // How often the guess agrees with the owner's own marks, over the lives in the grid (shown in Settings).
            for (Room r : all.values()) {
                Integer m = r.user.isEmpty() ? null : marks.get(r.user);
                Integer o = r.user.isEmpty() ? null : own.get(r.user);
                if (m == null || m == Prefs.NONE || o == null || o == Prefs.NONE) continue;    // auto ♀ is not the owner's
                guessMarked++;
                if ((m == Prefs.FEMALE) == r.femaleGuess()) guessAgree++;
            }
        }
        if (f == 3) {                                        // female first: marked ones on top, each group keeps the viewer order
            List<Room> top = new ArrayList<>(), guessed = new ArrayList<>(), rest = new ArrayList<>();
            for (Room r : shown) {
                int m = markFor(r);
                (m == Prefs.FEMALE ? top : guessOn && m == Prefs.NONE && r.femaleGuess() ? guessed : rest).add(r);
            }
            shown.clear();
            shown.addAll(top);
            shown.addAll(guessed);
            shown.addAll(rest);
        } else {
            // Round 23: lives found later come after the ones Tj has seen (they sorted in among them, mostly above the screen, so
            // scrolling on looked as if nothing new came). Each page is sorted by itself, so a later one never reorders the cards
            // before it. ⟳ or a tap on the count line sorts the whole list anew.
            byBatch(shown);
            List<Room> in = new ArrayList<>(shown);
            shown.clear();
            for (int i = 0, j; i < in.size(); i = j) {
                for (j = i; j < in.size() && in.get(j).batch == in.get(i).batch; ) j++;
                List<Room> part = new ArrayList<>(in.subList(i, j));
                sortFor(part, order);
                // The surer women first (a mark, a name), then the rest; an order by viewers stays one.
                if (f == Prefs.FILTER_WOMEN && order == Prefs.ORDER_FORYOU && (Topics.ALL.equals(topicNow) || Topics.WOMEN.equals(topicNow))) {
                    List<Room> sure = new ArrayList<>(), rest = new ArrayList<>();
                    for (Room r : part) (r.follow > 0 || Women.sign(r, markFor(r)) == Women.STRONG ? sure : rest).add(r);
                    part = sure;
                    part.addAll(rest);
                }
                shown.addAll(part);
            }
        }
        shown.addAll(0, favTop);
        favLive = favTop.size();
        filterBtn.setText(FILTERS[f]);
        sortBtn.setText(ORDER_SHORT[order]);
        String topic = prefs.browseTopic();
        if (!topic.equals(styledTopic)) {
            styledTopic = topic;
            for (int i = 0; i < topicBtns.size(); i++) Ui.select(topicBtns.get(i), topicIds.get(i).equals(topic), true);
        }
        adapter.notifyDataSetChanged();
        updateInfo();
    }

    private int genderF, genderM, liveCount;
    private long firstTop = -1;

    static long maxViewers(java.util.Collection<Room> l) { long m = -1; for (Room r : l) if (r.viewers > m) m = r.viewers; return m; }

    /** Round 16 (F17 f, W2): the most-watched live the grid holds against the first page's (does paging find bigger ones?). */
    String topLine() { return "top viewers: " + maxViewers(all.values()) + " in the grid of " + all.size() + ", first page's top " + firstTop; }
    /** Round 16 (F11): the last rebuild's lives that TikTok called female / male, of all lives, for the log. */
    String genderLine() { return "TikTok's gender on the grid's lives: ♀ " + genderF + ", ♂ " + genderM + " of " + liveCount; }

    private boolean isFav(Room r) { return !r.user.isEmpty() && prefs.isFavorite(r.user.toLowerCase(Locale.ROOT)); }

    /** Round 12 F23: the grid's order (stable sorts: equal ones keep TikTok's order). */
    private void sortFor(List<Room> l, int order) {
        switch (order) {
            case Prefs.ORDER_FEWEST: Collections.sort(l, Room.BY_FEWEST); break;
            case Prefs.ORDER_TIKTOK: break;                              // as the phone handed them over
            case Prefs.ORDER_FORYOU: {
                // Round 13: the account leads (TikTok's own order is its algorithm's: kept as it came); only the backup
                // re-ranks with what TikLive learned. Then, stable: ◉ followed, ✦ For You page, ✧ backup picks, the rest.
                // Round 14 F24 (Tj: lists that "fill with live feed types that I am interested in"): with the account too,
                // when "tune" is on (default): the stable sort only re-orders lives among equals of the account's bands
                // below; ◉ follows and ✦ For You page stay on top.
                // Round 15 (N8): the learned model, once it has a few examples (with variety and a little exploration);
                // until then the round-12 order by watched creators and their words.
                // Nothing watched yet (Taste empty): the model's day-one seeds (GTA 6, cats, women, smaller streamers) order it.
                boolean tuned = !accountSource || prefs.tuneForYou() || mode == Reco.MODE_BLENDED;     // audit: blended orders ✧ too
                if (model != null && (model.trained() || taste == null || taste.isEmpty()) && tuned) {
                    if (sessionNow == 0) touchSession();
                    model.sort(l, gridMarks, Model.hourNow(), sessionNow, Model.today());
                } else if (taste != null && !taste.isEmpty() && (!accountSource || prefs.tuneForYou())) {
                    List<String> favTitles = new ArrayList<>();
                    for (Room r : favRooms.values()) favTitles.add(r.title);
                    taste.sort(l, taste.topWords(5, favTitles));
                }
                if (l.size() > 1) {
                    java.util.IdentityHashMap<Room, Integer> rk = new java.util.IdentityHashMap<>();
                    // The backup's own picks (✧) are not a group of their own: they mix with the rest by what was learned
                    // (review: a search hit must not go above the creators Tj watched most).
                    for (Room r : l) { int k = Reco.rank(pickOf(r), r.follow); rk.put(r, !accountSource && k == Reco.RANK_BACKUP ? Reco.RANK_REST : k); }
                    Collections.sort(l, (a, b) -> Integer.compare(rk.get(a), rk.get(b)));
                    // Round 15 (S1 R3): with the account (or blended), the lives below ◉ come from ✦, ◈ and ✧ in turn, by
                    // weights learned from what Tj watched well from each (one draw per Browse session: no reshuffle).
                    // Round 15 audit: in ACCOUNT mode only ✦ and ◈ (the account's own picks) are mixed; ✧ follow them, as the
                    // screens say ("your TikTok account first"). BLENDED mixes all three.
                    if (accountSource && blend != null) {
                        List<Room> fol = new ArrayList<>(), rest = new ArrayList<>();
                        List<List<Room>> groups = new ArrayList<>();
                        for (int g = 0; g < 3; g++) groups.add(new ArrayList<>());
                        for (Room r : l) {
                            int k = rk.get(r);
                            if (k == 0) fol.add(r);
                            else if (k >= 1 && k <= Reco.RANK_BACKUP) groups.get(k - 1).add(r);
                            else rest.add(r);
                        }
                        List<Room> backup = null;
                        if (mode != Reco.MODE_BLENDED) { backup = groups.get(2); groups.set(2, new ArrayList<>()); }
                        l.clear();
                        l.addAll(fol);
                        l.addAll(Reco.interleave(groups, blend, new java.util.Random(blendSeed)));
                        if (backup != null) l.addAll(backup);
                        l.addAll(rest);
                    }
                }
                break;
            }
            default: Collections.sort(l, Room.BY_VIEWERS);
        }
    }

    /** A line under the count: for example that the lives came from the LIVE feed. Cleared by the next topic. */
    void setNote(String n) { note = n == null ? "" : n; updateInfo(); }

    /**
     * Says what the grid really is: the lives found so far (TikTok never gives a full list), how many the filter
     * hides, and that the order is over those seen, not over all of TikTok.
     */
    private void updateInfo() {
        infoLines(true);
        if (!message.isEmpty()) { info.setText(message); return; }
        String src = Topics.ALL.equals(prefs.browseTopic()) && !sourceLine.isEmpty() ? sourceLine + tunedNote() + "\n" : "";
        int phoneN = Topics.ALL.equals(prefs.browseTopic()) ? phoneTotal : 0;
        info.setText(src + infoText(shown.size(), hidden, orderLabel(prefs.browseOrder()), Topics.label(prefs.browseTopic()), loading, note, looking, favLive, phoneN, searching, canMix()));
    }

    private int infoMin;
    /**
     * Round 23: the line's height only grows within a list ({@code keep}; false: it starts afresh). The searched word changes
     * every few seconds, and a line more or less moved the whole grid under the finger.
     */
    private void infoLines(boolean keep) {
        if (!keep) { infoMin = 0; info.setMinHeight(0); return; }
        if (!shown.isEmpty() && info.getHeight() > infoMin) { infoMin = info.getHeight(); info.setMinHeight(infoMin); }
    }

    /** Round 23: the word the phone's background search asks TikTok now ("" when it does not run). */
    void setSearching(String word) {
        String w = word == null ? "" : word;
        if (w.equals(searching)) return;
        searching = w;
        updateInfo();
    }

    private String searching = "";

    /** Round 23: the phone holds a good many lives past the grid: a tap on the count line sorts them in with the others. */
    private boolean canMix() { return Topics.ALL.equals(prefs.browseTopic()) && !all.isEmpty() && phoneTotal - Math.max(all.size(), sortedTotal) >= MIX_MIN; }
    private int sortedTotal;                          // how many the phone held when this list was handed out
    static final int MIX_MIN = 20;
    private void mixIn() {
        if (loading || !canMix()) return;
        grid.setSelection(0);
        listener.onMixIn();
    }

    /** Round 23: when a finger was last on Browse (elapsedRealtime): the list is only sorted anew by itself when it rests. */
    private long touchedAt = -60_000;
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        touchedAt = android.os.SystemClock.elapsedRealtime();
        return super.dispatchTouchEvent(e);
    }

    /** At the very top, with no finger on it for a while. */
    boolean restsAtTop() {
        return grid.getFirstVisiblePosition() == 0 && (grid.getChildCount() == 0 || grid.getChildAt(0).getTop() >= grid.getPaddingTop())
                && android.os.SystemClock.elapsedRealtime() - touchedAt > REST_MS;
    }
    static final long REST_MS = 12_000;

    /** Round 14 F24/F25: what TikLive's learning adds to the account's "For you" ("" when nothing). */
    private String tunedNote() {
        if (prefs.browseOrder() != Prefs.ORDER_FORYOU || !accountSource || !prefs.tuneForYou() || taste == null || taste.isEmpty()) return "";
        int learned = pickCount(Room.PICK_BACKUP);
        return learned > 0 ? " ✧ " + learned + " learned." : "";       // round 15 audit: the mode line already says the rest
    }

    /** The phone is still looking for lives (Browse "All"): the count line says so. */
    void setLooking(boolean on) {
        if (looking == on) return;
        looking = on;
        updateInfo();
    }

    private boolean looking;
    private boolean guessOn;
    private int guessAgree, guessMarked;

    /** "The name guess agreed with your marks on A of B": for Settings ("" when off or nothing marked is in the grid). */
    String guessStat() {
        if (!guessOn) return "";
        if (guessMarked == 0) return "No creator you marked is in the grid now, so the guess cannot be checked yet.";
        return "The name guess agrees with your own marks on " + guessAgree + " of " + guessMarked + " marked creators in the grid ("
                + (guessAgree * 100 / guessMarked) + "%).";
    }

    /** Index of the first card on the screen (an automatic reload only happens near the top). */
    int firstVisible() { return grid.getFirstVisiblePosition(); }

    static String infoText(int shownN, int hiddenN, boolean fewest, String topic, boolean loading, String note) {
        return infoText(shownN, hiddenN, fewest, topic, loading, note, false);
    }

    static String infoText(int shownN, int hiddenN, boolean fewest, String topic, boolean loading, String note, boolean looking) {
        return infoText(shownN, hiddenN, orderLabel(fewest ? Prefs.ORDER_FEWEST : Prefs.ORDER_MOST), topic, loading, note, looking, 0);
    }

    static String orderLabel(int order) {
        switch (order) {
            case Prefs.ORDER_FEWEST: return "Fewest viewers (of those seen)";
            case Prefs.ORDER_TIKTOK: return "TikTok's order";
            case Prefs.ORDER_FORYOU: return "For you";
            default: return "Most viewers (of those seen)";
        }
    }

    /** Round 12 F22: "· ★ N live" when live favorites are at the top. */
    static String infoText(int shownN, int hiddenN, String order, String topic, boolean loading, String note, boolean looking, int favLiveN) {
        return infoText(shownN, hiddenN, order, topic, loading, note, looking, favLiveN, 0);
    }

    /** Round 18 (F3): "· N on the phone" when the phone holds more lives than the grid has (0 = not known: today's text). */
    static String infoText(int shownN, int hiddenN, String order, String topic, boolean loading, String note, boolean looking, int favLiveN, int phoneN) {
        return infoText(shownN, hiddenN, order, topic, loading, note, looking, favLiveN, phoneN, "", false);
    }

    /** Round 23: {@code search}: the word the phone searches now; {@code mix}: a tap here sorts in what the phone holds. */
    static String infoText(int shownN, int hiddenN, String order, String topic, boolean loading, String note, boolean looking, int favLiveN, int phoneN,
                           String search, boolean mix) {
        boolean sweeps = search != null && !search.isEmpty();
        if (shownN == 0 && !loading) {
            return (hiddenN > 0 ? "No lives to show · " + hiddenN + " hidden by the filter." : "No lives to show.") + (sweeps ? " Searching “" + search + "”…" : "");
        }
        String t = shownN + " found" + (sweeps ? " · searching “" + search + "”" : looking ? " · still looking" : " so far")
                + (phoneN > shownN + hiddenN ? " · " + phoneN + " on the phone" + (mix ? ", tap here to sort them in" : "") : "") + " · " + topic;
        if (favLiveN > 0) t += " · ★ " + favLiveN + " live";
        if (hiddenN > 0) t += " · " + hiddenN + " hidden";
        t += " · " + order;
        if (note != null && !note.isEmpty() && shownN > 0) t += "\n" + note;
        return t;
    }

    /** Round 13: the corner mark of a pick, by {@link Reco#rank}. */
    static final String[] PICK_GLYPH = {"◉", "✦", "◈", "✧"};
    private static final int[] PICK_COLOR = {0xFF4FC3F7, 0xFFCE93D8, 0xFF80CBC4, 0xFFB0BEC5};
    private static final String[] PICK_SAYS = {"An account you follow", "From your For You page", "Like what you watched", "Picked by TikLive"};

    // ---------------------------------------------------------------- one card

    private final class Cell extends LinearLayout {
        private final FrameLayout art;
        private final ImageView img;
        private final TextView letter, name, sub, badge, star;
        private Room current;
        // Made once per card (a drawable has its own pressed state, so cards don't share one) and swapped on bind.
        private final android.graphics.drawable.Drawable badgeOn, badgeOff;

        Cell(Context c) {
            super(c);
            setOrientation(VERTICAL);
            art = new FrameLayout(c);
            letter = Ui.text(c, "", 30, 0x88FFFFFF);
            letter.setGravity(Gravity.CENTER);
            art.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            img = new ImageView(c);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            // A quick ♀ mark: tap to mark or clear (the long-press menu still has the rest).
            badge = Ui.text(c, "♀", 18, Color.WHITE);
            badge.setGravity(Gravity.CENTER);
            badge.setFocusable(false);
            badgeOn = Ui.shape(Ui.dp(c, 22), 0xFFFF5FA2, 0xFFFFFFFF);
            badgeOff = Ui.shape(Ui.dp(c, 22), 0x66000000, 0x44FFFFFF);
            badge.setContentDescription("Mark as female");
            badge.setOnClickListener(v -> {
                if (current == null || current.user.isEmpty()) return;
                prefs.mark(current.user, markFor(current) == Prefs.FEMALE ? Prefs.NONE : Prefs.FEMALE);
                rebuild();
            });
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 44), Gravity.TOP | Gravity.END);   // a finger-sized target
            blp.setMargins(0, Ui.dp(c, 4), Ui.dp(c, 4), 0);
            art.addView(badge, blp);
            // Round 12 F22: ★ top-left on a favorite's card (not a button: the card's menu and the profile change favorites).
            star = Ui.text(c, "★", 18, 0xFFFFD54F);
            star.setShadowLayer(4f, 0f, 1f, 0xFF000000);
            star.setFocusable(false);
            star.setClickable(false);
            star.setContentDescription("Favorite");
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            slp.setMargins(Ui.dp(c, 4), Ui.dp(c, 4), 0, 0);
            art.addView(star, slp);
            addView(art, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, artH));
            name = Ui.text(c, "", 13, Color.WHITE);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            sub = Ui.text(c, "", 11, 0xFFAAAAAA);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            addView(name);
            addView(sub);
        }

        void bind(Room r) {
            String who = !r.user.isEmpty() ? r.user : r.nick;
            art.setBackgroundColor(PALETTE[(who.hashCode() & 0x7fffffff) % PALETTE.length]);
            // Set on every bind (cards are reused). ★ a favorite; round 13: ◉ an account Tj follows, ✦ his For You page,
            // ✧ the backup's pick.
            if (isFav(r)) {
                star.setText("★"); star.setTextColor(0xFFFFD54F); star.setContentDescription("Favorite"); star.setVisibility(View.VISIBLE);
            } else {
                int rank = Reco.rank(pickOf(r), r.follow);
                if (rank < PICK_GLYPH.length) {
                    star.setText(PICK_GLYPH[rank]); star.setTextColor(PICK_COLOR[rank]); star.setContentDescription(PICK_SAYS[rank]);
                    star.setVisibility(View.VISIBLE);
                } else star.setVisibility(View.GONE);
            }
            letter.setText(who.isEmpty() ? "?" : who.substring(0, 1).toUpperCase(Locale.ROOT));
            name.setText(r.nick.isEmpty() ? "@" + r.user : r.nick);
            int mark = markFor(r);
            current = r;
            badge.setVisibility(r.user.isEmpty() ? View.GONE : View.VISIBLE);
            badge.setBackground(mark == Prefs.FEMALE ? badgeOn : badgeOff);
            badge.setAlpha(mark == Prefs.FEMALE ? 1f : 0.7f);
            // The handle too, so two creators with the same display name can be told apart.
            String handle = !r.nick.isEmpty() && !r.user.isEmpty() ? "@" + r.user + " · " : "";
            sub.setText(handle + (r.viewers >= 0 ? Room.viewersText(r.viewers) + " watching" : "viewers unknown")
                    + (mark == Prefs.FEMALE ? "  ♀" : mark == Prefs.MALE ? "  ♂" : guessOn && r.femaleGuess() ? "  ♀?" : ""));
            // Round 18 (F9/F10): a recent picture of the live, when one was made, instead of the cover.
            android.graphics.Bitmap still = stillsOn ? LiveStills.get(PlayerActivity.keyOf(r)) : null;
            if (still != null) showStill(PlayerActivity.keyOf(r), still);
            else if (covers != null) covers.load(r.cover, img, coverWidth(), artH);
            else { img.setTag(r.cover); img.setImageDrawable(null); }
        }

        /** Shows the live still when this card shows that live (a late cover download then leaves it alone: other tag). */
        void showStill(String key, android.graphics.Bitmap b) {
            if (current == null || !key.equals(PlayerActivity.keyOf(current))) return;
            img.setTag("still:" + key);
            img.setImageBitmap(b);
        }
    }
}
