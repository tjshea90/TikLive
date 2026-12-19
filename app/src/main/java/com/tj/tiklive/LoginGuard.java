package com.tj.tiklive;

import java.util.Locale;

/**
 * Phone: what the hidden TikTok page may open. Google, Apple and Facebook refuse to sign anyone in inside an embedded
 * page (the owner's photo showed Google's "This browser or app may not be secure"), so those pages are never opened;
 * the page says to use email, username or phone instead. App links (snssdk..., intent://) are not opened either.
 * Pure Java, so it is unit-tested.
 */
final class LoginGuard {
    private LoginGuard() {}

    static final String BLOCKED_NOTE = "Google, Apple and Facebook block sign-in inside apps. Use email, username or phone instead.";

    static String host(String url) {
        if (url == null) return "";
        try {
            String h = new java.net.URI(url.trim()).getHost();
            return h == null ? "" : h.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    private static String path(String url) {
        try {
            String p = new java.net.URI(url.trim()).getPath();
            return p == null ? "" : p.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    /** A third-party sign-in page that refuses embedded pages. */
    static boolean isBlockedProvider(String url) {
        String h = host(url);
        if (h.isEmpty()) return false;
        if (h.equals("accounts.google.com") || h.endsWith(".accounts.google.com") || h.equals("accounts.youtube.com")) return true;
        if (h.equals("appleid.apple.com") || h.equals("idmsa.apple.com")) return true;
        String p = path(url);
        if (h.equals("facebook.com") || h.endsWith(".facebook.com")) return p.contains("login") || p.contains("oauth") || p.contains("dialog");
        if (h.equals("twitter.com") || h.equals("x.com") || h.equals("api.twitter.com") || h.endsWith(".twitter.com")) return p.contains("oauth") || p.contains("login");
        return false;
    }

    /** True for an address the page should not try to open itself (another app's scheme). */
    static boolean isAppScheme(String url) {
        if (url == null) return false;
        String l = url.trim().toLowerCase(Locale.ROOT);
        int c = l.indexOf(':');
        if (c <= 0) return false;
        String s = l.substring(0, c);
        return !(s.equals("http") || s.equals("https") || s.equals("about") || s.equals("data") || s.equals("blob") || s.equals("javascript"));
    }

    /** TikTok's own pages: the only ones whose script may talk to the helper. */
    static boolean trustedHost(String url) {
        String h = host(url);
        return (h.equals("tiktok.com") || h.endsWith(".tiktok.com")) && url.trim().toLowerCase(Locale.ROOT).startsWith("https://");
    }

    /** A creator's live page ("https://www.tiktok.com/@name/live"), where chat can be read and sent. */
    static boolean isLivePage(String url) {
        return trustedHost(url) && path(url).matches("/@[^/]+/live/?");
    }

    /** The small page shown instead of a blocked provider (in case a navigation slipped past the URL check). */
    static String blockedPageHtml() {
        return "<html><body style='font-family:sans-serif;padding:24px;background:#000;color:#fff'><h3>Sign-in blocked</h3><p>"
                + BLOCKED_NOTE + "</p><p>Press Back, then choose <b>Use phone / email / username</b>.</p></body></html>";
    }

    /** A signed-in TikTok session leaves a sessionid cookie. */
    static boolean hasSession(String cookies) {
        if (cookies == null) return false;
        for (String part : cookies.split(";")) {
            String t = part.trim();
            if ((t.startsWith("sessionid=") || t.startsWith("sessionid_ss=")) && t.length() > t.indexOf('=') + 1) return true;
        }
        return false;
    }
}
