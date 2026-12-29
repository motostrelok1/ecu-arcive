package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;
public class PromptGrantTest {
    @Test public void noWakeNoDirectCapture(){PromptGrant g=new PromptGrant();assertFalse(g.consume());assertFalse(g.consume());}
    @Test public void readinessAuthorizesExactlyOneCommand(){PromptGrant g=new PromptGrant();g.grantForVerifiedWakePrompt();assertTrue(g.consume());assertFalse(g.consume());}
    @Test public void stopTimeoutOrInterruptionRevokesPendingPermission(){PromptGrant g=new PromptGrant();g.grantForVerifiedWakePrompt();g.clear();assertFalse(g.consume());}
    @Test public void newExplicitWakeCanGrantAgainButOrdinaryAnswerCannot(){PromptGrant g=new PromptGrant();g.grantForVerifiedWakePrompt();assertTrue(g.consume());assertFalse(g.consume());g.grantForVerifiedWakePrompt();assertTrue(g.consume());assertFalse(g.consume());}
}
