package com.honorassistant.audiolab;

import java.util.Arrays;

/** Bounded volatile PCM for wake handoff; must be cleared on block, cancel and new session. */
final class WakePcmRing {
    private final short[] pcm;
    private long end;
    private int count;
    WakePcmRing(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity");
        pcm = new short[capacity];
    }
    void clear() {
        if (count > 0) Arrays.fill(pcm, (short) 0);
        end = 0;
        count = 0;
    }
    void append(long start, short[] data, int n) {
        if (start < 0 || n < 0 || n > data.length) throw new IllegalArgumentException("frame");
        if (n == 0) return;
        if (count == 0 || start != end) { clear(); end = start; }
        // Store by absolute capture index. Old samples are overwritten, never allocated again.
        for (int i = 0; i < n; i++) pcm[(int)((end + i) % pcm.length)] = data[i];
        end += n;
        count = (int)Math.min((long)pcm.length, (long)count + n);
    }
    short[] from(long boundary) {
        if (count == 0 || boundary < end-count || boundary > end) return null;
        int n = (int)(end-boundary);
        short[] out = new short[n];
        for (int i = 0; i < n; i++) out[i] = pcm[(int)((boundary+i) % pcm.length)];
        return out;
    }
}
