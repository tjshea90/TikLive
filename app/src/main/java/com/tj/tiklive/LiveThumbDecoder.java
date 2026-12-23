package com.tj.tiklive;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;

import java.nio.ByteBuffer;
import java.nio.ShortBuffer;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Round 18 (F8): turns one H.264 keyframe ({@link FlvKeyframe.Still}) into a small RGB_565 picture the size of a Browse
 * card's art box. One frame at a time (a lock), a fresh decoder per frame that is released at once, so no codec stays
 * open between frames. A software decoder is chosen first: one small intra frame costs it tens of milliseconds, and it
 * never takes one of the tablet's hardware decoder slots from the live player. Three failures in a row turn live stills
 * off for the rest of the run (logged), and every card keeps its normal cover.
 *
 * Not tested on the tablet: whether its software decoder gives an {@link Image} for one frame, and how long that takes,
 * are what the log lines say.
 */
final class LiveThumbDecoder {
    private LiveThumbDecoder() { }

    private static final ReentrantLock LOCK = new ReentrantLock();
    private static volatile boolean disabled;
    private static int failsInARow;                 // hold LOCK
    private static String codecName;                // chosen once (hold LOCK)
    private static boolean codecSoftware, logged;   // hold LOCK
    static final int FAILS_TO_DISABLE = 3;

    static boolean disabled() { return disabled; }

