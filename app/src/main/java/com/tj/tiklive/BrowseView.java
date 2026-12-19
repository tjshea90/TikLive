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
    }

    private static final String[] FILTERS = {"Hide ♂", "♀ only", "Show all", "♀ first"};

    private final Prefs prefs;
    private final Listener listener;
    private final LinkedHashMap<String, Room> all = new LinkedHashMap<>();
    private final List<Room> shown = new ArrayList<>();
    private int hidden;                                   // live rooms the filter hides (set by rebuild)
    private final TextView info;
    private final Button filterBtn, refreshBtn, moreBtn, sortBtn;
    private final List<Button> topicBtns = new ArrayList<>();
    private final List<String> topicIds = new ArrayList<>();
    private LinearLayout chips;
    private boolean end;                          // the phone had nothing more: no automatic asking until a reload
    private final BaseAdapter adapter;
    private final GridView grid;
    private CoverLoader covers;
    private boolean loading;
    private String message = "";
    private String note = "";

    BrowseView(Context c, Prefs prefs, Listener listener) {
        super(c);
        this.prefs = prefs;
        this.listener = listener;
        setOrientation(VERTICAL);
        setBackgroundColor(Color.BLACK);
        setClickable(true);                       // swallow touches, so the video gestures under it stay quiet
        int p = Ui.dp(c, 10);
        setPadding(p, Ui.dp(c, 12), p, p);

        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(c, "Browse", 20, Color.WHITE);
        title.setSingleLine(true);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        filterBtn = Ui.pill(c, "", true);
        refreshBtn = Ui.pill(c, "⟳", true);
        Button settings = Ui.pill(c, "⚙", true);
        Button close = Ui.pill(c, "✕", true);
        refreshBtn.setContentDescription("Refresh");
        settings.setContentDescription("Settings");
        close.setContentDescription("Close Browse");
        filterBtn.setContentDescription("Which creators to show");
        for (Button b : new Button[]{filterBtn, refreshBtn, settings, close}) {
            b.setPadding(Ui.dp(c, 11), 0, Ui.dp(c, 11), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(Ui.dp(c, 6));
            bar.addView(b, lp);
        }
        addView(bar);

        // Second row: the topics, then the order. Scrolls sideways if the tablet is too narrow for all of it.
        chips = new LinearLayout(c);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        sortBtn = Ui.pill(c, "", true);
        sortBtn.setContentDescription("Order of the lives");
        buildChips();
        HorizontalScrollView chipScroll = new HorizontalScrollView(c);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.addView(chips);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dp(c, 8);
        addView(chipScroll, clp);

        info = Ui.text(c, "", 13, 0xFFAAAAAA);
        info.setPadding(Ui.dp(c, 2), Ui.dp(c, 6), 0, Ui.dp(c, 6));
        addView(info);

        grid = new GridView(c);
        grid.setNumColumns(3);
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
        grid.setOnItemLongClickListener((parent, v, pos, id) -> { listener.onHold(shown.get(pos)); return true; });
        filterBtn.setOnClickListener(v -> { prefs.setBrowseFilter((prefs.browseFilter() + 1) % FILTERS.length); rebuild(); });
        refreshBtn.setOnClickListener(v -> listener.onRefresh());
        moreBtn.setOnClickListener(v -> { end = false; listener.onMore(); });
        sortBtn.setOnClickListener(v -> { prefs.setBrowseFewest(!prefs.browseFewest()); rebuild(); });
        settings.setOnClickListener(v -> listener.onSettings());
        close.setOnClickListener(v -> listener.onClose());
        rebuild();
    }

    /** The topic chips (built-in, then typed ones), a "＋" to type a new one, then the order button. */
    void buildChips() {
        Context c = getContext();
        chips.removeAllViews();
        topicBtns.clear();
        topicIds.clear();
        topicIds.addAll(java.util.Arrays.asList(Topics.IDS));
        topicIds.addAll(prefs.customTopics());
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
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMarginStart(Ui.dp(c, 14));
        chips.addView(sortBtn, slp);
    }

    // ---------------------------------------------------------------- what the activity tells it

    /** Shown again: pictures may load (the covers kept while a live played are still there). */
    void onShow() {
        if (covers == null) covers = new CoverLoader(); else covers.resume();
        adapter.notifyDataSetChanged();
    }

    /** Hidden behind a live: no new downloads, but the small cover cache stays, so going back to the grid is instant. */
    void onHide() { if (covers != null) covers.pause(); }

    /** The app left the screen or memory is short: stop the picture work and give back its memory. */
    void release() { if (covers != null) { covers.shutdown(); covers = null; } }

    /** Memory runs low while the grid shows: drop half the kept covers. */
    void trimCovers() { if (covers != null) covers.trim(); }

    boolean isEmpty() { return all.isEmpty(); }

    /** The rooms in the order the grid shows them. */
    List<Room> shownRooms() { return new ArrayList<>(shown); }

    void clear() { all.clear(); end = false; rebuild(); }

    /** The phone had no more lives for this topic: stop asking by itself (the More button still asks). */
    void setEnd(boolean e) { end = e; }

    private void chooseTopic(String id) {
        if (id.equals(prefs.browseTopic())) return;
        prefs.setBrowseTopic(id);
        note = "";
        all.clear();
        end = false;
        rebuild();
        listener.onTopic(id);
    }

    /** A reload: the new first page replaces the old list, and the card at the top of the screen stays there if it is still live. */
    void replaceAll(List<Room> rooms) {
        int first = grid.getFirstVisiblePosition();
        String topKey = first > 0 && first < shown.size() ? PlayerActivity.keyOf(shown.get(first)) : null;
        all.clear();
        end = false;
        for (Room r : rooms) all.put(PlayerActivity.keyOf(r), r);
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
        for (Room r : rooms) all.put(PlayerActivity.keyOf(r), r);    // a newer copy replaces the older (fresh stream addresses)
        rebuild();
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
        for (Room r : all.values()) {
            if (!r.isLive()) continue;                       // ended lives are not "hidden by the filter"
            if (Prefs.visible(f, prefs.markOf(r.user))) shown.add(r); else hidden++;
        }
        boolean fewest = prefs.browseFewest();
        Collections.sort(shown, fewest ? Room.BY_FEWEST : Room.BY_VIEWERS);     // stable: equal counts keep TikTok's order
        if (f == 3) {                                        // female first: marked ones on top, each group keeps the viewer order
            List<Room> top = new ArrayList<>(), rest = new ArrayList<>();
            for (Room r : shown) (prefs.markOf(r.user) == Prefs.FEMALE ? top : rest).add(r);
            shown.clear();
            shown.addAll(top);
            shown.addAll(rest);
        }
        filterBtn.setText(FILTERS[f]);
        sortBtn.setText(fewest ? "▲ Fewest viewers" : "▼ Most viewers");
        String topic = prefs.browseTopic();
        for (int i = 0; i < topicBtns.size(); i++) Ui.select(topicBtns.get(i), topicIds.get(i).equals(topic), true);
        adapter.notifyDataSetChanged();
        updateInfo();
    }

    /** A line under the count: for example that the lives came from the LIVE feed. Cleared by the next topic. */
    void setNote(String n) { note = n == null ? "" : n; updateInfo(); }

    private void updateInfo() {
        if (!message.isEmpty()) { info.setText(message); return; }
        String t = shown.isEmpty() && !loading ? "No lives to show."
                : shown.size() + " lives · " + Topics.label(prefs.browseTopic()) + " · "
                + (prefs.browseFewest() ? "fewest viewers first" : "most viewers first");
        if (hidden > 0) t += " (" + hidden + " hidden by the filter)";
        if (!note.isEmpty() && !shown.isEmpty()) t += "\n" + note;
        info.setText(t);
    }

    // ---------------------------------------------------------------- one card

    private final class Cell extends LinearLayout {
        private final FrameLayout art;
        private final ImageView img;
        private final TextView letter, name, sub, badge;
        private Room current;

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
            badge.setContentDescription("Mark as female");
            badge.setOnClickListener(v -> {
                if (current == null || current.user.isEmpty()) return;
                prefs.mark(current.user, prefs.markOf(current.user) == Prefs.FEMALE ? Prefs.NONE : Prefs.FEMALE);
                rebuild();
            });
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(Ui.dp(c, 36), Ui.dp(c, 36), Gravity.TOP | Gravity.END);
            blp.setMargins(0, Ui.dp(c, 4), Ui.dp(c, 4), 0);
            art.addView(badge, blp);
            addView(art, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 150)));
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
            int mark = prefs.markOf(r.user);
            current = r;
            badge.setVisibility(r.user.isEmpty() ? View.GONE : View.VISIBLE);
            badge.setBackground(Ui.shape(Ui.dp(getContext(), 18), mark == Prefs.FEMALE ? 0xFFFF5FA2 : 0x66000000, mark == Prefs.FEMALE ? 0xFFFFFFFF : 0x44FFFFFF));
            badge.setAlpha(mark == Prefs.FEMALE ? 1f : 0.7f);
            sub.setText((r.viewers >= 0 ? Room.viewersText(r.viewers) + " watching" : "viewers unknown")
                    + (mark == Prefs.FEMALE ? "  ♀" : mark == Prefs.MALE ? "  ♂" : ""));
            if (covers != null) covers.load(r.cover, img, Ui.dp(getContext(), 130));
            else { img.setTag(r.cover); img.setImageDrawable(null); }
        }
    }
}
