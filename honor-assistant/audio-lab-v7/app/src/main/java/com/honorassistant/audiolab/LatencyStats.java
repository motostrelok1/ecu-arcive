package com.honorassistant.audiolab;
import java.util.Arrays;
final class LatencyStats {
    private final long[] values=new long[128];
    private int size,next;
    void add(long v){if(v<0)return;values[next]=v;next=(next+1)%values.length;size=Math.min(values.length,size+1);}
    int size(){return size;}
    long percentile(int p){if(size==0)return -1;long[] copy=Arrays.copyOf(values,size);Arrays.sort(copy);return copy[Math.max(0,Math.min(size-1,(int)Math.ceil(p*size/100.0)-1))];}
    String report(){return "n="+size+";p50="+percentile(50)+";p95="+percentile(95);}
}
