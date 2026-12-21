package com.tj.tiklive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.BooleanSupplier;

/**
 * Round 18 (F7, Tj's wish: "a small, low resolution thumbnail still photo of each live stream in progress"): reads a live
 * FLV stream only as far as its first H.264 keyframe (the decoder setup, SPS and PPS, then one IDR picture) and stops.
 * The caller closes the connection right after, so TikTok's CDN stops sending. Byte, time and cancel limits are checked
 * between small reads. No Android classes: plain JVM tests cover it.
 *
 * Not tested against TikTok's real streams: how soon a keyframe comes and how big it is are counted by
 * {@link LiveThumbLoader}'s log line.
 */
final class FlvKeyframe {
    private FlvKeyframe() { }

    static final int DEFAULT_MAX_BYTES = 160 * 1024;
    static final long DEFAULT_MAX_MS = 2500;

    /** One keyframe: SPS, PPS and the picture, each in Annex-B form (00 00 00 01 before every NAL unit). */
    static final class Still {
        byte[] sps, pps, idr;
        int width, height;      // from the SPS; 0 when it could not be read
        int bytes;              // bytes read from the stream to get here
    }

    /** Why the last {@link #read} gave null (for the log's skip counts), per thread. */
    private static final ThreadLocal<String> WHY = ThreadLocal.withInitial(() -> "");
    static String lastWhy() { return WHY.get(); }

    private static final byte[] START = {0, 0, 0, 1};

    /** Reads until the first H.264 keyframe. Null (with {@link #lastWhy}) when it is not H.264, too big, too slow, cut or cancelled. */
    static Still read(InputStream in, int maxBytes, long maxMs, BooleanSupplier cancel) {
        Reader r = new Reader(in, maxBytes, maxMs, cancel);
        try {
            byte[] h = r.bytes(9);
            if (h[0] != 'F' || h[1] != 'L' || h[2] != 'V') return fail("not FLV");
            int off = be32(h, 5);
            if (off < 9 || off > 1024) return fail("not FLV");
            r.skip(off - 9);
            byte[] sps = null, pps = null;
            int nalLen = 4;
            while (true) {
                r.skip(4);                                   // PreviousTagSize
                byte[] th = r.bytes(11);
                int type = th[0] & 0x1F;
                int size = ((th[1] & 0xFF) << 16) | ((th[2] & 0xFF) << 8) | (th[3] & 0xFF);
                if (type != 9) { r.skip(size); continue; }   // audio and script tags are passed over
                if (size < 5) { r.skip(size); continue; }
                if (size > r.left()) return fail("too big");
                byte[] body = r.bytes(size);
                int b0 = body[0] & 0xFF;
                if ((b0 & 0x80) != 0) return fail("enhanced");      // enhanced FLV header: H.265 / AV1 and others
                int codec = b0 & 0x0F;
                if (codec != 7) return fail("codec " + codec);
                int frameType = (b0 >> 4) & 0x0F;
                int pkt = body[1] & 0xFF;
                if (pkt == 0) {                               // AVCDecoderConfigurationRecord
                    int[] lens = new int[1];
                    byte[][] sp = config(body, 5, lens);
                    if (sp == null) return fail("bad config");
                    sps = sp[0];
                    pps = sp[1];
                    nalLen = lens[0];
                } else if (pkt == 1 && frameType == 1) {
                    if (sps == null) return fail("no config");
                    byte[] idr = annexB(body, 5, nalLen);
                    if (idr == null || idr.length == 0) return fail("bad frame");
                    Still s = new Still();
                    s.sps = withStart(sps);
                    s.pps = withStart(pps);
                    s.idr = idr;
                    int[] wh = spsSize(sps);
                    if (wh != null) { s.width = wh[0]; s.height = wh[1]; }
                    s.bytes = r.read;
                    WHY.set("");
                    return s;
                } else if (pkt == 2) {
                    return fail("ended");
                }
                // inter frames before the first keyframe are passed over
            }
        } catch (Stop e) {
            return fail(e.getMessage());
        } catch (IOException e) {
            return fail("cut");
        } catch (RuntimeException e) {
            return fail("bad data");
        }
    }

    private static Still fail(String why) { WHY.set(why); return null; }

