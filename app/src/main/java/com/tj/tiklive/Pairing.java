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

    /** 100.64.0.0/10: carrier-grade NAT, where some VPNs and tethering setups put the phone and the tablet. */
    static boolean isCgnat(byte[] a) {
        return a != null && a.length == 4 && (a[0] & 0xff) == 100 && (a[1] & 0xc0) == 0x40;
    }
}
