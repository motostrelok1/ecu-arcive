package com.honorassistant.audiolab;

import java.util.Arrays;

/** Bounded post-AEC capture, active only during an explicitly started answer.
 * Six consecutive 20 ms frames over both thresholds; never reacts to low echo alone.
 * AEC/route/state must be checked by the owner. */
final class BargeGate {
    static final int FRAME=320, REQUIRED=6, MAX=320*18;
    private final short[] ring=new short[MAX];
    private int pos, count, consecutive;
    short[] add(short[] pcm,int n,double mic,double ref) {
        if (n!=FRAME || pcm.length<n || !Double.isFinite(mic) || !Double.isFinite(ref)) {
            reset(); return null;
        }
        for(int i=0;i<n;i++){ring[pos]=pcm[i];pos=(pos+1)%MAX;}
        count=Math.min(MAX,count+n);
        if(mic>=Math.max(-49.0,ref-12.0)) consecutive++; else consecutive=0;
        if(consecutive<REQUIRED) return null;
        // Keep only the sustained voice onset; preceding output may contain echo.
        int take=Math.min(count,REQUIRED*FRAME);
        short[] result=new short[take];
        int start=(pos-take+MAX)%MAX;
        for(int i=0;i<take;i++) result[i]=ring[(start+i)%MAX];
        reset();
        return result;
    }
    void reset(){Arrays.fill(ring,(short)0);pos=count=consecutive=0;}
}
