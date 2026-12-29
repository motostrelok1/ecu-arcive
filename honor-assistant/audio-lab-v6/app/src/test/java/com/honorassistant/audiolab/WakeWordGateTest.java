package com.honorassistant.audiolab;

import org.junit.Test;
import static org.junit.Assert.*;

public class WakeWordGateTest {
    @Test public void exact() {
        assertTrue(WakeWordGate.accepts("илон","илон",new String[]{"илон"},new double[]{.92}));
    }
    @Test public void unknownOrOther() {
        assertFalse(WakeWordGate.accepts("илон","[unk]",new String[]{"[unk]"},new double[]{1}));
        assertFalse(WakeWordGate.accepts("илон","орион",new String[]{"орион"},new double[]{1}));
        assertFalse(WakeWordGate.accepts("илон","илон [unk]",new String[]{"илон","[unk]"},new double[]{1,1}));
    }
    @Test public void lowOrInvalidConfidence() {
        for(double c : new double[]{.79, Double.NaN, Double.POSITIVE_INFINITY, 1.01})
            assertFalse(WakeWordGate.accepts("илон","илон",new String[]{"илон"},new double[]{c}));
        assertFalse(WakeWordGate.accepts("илон","илон",new String[]{},new double[]{}));
    }
    @Test public void fullPhraseAliasesNoSubstringsOrPartial() {
        String[] variants = {"хэй атлас", "хей атлас"};
        assertTrue(WakeWordGate.acceptsAny(variants, "хэй атлас", new String[]{"хэй","атлас"}, new double[]{.93,.91}));
        assertTrue(WakeWordGate.acceptsAny(variants, "хей атлас", new String[]{"хей","атлас"}, new double[]{.93,.91}));
        for (String other : new String[]{"атлас", "хэй", "хэй атлет", "хэй орион", "эй атлас",
                "хэй атласный", "вот хэй атлас", "хэй атлас привет", "атлас хэй", "[unk] атлас"}) {
            String[] tokens = other.split(" ");
            double[] scores = new double[tokens.length];
            java.util.Arrays.fill(scores, .99);
            assertFalse(WakeWordGate.acceptsAny(variants, other, tokens, scores));
        }
        assertFalse(WakeWordGate.acceptsAny(variants, "хей атлас", new String[]{"хей","атлас"}, new double[]{.99,.79}));
        assertFalse(WakeWordGate.acceptsAny(new String[]{"хэй атлас"}, "хей атлас", new String[]{"хей","атлас"}, new double[]{.99,.99}));
    }
    @Test public void twoWords() {
        assertTrue(WakeWordGate.accepts("гига еж","гига еж",new String[]{"гига","еж"},new double[]{.9,.8}));
        assertFalse(WakeWordGate.accepts("гига еж","еж",new String[]{"еж"},new double[]{1}));
        assertFalse(WakeWordGate.accepts("гига еж","гига еж",new String[]{"гига","еж"},new double[]{.9,.7}));
    }
    @Test public void explicitProbeNeverHits() {
        String[] allowed = {"хэй атлас"};
        assertEquals(WakeWordGate.Decision.PROBE_RESULT,
            WakeWordGate.decide(true, allowed, "хэй атлас", new String[]{"хэй","атлас"}, new double[]{.99,.99}));
        assertEquals(WakeWordGate.Decision.PROBE_RESULT,
            WakeWordGate.decide(true, allowed, "атлас", new String[]{"атлас"}, new double[]{.99}));
        assertEquals(WakeWordGate.Decision.IGNORE,
            WakeWordGate.decide(true, allowed, "", new String[]{}, new double[]{}));
        assertEquals(WakeWordGate.Decision.HIT,
            WakeWordGate.decide(false, allowed, "хэй атлас", new String[]{"хэй","атлас"}, new double[]{.99,.99}));
        assertEquals(WakeWordGate.Decision.REJECT,
            WakeWordGate.decide(false, allowed, "атлас", new String[]{"атлас"}, new double[]{.99}));
    }
    @Test public void joinedAliasOnlyIfLexiconAllowed() {
        String[] joined = {"хэйатлас"};
        String[] words = {"хэйатлас"};
        double[] conf = {.95};
        assertTrue(WakeWordGate.acceptsAny(joined, "хэйатлас", words, conf));
        assertFalse(WakeWordGate.acceptsAny(new String[]{"хэй атлас"}, "хэйатлас", words, conf));
        assertFalse(WakeWordGate.acceptsAny(joined, "атлас", new String[]{"атлас"}, conf));
        assertTrue(WakeWordGate.acceptsAny(new String[]{"алиса"}, "алиса", new String[]{"алиса"}, conf));
        assertFalse(WakeWordGate.acceptsAny(new String[]{"алиса"}, "хэй алиса", new String[]{"хэй","алиса"}, new double[]{.95,.95}));
    }
    @Test public void prefixNeedsWholeFirstWordAndFinalConfidence() {
        String[] a={"алиса"};
        assertTrue(WakeWordGate.partialPrefix(a,"алиса какая"));
        assertFalse(WakeWordGate.partialPrefix(a,"ася алиса"));
        assertFalse(WakeWordGate.partialPrefix(a,"алисами"));
        assertEquals(1, WakeWordGate.prefixLength(a,"алиса какая погода",new String[]{"алиса","какая","погода"},new double[]{.9,.6,.8}));
        assertEquals(0, WakeWordGate.prefixLength(a,"сегодня алиса",new String[]{"сегодня","алиса"},new double[]{.99,.99}));
        assertEquals(0, WakeWordGate.prefixLength(a,"алиса",new String[]{"алиса"},new double[]{.79}));
        assertEquals(0, WakeWordGate.prefixLength(a,"алисами",new String[]{"алисами"},new double[]{.99}));
        assertFalse(WakeWordGate.acceptsAny(a,"алиса какая",new String[]{"алиса","какая"},new double[]{.9,.9}));
    }
}
