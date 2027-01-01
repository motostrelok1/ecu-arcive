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
    @Test public void adjustableLevelAndSafetyBounds() {
        for (CueSignal.Type type : CueSignal.Type.values()) {
            int old = peak(CueSignal.create(type, 16));
            int now = peak(CueSignal.create(type));
            int high = peak(CueSignal.create(type, 32));
            int low = peak(CueSignal.create(type, 12));
            assertTrue(low < old && old < now && now < high);
            assertTrue(now / (double) old > 1.4 && now / (double) old < 1.5);
            assertEquals(high, peak(CueSignal.create(type, 1000)));
            assertEquals(low, peak(CueSignal.create(type, -1)));
            assertTrue(high <= CueSignal.MAX_PEAK);
        }
    }
    private static int peak(short[] pcm) {
        int peak = 0;
        for (short v : pcm) peak = Math.max(peak, Math.abs((int)v));
        return peak;
    }
}
