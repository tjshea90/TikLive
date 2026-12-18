package com.tj.tiklive;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** A small in-memory log, shown on the Diagnostics screens and served by the phone helper at /diag. */
public final class Diag {
    private static final int MAX = 300;
    private static final ArrayDeque<String> LINES = new ArrayDeque<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private Diag() {}

    public static synchronized void log(String line) {
        if (line == null) return;
        if (line.length() > 400) line = line.substring(0, 400) + "...";
        LINES.addLast(FMT.format(new Date()) + " " + line);
        while (LINES.size() > MAX) LINES.removeFirst();
        android.util.Log.i("TikLive", line);
    }

    public static synchronized String dump() {
        StringBuilder b = new StringBuilder();
        for (String s : LINES) b.append(s).append('\n');
        return b.toString();
    }

    public static synchronized String tail(int n) {
        StringBuilder b = new StringBuilder();
        int skip = Math.max(0, LINES.size() - n), i = 0;
        for (String s : LINES) if (i++ >= skip) b.append(s).append('\n');
        return b.toString();
    }
}
