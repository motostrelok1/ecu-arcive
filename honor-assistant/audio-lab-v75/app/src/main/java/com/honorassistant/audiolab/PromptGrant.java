package com.honorassistant.audiolab;

/** A spoken readiness prompt can spend the already verified wake exactly once.
 * Ordinary answers never grant another capture. Main-thread owned. */
final class PromptGrant {
    private boolean pending;
    void grantForVerifiedWakePrompt(){ pending=true; }
    boolean consume(){ boolean result=pending;pending=false;return result; }
    void clear(){ pending=false; }
}
