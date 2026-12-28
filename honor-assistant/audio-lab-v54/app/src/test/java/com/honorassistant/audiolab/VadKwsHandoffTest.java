package com.honorassistant.audiolab;

import org.junit.Test;
import static org.junit.Assert.*;

public class VadKwsHandoffTest {
    @Test public void noCalibrationDelayAndPreserveBeginning() {
        VadSession v = new VadSession(10, 1200, -80);
        assertEquals("WAITING", v.getStateName());
        short[] frame = new short[320];
        java.util.Arrays.fill(frame, (short)2400);
        for (int i = 0; i < 15; i++) v.add(frame, frame.length);
        assertEquals("RECORDING", v.getStateName());
        java.util.Arrays.fill(frame, (short)0);
        for (int i = 0; i < 60; i++) v.add(frame, frame.length);
        assertEquals("DONE", v.getStateName());
        assertNotNull(v.completed());
        assertEquals(2400, v.completed()[0]);
    }
    @Test public void quietNoVoice() {
        VadSession v = new VadSession(10, 1200, -80);
        short[] frame = new short[320];
        for (int i = 0; i < 500; i++) v.add(frame, frame.length);
        assertEquals("TIMEOUT", v.getStateName());
        assertNull(v.completed());
    }
}
