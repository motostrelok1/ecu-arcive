package com.honorassistant.audiolab;

import java.util.ArrayDeque;

/** Pure scheduling diagnostics. No audio, transcripts, or credentials. */
final class VoiceHealth {
    static final long CAPTURE_STALE_MS = 2500;
    static final long DECODE_STALE_MS = 3000;
    static final long OBSERVE_MS = 2500;
    static final long RECOVERY_EXIT_MS = 8000;
    enum Action { NONE, CAPTURE_STALLED, REARM_WAKE, WAKE_STALLED }

    static boolean decodeStalled(long now, long feedAt, long progressAt, int queued) {
        return queued > 0 && feedAt >= 0 && progressAt >= 0 &&
            now >= feedAt && now - feedAt <= 500 &&
            now >= progressAt && now - progressAt >= DECODE_STALE_MS;
    }

    /** Require repeated observations after an OS scheduling gap; cap retries per explicit session. */
    static final class Watchdog {
        private Action pending = Action.NONE;
        private long since = -1;
        private int retries;
        Action observe(long now, long captureAt, boolean decodeStalled, boolean safeToRearm) {
            Action candidate = captureAt >= 0 && now - captureAt >= CAPTURE_STALE_MS
                    ? Action.CAPTURE_STALLED :
                    decodeStalled && safeToRearm ? Action.REARM_WAKE : Action.NONE;
            if (candidate == Action.NONE) { resetObservation(); return Action.NONE; }
            if (candidate != pending || since < 0 || now < since) {
                pending = candidate; since = now; return Action.NONE;
            }
            if (now - since < OBSERVE_MS) return Action.NONE;
            if (candidate == Action.REARM_WAKE && retries >= 2) return Action.WAKE_STALLED;
            return candidate;
        }
        void recovered() { retries++; resetObservation(); }
        void resetObservation() { pending = Action.NONE; since = -1; }
        int retries() { return retries; }
    }

    /** Ring of already-redacted event labels. Event content is constructed by the caller,
     * never from recognized/answer text. */
    static final class Trace {
        private final ArrayDeque<String> events = new ArrayDeque<>();
        private final int limit;
        Trace(int limit) { if (limit < 1) throw new IllegalArgumentException(); this.limit = limit; }
        void add(long sinceStart, String mode, int turn, String event) {
            if (events.size() == limit) events.removeFirst();
            events.addLast(sinceStart + "ms/" + mode + "/t" + turn + ":" + event);
        }
        String report() { return String.join(" | ", events); }
    }
}
