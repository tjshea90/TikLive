package com.tj.tiklive;

import android.content.Context;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** Tablet: talks to the phone helper on the local Wi-Fi. */
public final class PhoneLink {
    private final Context app;
    private final Prefs prefs;

    public PhoneLink(Context c) {
        app = c.getApplicationContext();
        prefs = new Prefs(app);
    }

    /** The phone's address: the one typed in Settings, else the Wi-Fi gateway (the phone, on its own hotspot). */
    public String host() {
        String typed = prefs.phoneAddress();
        if (!typed.isEmpty()) return typed;
        try {
            WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            DhcpInfo d = wm == null ? null : wm.getDhcpInfo();
            if (d != null && d.gateway != 0) {
                int g = d.gateway;
                return (g & 0xff) + "." + ((g >> 8) & 0xff) + "." + ((g >> 16) & 0xff) + "." + ((g >> 24) & 0xff);
            }
        } catch (Exception ignored) { }
        return "192.168.43.1";
    }

    public String base() {
        String h = host();
        return h.contains(":") ? "http://" + h : "http://" + h + ":" + HelperService.PORT;
    }

    public String getText(String path, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base() + path).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(timeoutMs);
        c.setUseCaches(false);
        c.setRequestProperty("X-TL-Key", prefs.tabletKey());
        try (InputStream in = c.getInputStream()) {
            return Net.readAll(in, 4 << 20);
        } finally {
            c.disconnect();
        }
    }

    public JSONObject get(String path, int timeoutMs) throws Exception {
        return new JSONObject(getText(path, timeoutMs));
    }

    /** The phone answered, but said no (for example, no such TikTok name). */
    public static final class HelperError extends IllegalStateException {
        HelperError(String m) { super(m); }
    }

    public List<Room> rooms(String path, int timeoutMs) throws Exception { return rooms(path, timeoutMs, null); }

    /** {@code meta}: when given, {@code meta[0]} gets the phone's reason for an empty list and {@code meta[1]} "live" when it came from the LIVE feed. */
    public List<Room> rooms(String path, int timeoutMs, String[] meta) throws Exception {
        JSONObject o = get(path, timeoutMs);
        if (meta != null && meta.length >= 2) { meta[0] = o.optString("why", ""); meta[1] = o.optString("via", ""); }
        if (!o.optBoolean("ok")) throw new HelperError(o.optString("error", "the phone said no"));
        JSONArray a = o.optJSONArray("rooms");
        List<Room> out = new ArrayList<>();
        if (a != null) for (int i = 0; i < a.length(); i++) out.add(Room.fromJson(a.getJSONObject(i)));
        return out;
    }
}
