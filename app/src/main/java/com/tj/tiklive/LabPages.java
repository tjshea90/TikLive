package com.tj.tiklive;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** LAB ONLY, never merged: made-up pages for the hidden page, so nothing is ever asked of TikTok. */
final class LabPages {
    static volatile String mode = "enter,ok";
    static final List<String> posts = new CopyOnWriteArrayList<>(), loads = new CopyOnWriteArrayList<>();
    static final List<String> points = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    static WebResourceResponse answer(Context app, WebResourceRequest req) {
        Uri u = req.getUrl();
        String host = String.valueOf(u.getHost()), path = String.valueOf(u.getPath());
        try {
            if (path.contains("/webcast/room/chat")) {
                posts.add(u.toString());
                if (mode.contains("slow")) Thread.sleep(5000);
                return text("application/json", mode.contains("refuse") ? "{\"status_code\":4003122,\"data\":{\"prompts\":\"You are sending too fast\"}}"
                        : mode.contains("empty") || mode.contains("checkonsend") ? "" : "{\"status_code\":0,\"data\":{\"id\":1}}");
            }
            if (host.startsWith("webcast")) return text("application/json", "{\"status_code\":0,\"data\":{}}");
            if (path.endsWith("bg.png")) return png(340, 212, Integer.parseInt(u.getQueryParameter("x")));
            if (path.endsWith("piece.png")) return png(60, 60, -1);
            if (host.equals("www.tiktok.com") && req.isForMainFrame()) {
                loads.add(u.toString());
                if (mode.contains("slowdoc") && path.startsWith("/@") && loads.size() > 1) Thread.sleep(9000);
                android.webkit.CookieManager.getInstance().setCookie("https://www.tiktok.com", "sessionid=lab-only; path=/; secure");
                String h = Net.readAll(app.getAssets().open("lab_live.html"), 1 << 20).replace("__MODE__", path.startsWith("/@") ? mode : "nobox");
                return text("text/html", h);
            }
        } catch (Throwable e) { Diag.log("lab: " + e); }
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not in the lab", cors(), new ByteArrayInputStream(new byte[0]));
    }

    private static Map<String, String> cors() {
        Map<String, String> m = new HashMap<>();
        m.put("Access-Control-Allow-Origin", "https://www.tiktok.com");
        m.put("Access-Control-Allow-Credentials", "true");
        m.put("Access-Control-Allow-Headers", "content-type");
        m.put("Cache-Control", "no-store");
        return m;
    }

    private static WebResourceResponse text(String type, String body) {
        return new WebResourceResponse(type, "utf-8", 200, "OK", cors(), new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }

    private static WebResourceResponse png(int w, int h, int gap) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        if (gap < 0) { p.setColor(0xffcc8800); c.drawRect(0, 0, w, h, p); p.setColor(Color.BLACK); c.drawLine(0, 0, w, h, p); }
        else {
            for (int i = 0; i < w; i += 20) { p.setColor(0xff000000 | (i * 7 % 255) << 16 | 0x6090); c.drawRect(i, 0, i + 20, h, p); }
            p.setColor(Color.WHITE); c.drawRect(gap, 76, gap + 60, 136, p);
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, o);
        return new WebResourceResponse("image/png", null, 200, "OK", cors(), new ByteArrayInputStream(o.toByteArray()));
    }

    /** /lab?mode=... sets how the next page behaves; /lab alone says what happened. */
    static String command(TikTokBridge b, Uri u) throws Exception {
        if (u.getQueryParameter("mode") != null) { mode = u.getQueryParameter("mode"); posts.clear(); loads.clear(); points.clear(); b.labReset(); }
        JSONObject o = new JSONObject().put("ok", true).put("mode", mode).put("posts", new JSONArray(posts)).put("loads", new JSONArray(loads));
        if (u.getQueryParameter("mode") == null) {
            String s = b.labEval("window.__labState ? window.__labState() : null");
            if (s != null && s.startsWith("{")) o.put("page", new JSONObject(s));
            String x = b.labEval("window.__tlCheckBox ? window.__tlCheckBox() : null");
            if (x != null && x.startsWith("{")) o.put("box", new JSONObject(x));
            o.put("check", b.captcha()).put("wanted", b.checkWanted()).put("pause", b.pauseActive()).put("state", b.state()).put("points", new JSONArray(points));
            String d = Diag.dump(); o.put("log", d.substring(Math.max(0, d.length() - 5000)));
        }
        return o.toString();
    }
}
