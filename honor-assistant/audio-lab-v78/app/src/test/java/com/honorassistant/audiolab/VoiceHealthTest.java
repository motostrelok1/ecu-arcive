package com.honorassistant.audiolab;

import org.junit.Test;
import static org.junit.Assert.*;

public class VoiceHealthTest {
    @Test public void idleWithoutPendingAudioIsNotAStalledDecoder() {
        assertFalse(VoiceHealth.decodeStalled(10000, 9950, 0, 0));
        assertFalse(VoiceHealth.decodeStalled(10000, 1000, 0, 25));
        assertFalse(VoiceHealth.decodeStalled(10000, 9950, 9000, 25));
        assertTrue(VoiceHealth.decodeStalled(10000, 9950, 6000, 25));
    }

    @Test public void rearmNeedsConsecutiveObservationsAndNoCapturePermission() {
        VoiceHealth.Watchdog w=new VoiceHealth.Watchdog();
        assertEquals(VoiceHealth.Action.NONE,w.observe(10000,9990,true,false));
        assertEquals(VoiceHealth.Action.NONE,w.observe(18000,17990,true,false));
        assertEquals(VoiceHealth.Action.NONE,w.observe(19000,18980,true,true));
        assertEquals(VoiceHealth.Action.NONE,w.observe(21000,20980,true,true));
        assertEquals(VoiceHealth.Action.NONE,w.observe(21500,21480,false,true));
        assertEquals(VoiceHealth.Action.NONE,w.observe(22000,21990,true,true));
        assertEquals(VoiceHealth.Action.REARM_WAKE,w.observe(24500,24490,true,true));
        w.recovered();
        assertEquals(1,w.retries());
        assertEquals(VoiceHealth.Action.NONE,w.observe(24510,24500,true,true));
    }

    @Test public void twoRecoveriesAreMaximumPerExplicitSession() {
        VoiceHealth.Watchdog w=new VoiceHealth.Watchdog();
        for (int i=0;i<2;i++) {
            long t=10000L*i;
            assertEquals(VoiceHealth.Action.NONE,w.observe(t,t,true,true));
            assertEquals(VoiceHealth.Action.REARM_WAKE,w.observe(t+2500,t+2500,true,true));
            w.recovered();
        }
        assertEquals(VoiceHealth.Action.NONE,w.observe(20000,20000,true,true));
        assertEquals(VoiceHealth.Action.WAKE_STALLED,w.observe(22500,22500,true,true));
    }

    @Test public void captureStallFailsClosedOnlyAfterObservationWindow() {
        VoiceHealth.Watchdog w=new VoiceHealth.Watchdog();
        assertEquals(VoiceHealth.Action.NONE,w.observe(5000,0,true,true));
        assertEquals(VoiceHealth.Action.NONE,w.observe(6000,5990,false,true));
        assertEquals(VoiceHealth.Action.NONE,w.observe(10000,6000,true,true));
        assertEquals(VoiceHealth.Action.CAPTURE_STALLED,w.observe(12500,6000,true,true));
    }

    @Test public void phaseTransitionClearsPendingWatchdogObservation() {
        VoiceHealth.Watchdog w=new VoiceHealth.Watchdog();
        w.observe(1000,1000,true,true);
        w.resetObservation();
        assertEquals(VoiceHealth.Action.NONE,w.observe(10000,10000,true,true));
    }

    @Test public void traceRetainsModesAndBoundedEvents() {
        VoiceHealth.Trace trace=new VoiceHealth.Trace(2);
        trace.add(10,"UI",0,"START");
        trace.add(20,"HOME",1,"ASR_DONE");
        trace.add(30,"SCREEN_OFF",2,"FIRST_WRITE");
        assertFalse(trace.report().contains("START"));
        assertEquals("20ms/HOME/t1:ASR_DONE | 30ms/SCREEN_OFF/t2:FIRST_WRITE",trace.report());
    }
}
