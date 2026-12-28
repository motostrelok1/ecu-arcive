package com.honorassistant.audiolab;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

public class VadSessionTest {
    static short[] frame(int amplitude) {
        short[] data = new short[VadSession.FRAME];
        for (int i=0;i<data.length;i++) data[i]=(short)((i%2==0?1:-1)*amplitude);
        return data;
    }
    static void feed(VadSession s, int amplitude, int frames) {
        short[] b=frame(amplitude);
        for(int i=0;i<frames;i++) s.add(b,b.length);
    }
    static VadSession armed() { return armed(10,800); }
    static VadSession armed(int margin,int eou) {
        VadSession s=new VadSession(margin,eou);
        feed(s,10,25);
        assertEquals("WAITING",s.getStateName());
        return s;
    }
    @Test public void idleCalibrationAndTimeout() {
        VadSession s=armed();
        feed(s,10,500);
        assertEquals("TIMEOUT",s.getStateName());
        assertNull(s.completed());
        assertTrue(s.report().contains("WAIT_MS=10000"));
    }
    @Test public void phraseWithPrerollAndTail() {
        VadSession s=armed();
        feed(s,10,30);
        feed(s,3000,30);
        feed(s,0,30); // 600 ms pause retained at EOU=800 ms
        feed(s,3000,20);
        feed(s,0,39);
        assertEquals("RECORDING",s.getStateName());
        assertNull(s.completed());
        feed(s,0,1);
        assertEquals("DONE",s.getStateName());
        short[] audio=s.completed();
        assertEquals((17+30+30+20+10)*320,audio.length);
        assertEquals(10,audio[0]);
        assertEquals(3000,audio[17*320]);
        assertEquals(0,audio[audio.length-1]);
        assertTrue(s.report().contains("EOU_WAIT_MS=800"));
        feed(s,5000,100);
        assertArrayEquals(audio,s.completed());
    }
    @Test public void shortRejectedThenRealSpeech() {
        VadSession s=armed();
        feed(s,3000,1);
        feed(s,0,10);
        assertEquals("WAITING",s.getStateName());
        feed(s,3000,3);
        assertEquals("CANDIDATE",s.getStateName());
        feed(s,0,40);
        assertEquals("WAITING",s.getStateName());
        assertNull(s.completed());
        assertTrue(s.report().contains("REJECTED_SHORT=1; REJECTED_BLIPS=1"));
        feed(s,0,20);
        feed(s,4000,12);
        feed(s,0,40);
        assertEquals("DONE",s.getStateName());
        for(short v:s.completed())assertTrue(Math.abs((int)v)!=3000);
        assertTrue(s.report().contains("CANDIDATES=2"));
    }
    @Test public void rejectionsCannotResetWaitBudget() {
        VadSession s=armed();
        for(int i=0;i<20;i++){
            feed(s,3000,3);
            feed(s,0,40);
        }
        assertEquals("TIMEOUT",s.getStateName());
        assertNull(s.completed());
        assertTrue(s.report().contains("WAIT_MS=10000"));
        assertTrue(s.report().contains("SAMPLES=0"));
    }
    @Test public void limitAndCancel() {
        VadSession s=armed();
        feed(s,3000,1400);
        assertEquals("LIMIT",s.getStateName());
        assertEquals(400000,s.completed().length);
        s.cancel();
        assertNull(s.completed());
        assertEquals("CANCELLED",s.getStateName());
    }
    @Test public void partialReadsAndNoAutoRearm() {
        VadSession s=armed();
        short[] full=frame(5000);
        short[] a=Arrays.copyOfRange(full,0,100), b=Arrays.copyOfRange(full,100,320);
        for(int i=0;i<10;i++){s.add(a,a.length);s.add(b,b.length);}
        feed(s,0,40);
        assertEquals("DONE",s.getStateName());
        assertTrue(s.canExport());
        s.cancel();
        feed(s,5000,100);
        assertNull(s.completed());
        assertFalse(s.isActive());
    }
    @Test public void stableNoiseBelowThreshold() {
        VadSession s=new VadSession(10,800);
        feed(s,400,25);
        feed(s,400,50);
        assertEquals("WAITING",s.getStateName());
        feed(s,4000,15);
        feed(s,400,40);
        assertEquals("DONE",s.getStateName());
    }
    @Test public void onsetDuringCalibration() {
        VadSession s=new VadSession(10,800);
        feed(s,10,20);
        feed(s,3000,5);
        assertEquals("CANDIDATE",s.getStateName());
        feed(s,3000,10);
        feed(s,0,40);
        assertEquals("DONE",s.getStateName());
        assertTrue(s.report().contains("PRE_ROLL_MS=300"));
        assertEquals(3000,s.completed()[15*320]);
    }
    @Test public void onsetImmediatelyAfterCalibrationHasPreroll() {
        VadSession s=armed();
        feed(s,3000,12);
        feed(s,0,40);
        assertEquals("DONE",s.getStateName());
        assertTrue(s.report().contains("PRE_ROLL_MS=340"));
        assertEquals(3000,s.completed()[17*320]);
    }
    @Test public void actualSensitivityFloorsDiffer() {
        VadSession high=armed(6,800), normal=armed(10,800), low=armed(14,800);
        assertTrue(high.report().contains("THRESHOLD=-62.0"));
        assertTrue(normal.report().contains("THRESHOLD=-56.0"));
        assertTrue(low.report().contains("THRESHOLD=-50.0"));
        feed(high,40,12);
        feed(normal,40,12);
        feed(low,40,12);
        assertEquals("RECORDING",high.getStateName());
        assertEquals("WAITING",normal.getStateName());
        assertEquals("WAITING",low.getStateName());
    }
    @Test public void selectableEou() {
        for(int ms:new int[]{500,800,1200,2000}) {
            VadSession s=armed(10,ms);
            feed(s,3000,12);
            feed(s,0,ms/20-1);
            assertEquals("RECORDING",s.getStateName());
            feed(s,0,1);
            assertEquals("DONE",s.getStateName());
            assertTrue(s.report().contains("EOU_WAIT_MS="+ms));
            assertEquals((17+12+10)*320,s.completed().length);
        }
    }
    @Test public void cancellationDuringCandidate() {
        VadSession s=armed();
        feed(s,3000,3);
        assertEquals("CANDIDATE",s.getStateName());
        s.cancel();
        feed(s,3000,20);
        assertEquals("CANCELLED",s.getStateName());
        assertNull(s.completed());
    }
}