    /**
     * Waits up to {@code ms} for a frame being decoded to finish (before a live starts playing, so the two never meet on a
     * hardware decoder). True when no frame is being decoded now.
     */
    static boolean awaitIdle(long ms) {
        try {
            if (!LOCK.tryLock(ms, TimeUnit.MILLISECONDS)) return false;
            LOCK.unlock();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Main thread, as a live starts: waits (up to {@code ms}) only when the decoder in use is a hardware one. */
    static void awaitIdleIfHardware(long ms) {
        if (codecNameSeen != null && !codecSoftwareSeen) awaitIdle(ms);
    }
    private static volatile String codecNameSeen;
    private static volatile boolean codecSoftwareSeen;

    /** Worker thread. The picture, or null (and a failure counted when the decoder, not a cancel, was the reason). */
    static Bitmap decode(FlvKeyframe.Still s, int boxW, int boxH, BooleanSupplier cancel) {
        if (disabled || s == null || boxW <= 0 || boxH <= 0) return null;
        LOCK.lock();
        MediaCodec codec = null;
        try {
            if (disabled || (cancel != null && cancel.getAsBoolean())) return null;
            String name = chooseCodec();
            codec = name != null ? MediaCodec.createByCodecName(name) : MediaCodec.createDecoderByType("video/avc");
            if (!logged) {
                logged = true;
                Diag.log("live stills: decoder " + (name != null ? name + (codecSoftware ? " (software)" : " (hardware)") : "default (by type)"));
            }
            int w = s.width > 0 ? s.width : 360, h = s.height > 0 ? s.height : 640;
            MediaFormat f = MediaFormat.createVideoFormat("video/avc", w, h);
            f.setByteBuffer("csd-0", ByteBuffer.wrap(s.sps));
            f.setByteBuffer("csd-1", ByteBuffer.wrap(s.pps));
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, s.idr.length + 1024);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec.configure(f, null, null, 0);
            codec.start();
            long end = System.nanoTime() / 1_000_000L + 300;
            int in = -1;
            while (in < 0 && System.nanoTime() / 1_000_000L < end) {
                if (cancel != null && cancel.getAsBoolean()) return null;
                in = codec.dequeueInputBuffer(20_000);
            }
            if (in < 0) return failed("no input buffer");
            ByteBuffer ib = codec.getInputBuffer(in);
            if (ib == null || ib.capacity() < s.idr.length) return failed("input buffer too small");
            ib.clear();
            ib.put(s.idr);
            codec.queueInputBuffer(in, 0, s.idr.length, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            // An empty end-of-stream buffer: decoders that hold a frame back for reordering give it out now.
            int eos = codec.dequeueInputBuffer(50_000);
            if (eos >= 0) codec.queueInputBuffer(eos, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            end = System.nanoTime() / 1_000_000L + 800;
            while (System.nanoTime() / 1_000_000L < end) {
                if (cancel != null && cancel.getAsBoolean()) return null;
                int out = codec.dequeueOutputBuffer(info, 50_000);
                if (out >= 0) {
                    Bitmap b = null;
                    if (info.size > 0) {
                        Image img = codec.getOutputImage(out);
                        if (img != null) {
                            try { b = toBitmap(img, boxW, boxH); } finally { img.close(); }
                        }
                    }
                    codec.releaseOutputBuffer(out, false);
                    if (b != null) { failsInARow = 0; return b; }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return failed("no picture");
                }
            }
            return failed("timeout");
        } catch (Throwable e) {                       // OutOfMemoryError and codec errors too: never a crash
            return failed(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) { }
                try { codec.release(); } catch (Throwable ignored) { }
            }
            LOCK.unlock();
        }
    }

    private static Bitmap failed(String why) {
        failsInARow++;
        if (failsInARow >= FAILS_TO_DISABLE && !disabled) {
            disabled = true;
            Diag.log("live stills: off for this run after " + FAILS_TO_DISABLE + " decoder failures (last: " + why + ", decoder "
                    + (codecName == null ? "default" : codecName) + ")");
        }
        return null;
    }

    /** A software H.264 decoder's name; else any H.264 decoder's; null when the list cannot be read (by type then). */
    private static String chooseCodec() {
        if (codecName != null) return codecName;
        String any = null;
        try {
            for (MediaCodecInfo ci : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (ci.isEncoder()) continue;
                boolean avc = false;
                for (String t : ci.getSupportedTypes()) if ("video/avc".equalsIgnoreCase(t)) { avc = true; break; }
                if (!avc) continue;
                if (ci.isSoftwareOnly()) { codecName = ci.getName(); codecSoftware = true; codecSoftwareSeen = true; codecNameSeen = codecName; return codecName; }
                if (any == null) any = ci.getName();
            }
        } catch (Throwable ignored) { }
        codecName = any;
        codecSoftware = false;
        codecSoftwareSeen = false;
        codecNameSeen = any == null ? "default" : any;
        return any;
    }

    private static Bitmap toBitmap(Image img, int boxW, int boxH) {
        Image.Plane[] p = img.getPlanes();
        if (p == null || p.length < 3) return null;
        Rect crop = img.getCropRect();
        int cx = crop == null ? 0 : crop.left, cy = crop == null ? 0 : crop.top;
        int cw = crop == null || crop.width() <= 0 ? img.getWidth() : crop.width();
        int ch = crop == null || crop.height() <= 0 ? img.getHeight() : crop.height();
        int[] win = window(cw, ch, boxW, boxH);
        win[0] += cx;
        win[1] += cy;
        short[] px = toRgb565(p[0].getBuffer(), p[0].getRowStride(), p[0].getPixelStride(),
                p[1].getBuffer(), p[2].getBuffer(), p[1].getRowStride(), p[1].getPixelStride(), win, boxW, boxH);
        Bitmap b = Bitmap.createBitmap(boxW, boxH, Bitmap.Config.RGB_565);
        b.copyPixelsFromBuffer(ShortBuffer.wrap(px));
        return b;
    }

    /**
     * The centred part of a {@code w} x {@code h} picture that has the box's shape: {x, y, width, height}. Pure, unit-tested.
     */
    static int[] window(int w, int h, int boxW, int boxH) {
        if (w <= 0 || h <= 0 || boxW <= 0 || boxH <= 0) return new int[]{0, 0, Math.max(w, 1), Math.max(h, 1)};
        long lw = w, lh = h;
        if (lw * boxH > lh * boxW) {                  // wider than the box: the sides go
            int ww = (int) Math.max(1, lh * boxW / boxH);
            return new int[]{(w - ww) / 2, 0, ww, h};
        }
        int hh = (int) Math.max(1, lw * boxH / boxW);  // taller: the top and bottom go
        return new int[]{0, (h - hh) / 2, w, hh};
    }

    /**
     * YUV 4:2:0 planes (any row and pixel strides) to RGB_565 pixels of the box, sampled from the window {x, y, w, h}
     * (nearest pixel; BT.601 limited range). Absolute buffer reads only. Pure, unit-tested.
     */
    static short[] toRgb565(ByteBuffer y, int yRow, int yPix, ByteBuffer u, ByteBuffer v, int uvRow, int uvPix,
                            int[] win, int boxW, int boxH) {
        short[] out = new short[boxW * boxH];
        int yLim = y.limit(), uLim = u.limit(), vLim = v.limit();
        // Round 22 (F6): the source column of each pixel, worked out once (a 64-bit division per pixel is a library call on 32-bit ARM).
        int[] xs = new int[boxW];
        for (int bx = 0; bx < boxW; bx++) xs[bx] = win[0] + (int) ((long) bx * win[2] / boxW);
        for (int by = 0; by < boxH; by++) {
            int sy = win[1] + (int) ((long) by * win[3] / boxH);
            int yr = sy * yRow, cr = (sy >> 1) * uvRow;
            for (int bx = 0; bx < boxW; bx++) {
                int sx = xs[bx];
                int yi = yr + sx * yPix, ci = cr + (sx >> 1) * uvPix;
                int yy = yi < yLim ? (y.get(yi) & 0xFF) : 16;
                int uu = ci < uLim ? (u.get(ci) & 0xFF) : 128;
                int vv = ci < vLim ? (v.get(ci) & 0xFF) : 128;
                int c = 298 * (yy - 16), d = uu - 128, e = vv - 128;
                int r = clamp((c + 409 * e + 128) >> 8);
                int g = clamp((c - 100 * d - 208 * e + 128) >> 8);
                int b = clamp((c + 516 * d + 128) >> 8);
                out[by * boxW + bx] = (short) (((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
            }
        }
        return out;
    }

    private static int clamp(int x) { return x < 0 ? 0 : Math.min(x, 255); }
}
