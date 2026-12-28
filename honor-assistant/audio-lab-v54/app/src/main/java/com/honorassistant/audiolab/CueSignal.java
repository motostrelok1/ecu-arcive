package com.honorassistant.audiolab;

/** Original non-musical, short sloping UI chirps; no recording or third-party audio. */
final class CueSignal {
    enum Type { START, END }
    static final int RATE = 16000;
    static final int TAIL_MS = 40;
    static final int DEFAULT_PERCENT = 23; // +3.15 dB compared with the previous 16%
    static final int MIN_PERCENT = 12;
    static final int MAX_PERCENT = 32;
    static final int MAX_PEAK = 32767 * MAX_PERCENT / 100;
    static int clampPercent(int percent) {
        return Math.max(MIN_PERCENT, Math.min(MAX_PERCENT, percent));
    }
    static short[] create(Type type) { return create(type, DEFAULT_PERCENT); }
    static short[] create(Type type, int percent) {
        int peak = 32767 * clampPercent(percent) / 100;
        int duration = type == Type.START ? 120 : 100;
        int n = RATE * duration / 1000;
        int tail = RATE * TAIL_MS / 1000;
        short[] out = new short[n + tail];
        double a = type == Type.START ? 680 : 1080;
        double b = type == Type.START ? 1320 : 530;
        double phase = 0;
        int ramp = RATE * 12 / 1000;
        for (int i = 0; i < n; i++) {
            double f = a + (b-a) * i / (n-1.0);
            double env = Math.min(1.0, Math.min(i, n-1-i) / (double) ramp);
            // Smooth attack/release, continuous phase. Tail is digital silence.
            env = 0.5 - 0.5 * Math.cos(Math.PI * env);
            out[i] = (short) Math.round(peak * env * Math.sin(phase));
            phase += 2.0 * Math.PI * f / RATE;
        }
        return out;
    }
}
