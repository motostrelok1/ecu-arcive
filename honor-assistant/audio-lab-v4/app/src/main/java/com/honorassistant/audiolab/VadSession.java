package com.honorassistant.audiolab;

import java.util.Arrays;
import java.util.Locale;

/** One manually armed diagnostic utterance. No inference, IO or callbacks on the capture thread. */
final class VadSession {
    static final int RATE = 16000, FRAME = 320, MS = 20;
    static final int CAL_FRAMES = 25, PRE = 20, START = 3, END = 25, TAIL = 10;
    static final int WAIT_FRAMES = 500, MAX = RATE * 25, MIN_VOICED = 8;
    enum State { CALIBRATING, WAITING, RECORDING, DONE, LIMIT, TIMEOUT, TOO_SHORT, CANCELLED }
    private State state = State.CALIBRATING;
    private final double[] calibration = new double[CAL_FRAMES];
    private final short[] frame = new short[FRAME], ring = new short[PRE * FRAME], audio = new short[MAX];
    private final int margin;
    private int partial, cal, ringWrite, ringCount, count, waiting, startRun, silence, voiced, lastVoiceEnd;
    private int preRollMs, endWaitMs, onsetMs, totalFrames;
    private double noiseDb = -120, threshold = -50, currentDb = -120;

    VadSession(int margin) {
        if (margin != 6 && margin != 10 && margin != 14) throw new IllegalArgumentException("margin");
        this.margin = margin;
    }
    synchronized boolean isActive() {
        return state == State.CALIBRATING || state == State.WAITING || state == State.RECORDING;
    }
    synchronized boolean canExport() { return state == State.DONE || state == State.LIMIT; }
    synchronized String getStateName() { return state.name(); }
    synchronized short[] completed() { return canExport() ? Arrays.copyOf(audio, count) : null; }
    synchronized void cancel() {
        state = State.CANCELLED;
        clearPcm();
        count = 0;
    }
    private void clearPcm() {
        Arrays.fill(frame, (short) 0);
        Arrays.fill(ring, (short) 0);
        Arrays.fill(audio, (short) 0);
        partial = ringCount = ringWrite = 0;
    }
    synchronized void add(short[] data, int n) {
        if (n < 0 || n > data.length) throw new IllegalArgumentException("n");
        int offset = 0;
        while (offset < n && isActive()) {
            int take = Math.min(n - offset, FRAME - partial);
            System.arraycopy(data, offset, frame, partial, take);
            partial += take;
            offset += take;
            if (partial == FRAME) {
                partial = 0;
                process();
            }
        }
    }
    private static double db(short[] b) {
        double sum = 0;
        for (short v : b) sum += (double) v * v;
        return sum == 0 ? -120 : Math.max(-120, 10 * Math.log10(sum / b.length / (32768.0 * 32768)));
    }
    private void ringAdd() {
        System.arraycopy(frame, 0, ring, ringWrite, FRAME);
        ringWrite = (ringWrite + FRAME) % ring.length;
        ringCount = Math.min(ring.length, ringCount + FRAME);
    }
    private void process() {
        totalFrames++;
        currentDb = db(frame);
        if (state == State.CALIBRATING) {
            calibration[cal++] = currentDb;
            if (cal == CAL_FRAMES) {
                Arrays.sort(calibration);
                noiseDb = calibration[CAL_FRAMES / 2];
                threshold = Math.max(-56, Math.min(-28, noiseDb + margin));
                Arrays.fill(frame, (short) 0);
                state = State.WAITING;
            }
            return;
        }
        if (state == State.WAITING) {
            waiting++;
            ringAdd();
            startRun = currentDb >= threshold ? startRun + 1 : 0;
            if (startRun >= START) {
                int oldest = (ringWrite - ringCount + ring.length) % ring.length;
                int first = Math.min(ringCount, ring.length - oldest);
                System.arraycopy(ring, oldest, audio, 0, first);
                System.arraycopy(ring, 0, audio, first, ringCount - first);
                count = ringCount;
                preRollMs = Math.max(0, (ringCount / FRAME - START) * MS);
                onsetMs = (totalFrames - START) * MS;
                voiced = START;
                lastVoiceEnd = count;
                silence = 0;
                Arrays.fill(ring, (short) 0);
                ringCount = ringWrite = 0;
                state = State.RECORDING;
            } else if (waiting >= WAIT_FRAMES) {
                state = State.TIMEOUT;
                clearPcm();
            }
            return;
        }
        int take = Math.min(FRAME, MAX - count);
        System.arraycopy(frame, 0, audio, count, take);
        count += take;
        if (currentDb >= threshold - 4) {
            voiced++;
            silence = 0;
            lastVoiceEnd = count;
        } else {
            silence++;
        }
        if (silence >= END) {
            endWaitMs = silence * MS;
            if (voiced < MIN_VOICED) {
                state = State.TOO_SHORT;
                clearPcm();
                count = 0;
            } else {
                int keep = Math.min(count, lastVoiceEnd + TAIL * FRAME);
                Arrays.fill(audio, keep, count, (short) 0);
                count = keep;
                state = State.DONE;
            }
        } else if (count >= MAX) {
            state = voiced >= MIN_VOICED ? State.LIMIT : State.TOO_SHORT;
            if (state == State.TOO_SHORT) { clearPcm(); count = 0; }
        }
        if (!isActive()) Arrays.fill(frame, (short) 0);
    }
    synchronized String report() {
        return String.format(Locale.US,
            "VAD=%s; MIC_FRAME=%.1f dBFS; NOISE=%.1f; THRESHOLD=%.1f; MARGIN=%d dB\n" +
            "CAL_MS=%d; WAIT_MS=%d; START_MS=%d; ONSET_MS=%d; PRE_ROLL_MS=%d\n" +
            "UTTERANCE_MS=%d; VOICED_MS=%d; EOU_WAIT_MS=%d; END_SILENCE_MS=%d; SAMPLES=%d",
            state, currentDb, noiseDb, threshold, margin, cal * MS, waiting * MS,
            START * MS, onsetMs, preRollMs, count * 1000 / RATE, voiced * MS,
            endWaitMs, silence * MS, count);
    }
}