    static int be32(byte[] b, int i) {
        return ((b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16) | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
    }

    /** {sps, pps} (raw NAL units, no start code) of the record at {@code at}; {@code nalLen[0]} = the NAL length size. */
    static byte[][] config(byte[] b, int at, int[] nalLen) {
        if (b.length < at + 7) return null;
        nalLen[0] = (b[at + 4] & 3) + 1;
        int p = at + 5;
        int nSps = b[p++] & 0x1F;
        byte[] sps = null, pps = null;
        for (int i = 0; i < nSps; i++) {
            if (p + 2 > b.length) return null;
            int l = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
            p += 2;
            if (l <= 0 || p + l > b.length) return null;
            if (sps == null) { sps = new byte[l]; System.arraycopy(b, p, sps, 0, l); }
            p += l;
        }
        if (p >= b.length) return null;
        int nPps = b[p++] & 0xFF;
        for (int i = 0; i < nPps; i++) {
            if (p + 2 > b.length) return null;
            int l = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
            p += 2;
            if (l <= 0 || p + l > b.length) return null;
            if (pps == null) { pps = new byte[l]; System.arraycopy(b, p, pps, 0, l); }
            p += l;
        }
        return sps == null || pps == null ? null : new byte[][]{sps, pps};
    }

    /** The length-prefixed NAL units from {@code at} as Annex-B, access unit delimiters (type 9) left out. Null when broken. */
    static byte[] annexB(byte[] b, int at, int nalLen) {
        if (nalLen < 1 || nalLen > 4) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(b.length + 16);
        int p = at;
        while (p + nalLen <= b.length) {
            int l = 0;
            for (int i = 0; i < nalLen; i++) l = (l << 8) | (b[p + i] & 0xFF);
            p += nalLen;
            if (l <= 0 || p + l > b.length) return null;
            int type = b[p] & 0x1F;
            if (type != 9) { out.write(START, 0, 4); out.write(b, p, l); }
            p += l;
        }
        return out.toByteArray();
    }

    static byte[] withStart(byte[] nal) {
        byte[] o = new byte[nal.length + 4];
        System.arraycopy(START, 0, o, 0, 4);
        System.arraycopy(nal, 0, o, 4, nal.length);
        return o;
    }

    // ---------------------------------------------------------------- the picture size, from the SPS (best effort)

    /** {width, height} of an H.264 SPS NAL unit (with its 1-byte header, no start code); null when it cannot be read. */
    static int[] spsSize(byte[] nal) {
        try {
            Bits r = new Bits(unescape(nal), 1);
            int profile = r.u(8);
            r.u(8);
            r.u(8);
            r.ue();
            int chroma = 1;
            if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44 || profile == 83
                    || profile == 86 || profile == 118 || profile == 128 || profile == 138 || profile == 139 || profile == 134 || profile == 135) {
                chroma = r.ue();
                if (chroma == 3) r.u(1);
                r.ue();
                r.ue();
                r.u(1);
                if (r.u(1) == 1) {
                    for (int i = 0; i < (chroma == 3 ? 12 : 8); i++) {
                        if (r.u(1) == 0) continue;
                        int last = 8, next = 8;
                        for (int j = 0; j < (i < 6 ? 16 : 64); j++) {
                            if (next != 0) next = (last + r.se() + 256) % 256;
                            last = next == 0 ? last : next;
                        }
                    }
                }
            }
            r.ue();
            int poc = r.ue();
            if (poc == 0) r.ue();
            else if (poc == 1) {
                r.u(1);
                r.se();
                r.se();
                int n = r.ue();
                for (int i = 0; i < n; i++) r.se();
            }
            r.ue();
            r.u(1);
            int wMbs = r.ue() + 1, hMap = r.ue() + 1;
            int frameMbsOnly = r.u(1);
            if (frameMbsOnly == 0) r.u(1);
            r.u(1);
            int cl = 0, cr = 0, ct = 0, cb = 0;
            if (r.u(1) == 1) { cl = r.ue(); cr = r.ue(); ct = r.ue(); cb = r.ue(); }
            int cux = chroma == 0 || chroma == 3 ? 1 : 2;
            int cuy = (chroma == 1 ? 2 : 1) * (2 - frameMbsOnly);
            int w = wMbs * 16 - cux * (cl + cr);
            int h = (2 - frameMbsOnly) * hMap * 16 - cuy * (ct + cb);
            return w > 0 && h > 0 && w <= 4096 && h <= 4096 ? new int[]{w, h} : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Drops the emulation prevention bytes (00 00 03 becomes 00 00). */
    static byte[] unescape(byte[] b) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(b.length);
        int zeros = 0;
        for (byte x : b) {
            if (zeros >= 2 && x == 3) { zeros = 0; continue; }
            o.write(x);
            zeros = x == 0 ? zeros + 1 : 0;
        }
        return o.toByteArray();
    }

    private static final class Bits {
        private final byte[] b;
        private int pos;            // in bits
        Bits(byte[] b, int startByte) { this.b = b; this.pos = startByte * 8; }
        int u(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                if (pos >= b.length * 8) throw new IllegalStateException("end");
                v = (v << 1) | ((b[pos >> 3] >> (7 - (pos & 7))) & 1);
                pos++;
            }
            return v;
        }
        int ue() {
            int z = 0;
            while (u(1) == 0) if (++z > 31) throw new IllegalStateException("ue");
            return z == 0 ? 0 : (1 << z) - 1 + u(z);
        }
        int se() {
            int k = ue();
            return (k & 1) == 1 ? (k + 1) / 2 : -(k / 2);
        }
    }

    // ---------------------------------------------------------------- reading with limits

    private static final class Stop extends IOException {
        Stop(String why) { super(why); }
    }

    private static final class Reader {
        private final InputStream in;
        private final int max;
        private final long end;
        private final BooleanSupplier cancel;
        int read;
        private final byte[] scratch = new byte[4096];

        Reader(InputStream in, int max, long maxMs, BooleanSupplier cancel) {
            this.in = in;
            this.max = max;
            this.end = System.nanoTime() / 1_000_000L + maxMs;
            this.cancel = cancel;
        }

        int left() { return max - read; }

        private void check() throws Stop {
            if (cancel != null && cancel.getAsBoolean()) throw new Stop("cancelled");
            if (System.nanoTime() / 1_000_000L > end) throw new Stop("timeout");
        }

        byte[] bytes(int n) throws IOException {
            if (n > left()) throw new Stop("too big");
            byte[] o = new byte[n];
            int got = 0;
            while (got < n) {
                check();
                int k = in.read(o, got, Math.min(4096, n - got));
                if (k < 0) throw new Stop("cut");
                got += k;
                read += k;
            }
            return o;
        }

        void skip(int n) throws IOException {
            if (n > left()) throw new Stop("too big");
            int done = 0;
            while (done < n) {
                check();
                int k = in.read(scratch, 0, Math.min(scratch.length, n - done));
                if (k < 0) throw new Stop("cut");
                done += k;
                read += k;
            }
        }
    }
}
