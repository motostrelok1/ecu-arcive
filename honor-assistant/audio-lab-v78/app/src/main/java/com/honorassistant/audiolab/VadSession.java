package com.honorassistant.audiolab;

import java.util.Arrays;
import java.util.Locale;

/** One manual diagnostic utterance; bounded PCM in RAM, no inference, IO or callbacks. */
final class VadSession {
    static final int RATE = 16000, FRAME = 320, MS = 20;
    static final int CAL_FRAMES = 25, PRE = 20, START = 3, TAIL = 10;
    static final int WAIT_FRAMES = 500, MAX = RATE * 25, MIN_VOICED = 8;
    enum State { CALIBRATING, WAITING, CANDIDATE, RECORDING, DONE, LIMIT, TIMEOUT, CANCELLED }
    private State state = State.CALIBRATING;
    private boolean preCalibrated = false;
    private boolean consumed = false;
    private boolean explicitEnd = false;
    private final double[] calibration = new double[CAL_FRAMES], ringDb = new double[PRE];
    private final short[] frame = new short[FRAME], ring = new short[PRE * FRAME], audio = new short[MAX];
    private final int margin, endFrames, floorDb;
    private int waitFrames = WAIT_FRAMES;
    private int partial, cal, ringWrite, ringCount, count, waiting, startRun, silence, voiced, lastVoiceEnd;
    private int preRollMs, endWaitMs, onsetMs, totalFrames, candidates, rejectedShort, rejectedBlips;
    private double noiseDb = -120, threshold, currentDb = -120;

