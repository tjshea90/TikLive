package com.tj.tiklive;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.TextView;

/** Small helpers for the plain-View screens (no Compose: the tablet has 2 GB). */
final class Ui {
    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    /** A rounded fill that gets lighter while pressed (a plain GradientDrawable shows no tap at all). */
    private static StateListDrawable shape(int radius, int fill, int pressed) {
        GradientDrawable n = new GradientDrawable();
        n.setCornerRadius(radius);
        n.setColor(fill);
        GradientDrawable p = new GradientDrawable();
        p.setCornerRadius(radius);
        p.setColor(pressed);
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed}, p);
        sl.addState(new int[]{}, n);
        return sl;
    }

    /** Marks a pill as the chosen one (bright with dark text) or not. */
    static void select(Button b, boolean on) { select(b, on, false); }

    /** {@code onBlack}: on a black screen (Browse) the video overlay's dark fill would be invisible, so use the light one. */
    static void select(Button b, boolean on, boolean onBlack) {
        Context c = b.getContext();
        b.setBackground(shape(dp(c, 20), on ? 0xFF25F4EE : onBlack ? 0x33FFFFFF : 0x66000000,
                on ? 0xFF8CF9F5 : onBlack ? 0x66FFFFFF : 0xCC444444));
        b.setTextColor(on ? Color.BLACK : Color.WHITE);
    }

    static Button button(Context c, String label, boolean primary) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(primary ? Color.BLACK : Color.WHITE);
        b.setBackground(shape(dp(c, 24), primary ? 0xFF25F4EE : 0x33FFFFFF, primary ? 0xFF8CF9F5 : 0x66FFFFFF));
        b.setMinHeight(dp(c, 48));
        b.setPadding(dp(c, 18), 0, dp(c, 18), 0);
        b.setGravity(Gravity.CENTER);
        return b;
    }

    /** A see-through pill for the buttons over the video. */
    static Button pill(Context c, String label) { return pill(c, label, false); }

    /** {@code onBlack}: the lighter fill of a plain button, for a black screen (Browse). */
    static Button pill(Context c, String label, boolean onBlack) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(Color.WHITE);
        b.setBackground(shape(dp(c, 20), onBlack ? 0x33FFFFFF : 0x66000000, onBlack ? 0x66FFFFFF : 0xCC444444));
        b.setMinHeight(dp(c, 44));
        b.setMinimumHeight(dp(c, 44));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        return b;
    }
}
