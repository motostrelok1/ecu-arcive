package com.honorassistant.audiolab;

/** Original non-musical, short sloping UI chirps; no recording or third-party audio. */
final class CueSignal {
    enum Type { START, END }
    static final int RATE = 16000;
    static final int TAIL_MS = 40;
    static final int MAX_PEAK = 5242; // 16% of PCM16, independent of system volume
    static short[] create(Type type) {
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
            out[i] = (short) Math.round(MAX_PEAK * env * Math.sin(phase));
            phase += 2.0 * Math.PI * f / RATE;
        }
        return out;
    }
}
