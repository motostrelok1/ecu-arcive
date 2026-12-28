package com.honorassistant.audiolab;

import org.junit.Test;
import static org.junit.Assert.*;

public class CueSignalTest {
    @Test public void durationAndTail() {
        for (CueSignal.Type type : CueSignal.Type.values()) {
            short[] x = CueSignal.create(type);
            assertEquals(type == CueSignal.Type.START ? 2560 : 2240, x.length);
            assertEquals(0, x[0]);
            for (int i = x.length - CueSignal.RATE * CueSignal.TAIL_MS / 1000; i < x.length; i++)
                assertEquals(0, x[i]);
        }
    }
    @Test public void amplitudeAndDistinct() {
        for (CueSignal.Type type : CueSignal.Type.values()) {
            short[] x = CueSignal.create(type);
            int peak = 0;
            for (short v : x) peak = Math.max(peak, Math.abs((int)v));
            assertTrue(peak > 1000);
            assertTrue(peak <= CueSignal.MAX_PEAK);
        }
        assertFalse(java.util.Arrays.equals(CueSignal.create(CueSignal.Type.START), CueSignal.create(CueSignal.Type.END)));
    }
}
