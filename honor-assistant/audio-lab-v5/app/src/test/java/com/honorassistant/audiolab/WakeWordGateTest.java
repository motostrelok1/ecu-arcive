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
    @Test public void twoWords() {
        assertTrue(WakeWordGate.accepts("гига еж","гига еж",new String[]{"гига","еж"},new double[]{.9,.8}));
        assertFalse(WakeWordGate.accepts("гига еж","еж",new String[]{"еж"},new double[]{1}));
        assertFalse(WakeWordGate.accepts("гига еж","гига еж",new String[]{"гига","еж"},new double[]{.9,.7}));
    }
}
