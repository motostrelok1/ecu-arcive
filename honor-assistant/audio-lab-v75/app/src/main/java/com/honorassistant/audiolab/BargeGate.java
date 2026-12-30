package com.honorassistant.audiolab;

/** Short volatile post-AEC history during TTS. Energy is only supporting evidence:
 * there is no path to interruption without a finalized exact wake-word hit. */
final class BargeGate {
    static final int FRAME=320, HISTORY=250, MIN_NEAR_SAMPLES=FRAME*3;
    private final WakePcmRing pcm=new WakePcmRing(HISTORY*FRAME);
    private final long[] at=new long[HISTORY];
    private final int[] size=new int[HISTORY];
    private final boolean[] near=new boolean[HISTORY];
    private int pos,count;
    private long end=-1;
    void add(long start,short[] data,int n,double mic,double ref) {
        if(n!=FRAME||data.length<n||start<0||!Double.isFinite(mic)||!Double.isFinite(ref)) {reset();return;}
        if(end!=start)reset();
        pcm.append(start,data,n);
        at[pos]=start;size[pos]=n;near[pos]=mic>=Math.max(-49.0,ref-12.0);
        pos=(pos+1)%HISTORY;count=Math.min(HISTORY,count+1);end=start+n;
    }
    short[] confirm(boolean verified,long wordStart,long wordEnd) {
        if(!verified||wordStart<0||wordEnd<=wordStart||end<wordEnd)return null;
        int nearSamples=0;
        for(int i=0;i<count;i++){
            int j=(pos-1-i+HISTORY)%HISTORY;
            if(near[j])nearSamples+=(int)Math.max(0,Math.min(wordEnd,at[j]+size[j])-Math.max(wordStart,at[j]));
        }
        if(nearSamples<MIN_NEAR_SAMPLES)return null;
        return pcm.from(wordEnd);
    }
    void reset(){pcm.clear();pos=count=0;end=-1;}
}
