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
    }

    private static final String[] FILTERS = {"Hide ♂", "♀ only", "Show all", "♀ first (♂ hidden)"};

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
    private int seen;                             // lives the phone sent for this topic (live or not)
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
        setOrientation(VERTICAL);
        setBackgroundColor(Color.BLACK);
        setClickable(true);                       // swallow touches, so the video gestures under it stay quiet
        int p = Ui.dp(c, 10);
        setPadding(p, Ui.dp(c, 12), p, p);

        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(c, "Browse", 16, Color.WHITE);     // 16: the five buttons fit beside it at 600 px, font 1.2
        title.setSingleLine(true);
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
        for (Button b : new Button[]{sortBtn, filterBtn, refreshBtn, settings, close}) {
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
            @Override public void onScrollStateChanged(AbsListView v, int state) { }
            @Override public void onScroll(AbsListView v, int first, int visible, int total) {
                // Near the end of what is shown: ask the phone for more, as "More lives" would.
                if (total > 0 && visible > 0 && first + visible >= total - 6 && !loading && !end) {
                    v.post(() -> { if (!loading && !end) listener.onMore(); });   // not from inside a layout pass
                }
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
        moreBtn.setOnClickListener(v -> { end = false; listener.onMore(); });
        sortBtn.setOnClickListener(v -> { prefs.setBrowseFewest(!prefs.browseFewest()); rebuild(); listener.onSort(); });
        settings.setOnClickListener(v -> listener.onSettings());
        close.setOnClickListener(v -> listener.onClose());
        rebuild();
    }

    /** The filter button: pick who to show, the grid size, auto ♀, or mark every shown creator ♀ at once. */
    private void filterMenu() {
        Context c = getContext();
        int f = prefs.browseFilter();
        String[] items = new String[FILTERS.length + 3];
        for (int i = 0; i < FILTERS.length; i++) items[i] = (i == f ? "● " : "○ ") + FILTER_TEXT[i];
        items[FILTERS.length] = "Mark all shown as ♀ (" + unmarkedShown().size() + " unmarked)";
        items[FILTERS.length + 1] = (prefs.autoFemale() ? "☑" : "☐") + " Count creators TikTok calls female as ♀";
        items[FILTERS.length + 2] = prefs.browseCols() == 3 ? "Bigger covers (2 columns)" : "More covers (3 columns)";
        new android.app.AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Show")
                .setItems(items, (d, w) -> {
                    if (w < FILTERS.length) { prefs.setBrowseFilter(w); rebuild(); return; }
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
                        adapter.notifyDataSetChanged();
                    }
                })
                .setNegativeButton("Close", null).show();
    }

    private static final String[] FILTER_TEXT = {"Hide creators marked ♂", "Only creators marked ♀", "Show everyone", "♀ first, then the rest (♂ hidden)"};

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
        Collections.sort(built, (a, b) -> Long.compare(score(b), score(a)));     // stable: unknown ones keep their place
        List<String> out = new ArrayList<>();
        out.add(Topics.ALL);
        out.add(Topics.FOLLOWING);                 // right after All: the owner's own lives, never pushed down
        out.addAll(built);
        out.addAll(prefs.customTopics());
        return out;
    }

    private long score(String id) { Long v = topicScore.get(id); return v == null ? 0 : v; }

    /** A page came that added nothing the filter shows: ask for the next by itself, three times at most in a row. */
    static boolean shouldAskAgain(boolean addedVisible, boolean pageHadLives, boolean end, int emptyPagesSoFar) {
        return !addedVisible && pageHadLives && !end && emptyPagesSoFar < AUTO_MORE;
    }

    /** Records how busy a topic was: viewers × 1000 + lives (people watching count first, the number of lives breaks ties). */
    static long scoreOf(List<Room> rooms) {
        long views = 0;
        for (Room r : rooms) if (r.viewers > 0) views += r.viewers;
        return Math.min(views, 999_999_999_999L) * 1000L + Math.min(rooms.size(), 999);
    }

    // ---------------------------------------------------------------- what the activity tells it

    /** Shown again: pictures may load (the covers kept while a live played are still there). */
    void onShow() {
        if (covers == null) covers = new CoverLoader(getContext().getCacheDir()); else covers.resume();
        adapter.notifyDataSetChanged();
    }

    /** Hidden behind a live: no new downloads, but the small cover cache stays, so going back to the grid is instant. */
    void onHide() { if (covers != null) covers.pause(); }

    /** The app left the screen or memory is short: stop the picture work and give back its memory. */
    void release() { if (covers != null) { covers.shutdown(); covers = null; } }

    /** Memory runs low while the grid shows: drop half the kept covers. */
    void trimCovers() { if (covers != null) covers.trim(); }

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

    /** The rooms in the order the grid shows them. */
    List<Room> shownRooms() { return new ArrayList<>(shown); }

    void clear() { all.clear(); end = false; seen = 0; emptyPages = 0; rebuild(); }

    /** The phone had no more lives for this topic: stop asking by itself (the More button still asks). */
    void setEnd(boolean e) { end = e; }

    private void chooseTopic(String id) {
        if (id.equals(prefs.browseTopic())) return;
        prefs.setBrowseTopic(id);
        note = "";
        all.clear();
        end = false;
        emptyPages = 0;
        seen = 0;
        rebuild();
        listener.onTopic(id);
    }

    /** A reload: the new first page replaces the old list, and the card at the top of the screen stays there if it is still live. */
    void replaceAll(List<Room> rooms) {
        int first = grid.getFirstVisiblePosition();
        String topKey = first > 0 && first < shown.size() ? PlayerActivity.keyOf(shown.get(first)) : null;
        all.clear();
        end = false;
        emptyPages = 0;
        seen = rooms.size();
        for (Room r : rooms) all.put(PlayerActivity.keyOf(r), r);
        topicScore.put(prefs.browseTopic(), scoreOf(rooms));
        rebuild();
        if (topKey != null) {
            for (int i = 0; i < shown.size(); i++) {
                if (topKey.equals(PlayerActivity.keyOf(shown.get(i)))) { grid.setSelection(i); break; }
            }
        }
    }

    void addAll(List<Room> rooms) {
        // New lives sort in among the old ones: keep the card at the top of the screen where it is, not its row number.
        int first = grid.getFirstVisiblePosition();
        String topKey = first > 0 && first < shown.size() ? PlayerActivity.keyOf(shown.get(first)) : null;
        seen += rooms.size();
        int before = shown.size();
        for (Room r : rooms) all.put(PlayerActivity.keyOf(r), r);    // a newer copy replaces the older (fresh stream addresses)
        String topic = prefs.browseTopic();
        topicScore.put(topic, Math.max(score(topic), scoreOf(new ArrayList<>(all.values()))));
        rebuild();
        if (shouldAskAgain(shown.size() > before, !rooms.isEmpty(), end, emptyPages)) {
            emptyPages++;
            post(() -> { if (!loading && !end) listener.onMore(); });
        } else if (shown.size() > before) emptyPages = 0;
        if (topKey != null) {
            for (int i = 0; i < shown.size(); i++) {
                if (topKey.equals(PlayerActivity.keyOf(shown.get(i)))) { grid.setSelection(i); break; }
            }
        }
    }

    void setLoading(boolean on, String text) {
        loading = on;
        message = text == null ? "" : text;
        refreshBtn.setEnabled(!on);
        moreBtn.setEnabled(!on);
        moreBtn.setText(on ? "Loading…" : "More lives");
        updateInfo();
    }

    /** Draws again after a mark or a filter changed. */
    void rebuild() {
        shown.clear();
        int f = prefs.browseFilter();
        if (f < 0 || f >= FILTERS.length) f = 0;
        hidden = 0;
        marks.clear();
        for (Room r : all.values()) {
            if (!r.isLive()) continue;                       // ended lives are not "hidden by the filter"
            int m = prefs.effectiveMark(r);
            if (!r.user.isEmpty()) marks.put(r.user, m);
            if (Prefs.visible(f, m)) shown.add(r); else hidden++;
        }
        boolean fewest = prefs.browseFewest();
        Collections.sort(shown, fewest ? Room.BY_FEWEST : Room.BY_VIEWERS);     // stable: equal counts keep TikTok's order
        guessOn = prefs.guessFemale();
        guessAgree = guessMarked = 0;
        if (guessOn) {
            // How often the guess agrees with the owner's own marks, over the lives in the grid (shown in Settings).
            for (Room r : all.values()) {
                Integer m = r.user.isEmpty() ? null : marks.get(r.user);
                if (m == null || m == Prefs.NONE || prefs.markOf(r.user) == Prefs.NONE) continue;    // auto ♀ is not the owner's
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
        }
        filterBtn.setText(FILTERS[f]);
        sortBtn.setText(fewest ? "▲ Fewest" : "▼ Most");
        String topic = prefs.browseTopic();
        if (!topic.equals(styledTopic)) {
            styledTopic = topic;
            for (int i = 0; i < topicBtns.size(); i++) Ui.select(topicBtns.get(i), topicIds.get(i).equals(topic), true);
        }
        adapter.notifyDataSetChanged();
        updateInfo();
    }

    /** A line under the count: for example that the lives came from the LIVE feed. Cleared by the next topic. */
    void setNote(String n) { note = n == null ? "" : n; updateInfo(); }

    /**
     * Says what the grid really is: the lives found so far (TikTok never gives a full list), how many the filter
     * hides, and that the order is over those seen, not over all of TikTok.
     */
    private void updateInfo() {
        if (!message.isEmpty()) { info.setText(message); return; }
        info.setText(infoText(shown.size(), hidden, prefs.browseFewest(), Topics.label(prefs.browseTopic()), loading, note, looking));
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
        if (shownN == 0 && !loading) return hiddenN > 0 ? "No lives to show · " + hiddenN + " hidden by the filter." : "No lives to show.";
        String t = shownN + " found" + (looking ? " · still looking" : " so far") + " · " + topic;
        if (hiddenN > 0) t += " · " + hiddenN + " hidden";
        t += " · " + (fewest ? "Fewest viewers" : "Most viewers") + " (of those seen)";
        if (note != null && !note.isEmpty() && shownN > 0) t += "\n" + note;
        return t;
    }

    // ---------------------------------------------------------------- one card

    private final class Cell extends LinearLayout {
        private final FrameLayout art;
        private final ImageView img;
        private final TextView letter, name, sub, badge;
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
            float hue = Math.abs(who.hashCode() % 360);
            art.setBackgroundColor(Color.HSVToColor(new float[]{hue, 0.45f, 0.35f}));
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
            if (covers != null) covers.load(r.cover, img, coverWidth(), artH);
            else { img.setTag(r.cover); img.setImageDrawable(null); }
        }
    }
}
