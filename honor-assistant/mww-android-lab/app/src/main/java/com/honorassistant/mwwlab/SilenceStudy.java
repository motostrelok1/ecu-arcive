package com.honorassistant.mwwlab;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

/** Off the capture path. Each paired run has identical context and an independent model state. */
final class SilenceStudy {
    static final int PRE=24000,TAIL=4800,STEP=1600;
    interface Run extends AutoCloseable {
        double feed(short[] pcm,int offset);
        void close();
    }
    interface Factory {Run open();}
    static final class Result {
        final double[] peaks=new double[4];
        final int[] first={-1,-1,-1,-1};
        int cuts,pairedGain,pairedLoss,peakPcm;
        long nanos,maxNs,firstDecisionNs=-1;
        void add(int index,double score,int at){
            peaks[index]=Math.max(peaks[index],score);
            if(first[index]<0&&score>=.90)first[index]=at;
        }
    }
    static Result compare(short[] data,int length,Factory factory){
        Result r=new Result();
        short[] frame=new short[PRE+TAIL];
        try{
            for(int i=0;i<length;i++)r.peakPcm=Math.max(r.peakPcm,Math.abs((int)data[i]));
            for(int cut=3*STEP;cut<=45*STEP && cut+TAIL<=length;cut+=STEP){
                if(Thread.currentThread().isInterrupted())throw new CancellationException();
                Arrays.fill(frame,(short)0);
                int n=Math.min(PRE,cut);
                System.arraycopy(data,cut-n,frame,PRE-n,n+TAIL);
                boolean real=false,silent=false;
                for(int branch=0;branch<2;branch++){
                    if(branch==1)Arrays.fill(frame,PRE,PRE+TAIL,(short)0);
                    long started=System.nanoTime();
                    try(Run run=factory.open()){
                        for(int pos=0;pos<PRE;pos+=160)run.feed(frame,pos);
                        for(int pos=PRE;pos<frame.length;pos+=160){
                            double a=run.feed(frame,pos);
                            if(a<0)continue; // no new inference
                            int tail=(pos-PRE)/16+10;
                            if(branch==0){
                                r.add(0,a,(cut/16)+tail);
                                real|=a>=.90;
                            }else{
                                for(int k=1;k<=3;k++)if(tail<=k*100)r.add(k,a,cut/16);
                                if(a>=.90 && r.firstDecisionNs<0)r.firstDecisionNs=System.nanoTime()-started;
                                silent|=a>=.90;
                            }
                        }
                    }
                    long elapsed=System.nanoTime()-started;
                    r.nanos+=elapsed;r.maxNs=Math.max(r.maxNs,elapsed);
                }
                r.cuts++;
                if(silent&&!real)r.pairedGain++;
                if(real&&!silent)r.pairedLoss++;
            }
            return r;
        }finally{Arrays.fill(frame,(short)0);}
    }
    private final Factory factory;
    private final LongSupplier cpuClock;
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(3),r->new Thread(r,"mww-paired-replay"));
    private final int[][] totals=new int[2][5];
    private final int[] valid=new int[2];
    final ArrayDeque<String> log=new ArrayDeque<>();
    private int pending,invalid,runs;
    private long wall,cpu,worst;
    SilenceStudy(Factory factory,LongSupplier clock){this.factory=factory;cpuClock=clock;}
    private void line(String s){if(log.size()>=30)log.removeFirst();log.add(s);}
    synchronized boolean busy(){return pending>0;}
    synchronized void submit(int group,int slot,boolean ok,boolean baseline,short[] data,int length){
        String label=(group==0?"CMD":"NEG")+(slot+1);
        if(!ok||length<16*5500){invalid++;line(label+" INVALID");Arrays.fill(data,(short)0);return;}
        pending++;
        try{worker.execute(()->{
            try{
                long start=cpuClock.getAsLong();
                Result r=compare(data,length,factory);
                long cost=cpuClock.getAsLong()-start;
                synchronized(this){
                    valid[group]++;
                    if(baseline)totals[group][0]++;
                    for(int k=0;k<4;k++)if(r.first[k]>=0)totals[group][k+1]++;
                    runs+=2*r.cuts;cpu+=cost;wall+=r.nanos;worst=Math.max(worst,r.maxNs);
                    line(String.format(Locale.US,"%s LIVE=%d MIC=%d REAL=%.3f S100=%.3f S200=%.3f S300=%.3f CUT_MS=%d/%d/%d GAIN=%d LOSS=%d FIRST_COMPUTE_MS=%.2f",
                        label,baseline?1:0,r.peakPcm,r.peaks[0],r.peaks[1],r.peaks[2],r.peaks[3],
                        r.first[1],r.first[2],r.first[3],r.pairedGain,r.pairedLoss,r.firstDecisionNs<0?-1:r.firstDecisionNs/1e6));
                }
            }catch(RuntimeException|LinkageError e){synchronized(this){invalid++;line(label+" ERROR "+e.getClass().getSimpleName());}}
            finally{Arrays.fill(data,(short)0);synchronized(this){pending--;}}
        });}catch(RejectedExecutionException e){pending--;invalid++;line(label+" BUSY");Arrays.fill(data,(short)0);}
    }
    void close(){
        worker.shutdown();
        try{if(!worker.awaitTermination(10,TimeUnit.SECONDS))worker.shutdownNow();}
        catch(InterruptedException e){worker.shutdownNow();Thread.currentThread().interrupt();}
    }
    synchronized String report(){
        StringBuilder b=new StringBuilder("SILENCE • 0.90 × 10 • PENDING="+pending+" INVALID="+invalid+"\n");
        String[] labels={"LIVE","REAL","S100","S200","S300"};
        for(int i=0;i<5;i++)b.append(String.format(Locale.US,"%s CMD=%d/%d NEG=%d/%d%n",labels[i],totals[0][i],valid[0],totals[1][i],valid[1]));
        b.append(String.format(Locale.US,"REPLAYS=%d AVG_MS=%.2f MAX_MS=%.2f CPU_MS=%.1f%n",runs,wall/1e6/Math.max(1,runs),worst/1e6,cpu/1e6));
        for(String s:log)b.append(s).append('\n');
        return b.toString();
    }
}
