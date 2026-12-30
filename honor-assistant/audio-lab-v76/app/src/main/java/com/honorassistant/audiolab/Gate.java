package com.honorassistant.audiolab;
final class Gate {
    private final double cutoff;
    private final double[] ring;
    private int next,count;
    private double sum;
    double average,peak;
    private boolean armed=true;
    private long last=-1200;
    Gate(double cutoff,int window) {
        if(!Double.isFinite(cutoff)||cutoff<=0||cutoff>1||window<1||window>100) throw new IllegalArgumentException("Invalid gate");
        this.cutoff=cutoff; ring=new double[window];
    }
    boolean update(double p,long ms) {
        if(!Double.isFinite(p)||p<0||p>1) throw new IllegalArgumentException("Invalid score");
        if(count==ring.length) sum-=ring[next]; else count++;
        ring[next]=p; sum+=p; next=(next+1)%ring.length;
        if(count!=ring.length) return false;
        average=sum/count; peak=Math.max(peak,average);
        if(!armed && average<Math.max(0,cutoff-0.10)) armed=true;
        if(armed && average>=cutoff && ms-last>=1200) { armed=false;last=ms;return true; }
        return false;
    }
}
