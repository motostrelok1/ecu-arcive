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
    static VadSession armed() {
        VadSession s=new VadSession(10);
        feed(s,10,25);
        assertEquals("WAITING",s.getStateName());
        return s;
    }
    @Test public void idleCalibrationAndTimeout() {
        VadSession s=armed();
        feed(s,10,500);
        assertEquals("TIMEOUT",s.getStateName());
        assertNull(s.completed());
    }
    @Test public void phraseWithPrerollAndTail() {
        VadSession s=armed();
        feed(s,10,30);
        feed(s,3000,30);
        feed(s,0,10);
        feed(s,3000,20);
        feed(s,0,24);
        assertEquals("RECORDING",s.getStateName());
        assertNull(s.completed());
        feed(s,0,1);
        assertEquals("DONE",s.getStateName());
        short[] audio=s.completed();
        assertEquals((17+30+10+20+10)*320,audio.length);
        assertEquals(10,audio[0]);
        assertEquals(3000,audio[17*320]);
        assertEquals(0,audio[audio.length-1]);
        assertTrue(s.report().contains("EOU_WAIT_MS=500"));
        feed(s,5000,100);
        assertArrayEquals(audio,s.completed());
    }
    @Test public void isolatedClickRejected() {
        VadSession s=armed();
        feed(s,3000,1);
        feed(s,0,10);
        assertEquals("WAITING",s.getStateName());
        feed(s,3000,3);
        feed(s,0,25);
        assertEquals("TOO_SHORT",s.getStateName());
        assertNull(s.completed());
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
        feed(s,0,25);
        assertEquals("DONE",s.getStateName());
        assertTrue(s.canExport());
        s.cancel();
        feed(s,5000,100);
        assertNull(s.completed());
        assertFalse(s.isActive());
    }
    @Test public void stableNoiseBelowThreshold() {
        VadSession s=new VadSession(10);
        feed(s,400,25);
        feed(s,400,50);
        assertEquals("WAITING",s.getStateName());
        feed(s,4000,15);
        feed(s,400,25);
        assertEquals("DONE",s.getStateName());
    }
}
