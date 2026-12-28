package com.honorassistant.audiolab;

import java.util.Locale;

/** Only a finalized, exact, single configured phrase can open the gate. */
final class WakeWordGate {
    static final double MIN_CONFIDENCE = 0.80;
    enum Decision { IGNORE, REJECT, HIT, PROBE_RESULT }
    static Decision decide(boolean probe, String[] allowed, String text, String[] words, double[] confidence) {
        if (probe) return text == null || text.trim().isEmpty() ? Decision.IGNORE : Decision.PROBE_RESULT;
        if (acceptsAny(allowed, text, words, confidence)) return Decision.HIT;
        return words != null && words.length > 0 ? Decision.REJECT : Decision.IGNORE;
    }
    static boolean acceptsAny(String[] allowed, String text, String[] words, double[] confidence) {
        if (allowed == null) return false;
        for (String phrase : allowed) {
            if (accepts(phrase, text, words, confidence)) return true;
        }
        return false;
    }
    static boolean accepts(String expected, String text, String[] words, double[] confidence) {
        if (expected == null || text == null || words == null || confidence == null) return false;
        String phrase = expected.trim().toLowerCase(Locale.ROOT);
        if (phrase.isEmpty() || phrase.contains("[unk]")) return false;
        if (!phrase.equals(text.trim().toLowerCase(Locale.ROOT))) return false;
        String[] target = phrase.split(" ");
        if (words.length != target.length || confidence.length != target.length) return false;
        for (int i = 0; i < target.length; i++) {
            if (!target[i].equals(words[i])) return false;
            if (!Double.isFinite(confidence[i]) || confidence[i] < MIN_CONFIDENCE || confidence[i] > 1.0) return false;
        }
        return true;
    }
}
