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
    @Test public void fastHandoffProtectsQuietSpeechAndSuppressesStart() {
        // With a speech-contaminated P25=-19.3 the previous -28 dB threshold
        // misses a 400-amplitude frame (roughly -38 dBFS).
        VadSession old = new VadSession(10,1200,-19.3);
        VadSession fast = new VadSession(10,1200,-19.3,-45);
        short[] frame = new short[320];
        java.util.Arrays.fill(frame,(short)400);
        for (int i=0; i<15; i++) { old.add(frame,frame.length); fast.add(frame,frame.length); }
        assertEquals("WAITING",old.getStateName());
        assertEquals("RECORDING",fast.getStateName());
        assertTrue(fast.report().contains("THRESHOLD=-45.0"));
        assertEquals(SmartStartCue.Decision.SKIP, SmartStartCue.decide(false,fast.hasSpeechCandidate(),fast.hasPartialOnset(),4800,0));
        java.util.Arrays.fill(frame,(short)0);
        for (int i=0; i<60; i++) fast.add(frame,frame.length);
        assertEquals("DONE",fast.getStateName());
        assertEquals(400,fast.completed()[0]);
    }
    @Test public void autoTakeOnlyOnce() {
        VadSession v = new VadSession(10,1200,-80);
        short[] frame = new short[320];
        java.util.Arrays.fill(frame,(short)1000);
        for (int i=0; i<15; i++) v.add(frame,frame.length);
        assertNull(v.takeCompleted());
        java.util.Arrays.fill(frame,(short)0);
        for (int i=0; i<60; i++) v.add(frame,frame.length);
        short[] pcm = v.takeCompleted();
        assertNotNull(pcm);
        assertEquals(1000,pcm[0]);
        assertEquals("DONE",v.getStateName());
        assertNull(v.takeCompleted());
        assertNull(v.completed());
    }
    @Test public void autoRejectsLimit() {
        VadSession v = new VadSession(10,1200,-80);
        short[] frame = new short[320];
        java.util.Arrays.fill(frame,(short)1500);
        for (int i=0; i<1251; i++) v.add(frame,frame.length);
        assertEquals("LIMIT",v.getStateName());
        assertNull(v.takeCompleted());
    }
}
