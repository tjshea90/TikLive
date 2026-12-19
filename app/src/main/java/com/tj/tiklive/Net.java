package com.tj.tiklive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.GZIPInputStream;

/** Plain HTTP GET with a desktop browser's headers. No cookies, no login. */
public final class Net {
    public static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private Net() {}

    public static final class Resp {
        public final int code;
        public final String body;
        public final String location;
        Resp(int code, String body, String location) { this.code = code; this.body = body; this.location = location; }
    }

    public static Resp get(String url, int timeoutMs, boolean tiktokHeaders) throws IOException {
        return get(url, timeoutMs, tiktokHeaders, true);
    }

    /** {@code readBody} false is for redirect hops: only the status and Location are used, so the page is not downloaded. */
    public static Resp get(String url, int timeoutMs, boolean tiktokHeaders, boolean readBody) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);                       // the disk cache is for covers only
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (tiktokHeaders) {
                c.setRequestProperty("Accept", "application/json,text/html;q=0.9,*/*;q=0.8");
                c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
                c.setRequestProperty("Referer", "https://www.tiktok.com/");
                c.setRequestProperty("Origin", "https://www.tiktok.com");
            }
            int code = c.getResponseCode();
            String loc = c.getHeaderField("Location");
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = "";
            if (in != null && readBody) {
                if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
                body = readAll(in, 8 * 1024 * 1024);
            }
            return new Resp(code, body, loc);
        } finally {
            c.disconnect();
        }
    }

    /**
     * Follows up to 6 redirects by hand (http to https hops included) and returns the last address. A hop to a host
     * that is not TikTok's is returned without being opened (a share link never makes the phone visit another site).
     */
    public static String finalUrl(String url, int timeoutMs) throws IOException {
        String u = url;
        for (int i = 0; i < 6; i++) {
            Resp r = get(u, timeoutMs, true, false);
            if (r.code >= 300 && r.code < 400 && r.location != null) {
                u = new URL(new URL(u), r.location).toString();
                if (!TikTokApi.isTikTokHost(u)) return u;
            } else {
                return u;
            }
        }
        return u;
    }

    public static String readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > max) break;
        }
        in.close();
        return out.toString("UTF-8");
    }

    public static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }
}