    VadSession(int margin, int eouMs) {
        if (margin != 6 && margin != 10 && margin != 14) throw new IllegalArgumentException("margin");
        if (eouMs != 500 && eouMs != 800 && eouMs != 1200 && eouMs != 2000) throw new IllegalArgumentException("eou");
        this.margin = margin;
        floorDb = margin == 6 ? -62 : margin == 10 ? -56 : -50;
        threshold = floorDb;
        endFrames = eouMs / MS;
    }
    /** KWS hand-off: use only a precomputed scalar noise level, never pre-wake PCM. */
    VadSession(int margin, int eouMs, double recentNoiseDb) {
        this(margin, eouMs, recentNoiseDb, -28);
    }
    /** Fast KWS: limit adaptive threshold to prevent loud speech from raising it excessively. */
    VadSession(int margin, int eouMs, double recentNoiseDb, int ceilingDb) {
        this(margin, eouMs);
        if (!Double.isFinite(recentNoiseDb)) throw new IllegalArgumentException("noise");
        noiseDb = Math.max(-120.0, Math.min(0.0, recentNoiseDb));
        threshold = Math.max(floorDb, Math.min(ceilingDb, noiseDb + margin));
        preCalibrated = true;
        state = State.WAITING;
    }
    VadSession(int margin, int eouMs, double recentNoiseDb, int ceilingDb, int seconds) {
        this(margin, eouMs, recentNoiseDb, ceilingDb);
        if(seconds < 5 || seconds > 20) throw new IllegalArgumentException("seconds");
        waitFrames = seconds * 1000 / MS;
    }
    synchronized boolean isActive() {
        return state == State.CALIBRATING || state == State.WAITING ||
            state == State.CANDIDATE || state == State.RECORDING;
    }
    synchronized boolean hasSpeechCandidate() { return state == State.CANDIDATE || state == State.RECORDING || state == State.DONE || state == State.LIMIT; }
    synchronized boolean hasPartialOnset() { return state == State.WAITING && startRun > 0; }
    synchronized boolean canExport() { return !consumed && (state == State.DONE || state == State.LIMIT); }
    synchronized String getStateName() { return state.name(); }
    synchronized short[] completed() { return canExport() ? Arrays.copyOf(audio, count) : null; }
    /** One automatic turn only, never accept a truncated LIMIT utterance. */
    synchronized short[] takeCompleted() {
        if (state != State.DONE || consumed) return null;
        short[] out = Arrays.copyOf(audio, count);
        consumed = true;
        clearPcm();
        return out;
    }
    enum EndResult { CUT, EMPTY, INVALID }
    /** Clip the recording to the marker start, in samples before the most recent input.
     * The last partial frame is not yet in audio[]. Check actual prefix speech,
     * so "Алиса, приём" is not submitted as an empty command. */
    synchronized EndResult finishBeforeTail(long tailSamples) {
        if (!isActive() || tailSamples < 0 || tailSamples > MAX) return EndResult.INVALID;
        if (state != State.RECORDING && state != State.CANDIDATE) return EndResult.EMPTY;
        long keepLong=(long)count-Math.max(0,tailSamples-partial);
        if (keepLong<0) return EndResult.EMPTY;
        if (keepLong>count) return EndResult.INVALID;
        int keep=(int)keepLong;
        int voicedPrefix=0;
        for(int pos=0;pos+FRAME<=keep;pos+=FRAME) {
            double sum=0;
            for(int j=pos;j<pos+FRAME;j++)sum+=(double)audio[j]*audio[j];
            if(sum>0 && 10*Math.log10(sum/FRAME/(32768.0*32768))>=threshold-4)voicedPrefix++;
        }
        if(voicedPrefix<MIN_VOICED)return EndResult.EMPTY;
        Arrays.fill(audio,keep,count,(short)0);
        count=keep;voiced=voicedPrefix;endWaitMs=0;silence=0;explicitEnd=true;
        Arrays.fill(frame,(short)0);partial=0;clearRing();state=State.DONE;
        return EndResult.CUT;
    }
    synchronized void cancel() {
        state = State.CANCELLED;
        clearPcm();
        count = 0;
    }
    private void clearRing() {
        Arrays.fill(ring, (short) 0);
        Arrays.fill(ringDb, -120);
        ringCount = ringWrite = 0;
    }
    private void clearPcm() {
        Arrays.fill(frame, (short) 0);
        clearRing();
        Arrays.fill(audio, (short) 0);
        partial = 0;
    }
    private void resetCandidate() {
        clearPcm();
        count = startRun = silence = voiced = lastVoiceEnd = preRollMs = endWaitMs = onsetMs = 0;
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
        ringDb[ringWrite / FRAME] = currentDb;
        System.arraycopy(frame, 0, ring, ringWrite, FRAME);
        ringWrite = (ringWrite + FRAME) % ring.length;
        ringCount = Math.min(ring.length, ringCount + FRAME);
    }
    private int trailingVoice() {
        int run = 0;
        for (int i = 1; i <= ringCount / FRAME; i++) {
            int index = (ringWrite / FRAME - i + PRE) % PRE;
            if (ringDb[index] < threshold) break;
            run++;
        }
        return run;
    }
    private void startCandidate() {
        int oldest = (ringWrite - ringCount + ring.length) % ring.length;
        int first = Math.min(ringCount, ring.length - oldest);
        System.arraycopy(ring, oldest, audio, 0, first);
        System.arraycopy(ring, 0, audio, first, ringCount - first);
        count = ringCount;
        preRollMs = Math.max(0, (ringCount / FRAME - startRun) * MS);
        onsetMs = (totalFrames - startRun) * MS;
        voiced = startRun;
        lastVoiceEnd = count;
        silence = 0;
        candidates++;
        clearRing();
        state = voiced >= MIN_VOICED ? State.RECORDING : State.CANDIDATE;
    }
    private void timeout() {
        if (state == State.CANDIDATE) rejectedShort++;
        else if (startRun > 0 && startRun < START) rejectedBlips++;
        resetCandidate();
        state = State.TIMEOUT;
    }
    private void process() {
        totalFrames++;
        currentDb = db(frame);
        if (state == State.CALIBRATING) {
            // Only after explicit arm: retain a bounded look-back even during calibration.
            ringAdd();
            calibration[cal++] = currentDb;
            if (cal == CAL_FRAMES) {
                Arrays.sort(calibration);
                // Lower quartile resists a late onset contaminating half of calibration.
                noiseDb = calibration[CAL_FRAMES / 4];
                threshold = Math.max(floorDb, Math.min(-28, noiseDb + margin));
                startRun = trailingVoice();
                state = State.WAITING;
                if (startRun >= START) startCandidate();
            }
            return;
        }
        if (state == State.WAITING) {
            waiting++;
            ringAdd();
            if (currentDb >= threshold) startRun++;
            else {
                if (startRun > 0 && startRun < START) rejectedBlips++;
                startRun = 0;
            }
            if (startRun >= START) startCandidate();
            // 10 s budget is shared by all unconfirmed candidates, not reset per click.
            if (waiting >= waitFrames && state != State.RECORDING) timeout();
            return;
        }
        if (state == State.CANDIDATE) waiting++;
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
        if (state == State.CANDIDATE) {
            if (voiced >= MIN_VOICED) state = State.RECORDING;
            else if (waiting >= waitFrames || count >= MAX) {
                timeout();
                return;
            } else if (silence >= endFrames) {
                rejectedShort++;
                resetCandidate();
                state = State.WAITING;
                return;
            }
        }
        if (state == State.RECORDING && silence >= endFrames) {
            endWaitMs = silence * MS;
            int keep = Math.min(count, lastVoiceEnd + TAIL * FRAME);
            Arrays.fill(audio, keep, count, (short) 0);
            count = keep;
            state = State.DONE;
        } else if (count >= MAX) {
            state = State.LIMIT;
        }
        if (!isActive()) Arrays.fill(frame, (short) 0);
    }
    synchronized String report() {
        return String.format(Locale.US,
            "VAD=%s; MIC_FRAME=%.1f dBFS; NOISE_P25=%.1f; THRESHOLD=%.1f; FLOOR=%d; MARGIN=%d dB\n" +
            "CAL_MS=%d; PROFILE=%s; WAIT_MS=%d; START_MS=%d; ONSET_MS=%d; PRE_ROLL_MS=%d; EOU_TARGET_MS=%d\n" +
            "UTTERANCE_MS=%d; VOICED_MS=%d; EOU_WAIT_MS=%d; END_SILENCE_MS=%d; SAMPLES=%d\n" +
            "CANDIDATES=%d; REJECTED_SHORT=%d; REJECTED_BLIPS=%d; END_REASON=%s",
            state, currentDb, noiseDb, threshold, floorDb, margin, cal * MS, preCalibrated ? "KWS_P25" : "MANUAL", waiting * MS,
            START * MS, onsetMs, preRollMs, endFrames * MS, count * 1000 / RATE, voiced * MS,
            endWaitMs, silence * MS, count, candidates, rejectedShort, rejectedBlips, explicitEnd ? "WORD" : "VAD");
    }
}
