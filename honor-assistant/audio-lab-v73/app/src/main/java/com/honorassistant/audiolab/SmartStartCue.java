package com.honorassistant.audiolab;

/** The decision is irrevocable for one wake. Prefer not to interrupt ambiguous speech. */
final class SmartStartCue {
    static final int REQUIRED_SAMPLES = 2560; // 160 ms after estimated name end
    static final int MAX_EXTRA_SAMPLES = 1600; // no more than 100 ms beyond decoder hit
    enum Decision { WAIT, START, SKIP }
    static Decision decide(boolean decodedContinuation, boolean speechCandidate, boolean partialOnset,
                           int observedSamples, int extraSamples) {
        if (decodedContinuation || speechCandidate) return Decision.SKIP;
        if (extraSamples < MAX_EXTRA_SAMPLES && (partialOnset || observedSamples < REQUIRED_SAMPLES))
            return Decision.WAIT;
        return partialOnset ? Decision.SKIP : Decision.START;
    }
}
