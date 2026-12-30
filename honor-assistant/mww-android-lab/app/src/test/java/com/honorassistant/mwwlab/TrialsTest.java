package com.honorassistant.mwwlab;
import org.junit.Test;
import static org.junit.Assert.*;
public class TrialsTest {
    @Test public void oneStreamFiveProfilesAndCustom(){
        Trials t=new Trials(85,4);
        for(int k=1;k<=10;k++)t.evaluate(.84,k*30,k*30,2);
        assertEquals(0,t.counts[2][0]);assertEquals(0,t.counts[2][1]);
        assertEquals(1,t.counts[2][2]);assertEquals(1,t.counts[2][3]);
        assertEquals(1,t.counts[2][4]);assertEquals(0,t.counts[2][5]);
        assertEquals(0,t.counts[0][4]);
    }
    @Test public void seriesIncludesMissesAndCountsAtMostOnce(){
        Trials t=new Trials(90,10);
        assertTrue(t.start(0,0));assertFalse(t.start(1,0));
        for(int ms=0;ms<=32100;ms+=30){
            boolean high=(ms>=2500&&ms<3000)||(ms>=5000&&ms<5500);
            t.evaluate(high?.99:0,ms,ms,0);
        }
        assertFalse(t.active());assertEquals(5,t.complete[0]);assertEquals(1,t.success[0][0]);
        assertEquals(2,t.counts[0][0]);assertEquals(5,t.history.size());
        assertTrue(t.start(1,33000));
        for(int ms=33000;ms<=65100;ms+=30)t.evaluate(ms>=36000&&ms<36500?.98:0,ms,ms,1);
        assertEquals(1,t.success[1][0]);assertEquals(5,t.complete[1]);
        assertTrue(t.report().contains("CMD=1/5 NEG=1/5"));
    }
    @Test public void lostFramesInvalidateOnlyAffectedAttempt(){
        Trials t=new Trials(90,10);t.start(0,0);
        for(int ms=0;ms<=32100;ms+=30){if(ms==3000)t.reset();t.evaluate(0,ms,ms,0);}
        assertEquals(4,t.complete[0]);assertTrue(t.report().contains("CMD1 INVALID"));
    }
    @Test public void customCanFireWithoutBaseline(){
        Trials t=new Trials(50,1);assertTrue(t.evaluate(.6,30,30,0));
        assertEquals(0,t.counts[0][0]);assertEquals(1,t.counts[0][5]);
        t.start(0,50);t.stop();assertEquals(0,t.complete[0]);
    }
}
