package com.tj.tiklive;

import java.util.Locale;

/**
 * Phone: what the hidden TikTok page may open. Outside sign-in, Google, Apple and Facebook sign-in pages are never
 * opened (the hidden page has no business there). While the owner signs in by hand on the phone (sign-in mode, 10
 * minutes at most), they are allowed, so "Continue with Google" can be chosen; Google may still refuse an embedded
 * page ("This browser or app may not be secure"), which {@link #isProviderRefusal} spots so the phone can say so and
 * offer the QR code instead. App links (snssdk..., intent://) are never opened. Pure Java, so it is unit-tested.
 */
final class LoginGuard {
    private LoginGuard() {}

    static final String BLOCKED_NOTE = "Google, Apple and Facebook sign-in pages open only in sign-in mode: on the phone press Sign in to TikTok first.";
    static final String REFUSED_NOTE = "Google refused this page (it does not allow sign-in inside apps). Use the QR code (tablet ⚙ › Sign in with the TikTok app) or email.";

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

    /** Whether {@code url} is kept from opening now: a provider page, unless the owner is signing in ({@code signingIn}) over https. */
    static boolean isBlockedProvider(String url, boolean signingIn) {
        if (signingIn && url != null && url.trim().toLowerCase(Locale.ROOT).startsWith("https://")) return false;
        return isBlockedProvider(url);
    }

    /** The page a provider shows when it refuses an embedded browser (Google's "disallowed_useragent", "signin/rejected"). */
    static boolean isProviderRefusal(String url) {
        if (url == null) return false;
        String l = url.toLowerCase(Locale.ROOT);
        return l.contains("disallowed_useragent") || l.contains("/signin/rejected") || l.contains("error=disallowed");
    }

    /** A third-party sign-in page (Google, Apple, Facebook, X). */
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

    /** Round 24: one of TikTok's own sign-in, sign-up or account pages: no picture of it ever leaves the phone. */
    static boolean isLoginPage(String url) {
        String p = path(url);
        return p.startsWith("/login") || p.startsWith("/signup") || p.startsWith("/passport") || p.startsWith("/setting");
    }

    /** A creator's live page ("https://www.tiktok.com/@name/live"), where chat can be read and sent. */
    static boolean isLivePage(String url) {
        return trustedHost(url) && path(url).matches("/@[^/]+/live/?");
    }

    /** The small page shown instead of a blocked provider (in case a navigation slipped past the URL check). */
    static String blockedPageHtml() {
        return "<html><body style='font-family:sans-serif;padding:24px;background:#000;color:#fff'><h3>Sign-in blocked</h3><p>"
                + BLOCKED_NOTE + "</p><p>Press Back, then choose <b>Use phone / email / username</b>, or start sign-in mode on the phone.</p></body></html>";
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
