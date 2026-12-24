package com.tj.tiklive;

import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

/**
 * Optional lock for the phone helper. Off by default (an empty lock allows everything, as before). The tablet sends
 * a random key it made itself in the X-TL-Key header; on the phone "Lock to my tablet" remembers the key of the tablet
 * that last talked to it, and from then on only that key gets answers (except /ping, which says whether it is locked).
 */
final class Pairing {
    private Pairing() {}

    static boolean allowed(String locked, String key, String path) {
        if (locked == null || locked.isEmpty()) return true;
        if ("/ping".equals(path)) return true;
        if (key == null) return false;
        return MessageDigest.isEqual(locked.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Like {@link #allowed}, for a device on 100.64/10 (some VPNs and tethering): while the helper is not locked such a
     * device only gets /ping (which records its key), so a tablet that is only reachable over the VPN can still be
     * paired, and nothing else on that wider network can use the helper.
     */
    static boolean allowedFrom(String locked, String key, String path, boolean cgnat) {
        if (cgnat && (locked == null || locked.isEmpty())) return "/ping".equals(path);
        return allowed(locked, key, path);
    }

    /**
     * A request a web page made (a browser sends Origin, or Sec-Fetch-Site), not the TikLive tablet app (which sends
     * neither). Any page open on a device in the same network could otherwise make the phone send chat or update.
     */
    static boolean fromWebPage(String origin, String secFetchSite) {
        if (origin != null && !origin.isEmpty()) return true;
        return secFetchSite != null && !secFetchSite.isEmpty() && !"none".equalsIgnoreCase(secFetchSite) && !"same-origin".equalsIgnoreCase(secFetchSite);
    }

    /** Paths that act or reveal the log: they need the tablet's key header, which a plain link or form can never send. */
    static boolean needsKey(String path) {
        return "/say".equals(path) || "/update".equals(path) || "/diag".equals(path) || "/chatprobe".equals(path) || "/openapp".equals(path) || "/loginqr".equals(path)
                || "/follow".equals(path) || "/media".equals(path)
                // Round 12 F13: these read through the owner's signed-in TikTok page (profiles, posts, accounts, follows).
                || "/profile".equals(path) || "/videos".equals(path) || "/users".equals(path) || "/following".equals(path)
                // Round 13: the account's For You page, and the signed-in live page kept open while a live plays.
                || "/foryoupage".equals(path) || "/watch".equals(path)
                // Round 15: lives found through the signed-in page, and Tj's taste profile.
                || "/related".equals(path) || "/picks".equals(path) || "/taste".equals(path)
                // Round 16 (F13): Tj's own ♀/♂ marks.
                || "/marks".equals(path)
                // Round 24: TikTok's check on the tablet (a picture of the phone's page, and touches on it).
                || "/check".equals(path);
    }

    /**
     * Round 14 F11: as {@link #needsKey(String)}, also for {@code /topic?t=following}, which answers the same followed
     * lives as {@code /following} (it went without the key before). Pure, unit-tested.
     */
    static boolean needsKey(String path, String topic) {
        return needsKey(path) || ("/topic".equals(path) && Topics.FOLLOWING.equals(topic));
    }

    /**
     * Paths that act as the owner (post chat as the signed-in account, install an update, open an app, show the
     * sign-in code, round 24: show TikTok's check and take the owner's touches on it): only once the helper is locked to one tablet. A key alone is not enough, because an unlocked helper
     * accepts any key, so any device on the hotspot could otherwise post as the owner.
     */
    static boolean needsLock(String path) {
        return "/say".equals(path) || "/update".equals(path) || "/openapp".equals(path) || "/loginqr".equals(path) || "/follow".equals(path) || "/check".equals(path);
    }

    static final String LOCK_FIRST = "Lock the helper to your tablet first: on the phone open TikLive and press Lock the helper to my tablet.";

    /** 100.64.0.0/10: carrier-grade NAT, where some VPNs and tethering setups put the phone and the tablet. */
    static boolean isCgnat(byte[] a) {
        return a != null && a.length == 4 && (a[0] & 0xff) == 100 && (a[1] & 0xc0) == 0x40;
    }
}
