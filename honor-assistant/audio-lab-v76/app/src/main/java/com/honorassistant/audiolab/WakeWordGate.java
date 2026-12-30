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
    // Prefix at the beginning of the finalized utterance only. Partial text is merely a hint.
    static boolean partialPrefix(String[] allowed, String partial) {
        if (allowed == null || partial == null) return false;
        String p = partial.trim().toLowerCase(Locale.ROOT);
        for (String alias : allowed) {
            if (alias == null || alias.trim().isEmpty()) continue;
            if (p.equals(alias) || p.startsWith(alias + " ")) return true;
        }
        return false;
    }
    static int prefixLength(String[] allowed, String text, String[] words, double[] confidence) {
        if (allowed == null || text == null || words == null || confidence == null ||
            words.length != confidence.length || !text.trim().equals(String.join(" ",words))) return 0;
        int longest = 0;
        for (String alias : allowed) {
            if (alias == null || alias.trim().isEmpty() || alias.contains("[unk]")) continue;
            String[] prefix = alias.split(" ");
            if (prefix.length > words.length) continue;
            boolean ok = true;
            for (int i = 0; i < prefix.length; i++) {
                if (!prefix[i].equals(words[i]) || !Double.isFinite(confidence[i]) ||
                    confidence[i] < MIN_CONFIDENCE || confidence[i] > 1.0) { ok = false; break; }
            }
            if (ok) longest = Math.max(longest, prefix.length);
        }
        return longest;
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
