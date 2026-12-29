package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;
public class SmartStartCueTest {
    @Test public void continuationSkipsEvenWithoutVad() {
        assertEquals(SmartStartCue.Decision.SKIP, SmartStartCue.decide(true,false,false,4000,0));
    }
    @Test public void continuousSpeechSkips() {
        assertEquals(SmartStartCue.Decision.SKIP, SmartStartCue.decide(false,true,false,4000,0));
    }
    @Test public void quietAfterStandaloneStartsImmediately() {
        assertEquals(SmartStartCue.Decision.START, SmartStartCue.decide(false,false,false,4000,0));
    }
    @Test public void incompleteObservationWaitsButIsBounded() {
        assertEquals(SmartStartCue.Decision.WAIT, SmartStartCue.decide(false,false,false,1000,0));
        assertEquals(SmartStartCue.Decision.START, SmartStartCue.decide(false,false,false,2600,1600));
    }
    @Test public void ambiguousSpeechPrefersSilence() {
        assertEquals(SmartStartCue.Decision.WAIT, SmartStartCue.decide(false,false,true,4000,0));
        assertEquals(SmartStartCue.Decision.SKIP, SmartStartCue.decide(false,false,true,5600,1600));
    }
}
