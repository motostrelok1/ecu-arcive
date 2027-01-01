package com.honorassistant.audiolab;

import org.junit.Test;
import static org.junit.Assert.*;

public class WaitNoticeGateTest {
    @Test public void waitsForDeadlineAndStartsOnlyOnce() {
        WaitNoticeGate g=new WaitNoticeGate(2500);
        assertFalse(g.start(2499,false,false));
        assertTrue(g.eligible(2500,false,false));
        assertTrue(g.start(2500,false,false));
        assertFalse(g.start(3000,false,false));
    }
    @Test public void readyOrCancelledNeverStarts() {
        WaitNoticeGate g=new WaitNoticeGate(2500);
        assertFalse(g.start(2500,true,false));
        assertFalse(g.start(2500,false,true));
    }
    @Test public void choiceNeverRepeatsLastPlayed() {
        for(int last=0;last<3;last++)for(int draw=-8;draw<8;draw++){
            int next=WaitNoticeGate.choose(3,last,draw);
            assertTrue(next>=0 && next<3);
            assertNotEquals(last,next);
        }
        assertEquals(0,WaitNoticeGate.choose(1,0,7));
        assertEquals(-1,WaitNoticeGate.choose(0,-1,7));
    }
}
