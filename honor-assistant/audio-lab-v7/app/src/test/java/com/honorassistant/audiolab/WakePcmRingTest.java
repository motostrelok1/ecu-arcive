package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;

public class WakePcmRingTest {
    @Test public void exactBoundaryAndWrap() {
        WakePcmRing r = new WakePcmRing(5);
        r.append(100,new short[]{1,2,3},3);
        r.append(103,new short[]{4,5,6,7},4);
        assertNull(r.from(101));
        assertArrayEquals(new short[]{3,4,5,6,7},r.from(102));
        assertArrayEquals(new short[]{5,6,7},r.from(104));
        assertArrayEquals(new short[]{},r.from(107));
        assertNull(r.from(108));
    }
    @Test public void gapAndClearFailClosed() {
        WakePcmRing r = new WakePcmRing(8);
        r.append(10,new short[]{1,2,3},3);
        r.append(20,new short[]{4,5},2);
        assertNull(r.from(12));
        assertArrayEquals(new short[]{4,5},r.from(20));
        r.clear();
        assertNull(r.from(20));
    }
}
