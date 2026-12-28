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
}
