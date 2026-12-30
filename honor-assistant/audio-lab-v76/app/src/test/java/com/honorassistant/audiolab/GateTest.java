package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;
public class GateTest {
    @Test public void stableWindow() {
        Gate g=new Gate(.9,3);
        assertFalse(g.update(1,10)); assertFalse(g.update(1,20)); assertTrue(g.update(1,30));
        assertFalse(g.update(1,2000)); g.update(0,2010);
        g.update(1,2020);g.update(1,2030);assertTrue(g.update(1,2040));
    }
    @Test public void singlePeakRejected() {
        Gate g=new Gate(.9,3);
        for(int i=0;i<20;i++) assertFalse(g.update(i%2,20*i));
    }
}
