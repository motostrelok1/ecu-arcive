package com.honorassistant.audiolab;

/** Render-owned one-shot decision. The threshold is measured from completed capture. */
final class WaitNoticeGate {
    private final long deadlineNs;
    private boolean started;
    WaitNoticeGate(long deadlineNs) { this.deadlineNs = deadlineNs; }
    boolean eligible(long nowNs, boolean answerReady, boolean stopped) {
        return !started && !answerReady && !stopped && nowNs >= deadlineNs;
    }
    boolean start(long nowNs, boolean answerReady, boolean stopped) {
        if (!eligible(nowNs, answerReady, stopped)) return false;
        started = true;
        return true;
    }
    static int choose(int count, int previous, int draw) {
        if (count < 1) return -1;
        if (previous < 0 || previous >= count || count == 1) return Math.floorMod(draw,count);
        int i = Math.floorMod(draw,count-1);
        return i >= previous ? i+1 : i;
    }
}
