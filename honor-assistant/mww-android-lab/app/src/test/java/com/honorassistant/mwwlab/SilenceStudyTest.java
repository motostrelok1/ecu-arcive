package com.honorassistant.mwwlab;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;
public class SilenceStudyTest {
    private SilenceStudy.Factory synthetic(int delay){
        return ()->new SilenceStudy.Run(){
            int zero;
            public double feed(short[] data,int pos){
                if(pos<SilenceStudy.PRE)return -1;
                zero=data[pos]==0?zero+10:0;
                return zero>=delay?.95:.1;
            }
            public void close(){}
        };
    }
    @Test public void pairedBranchesAndTiming(){
        short[] input=new short[96000];Arrays.fill(input,(short)300);
        short[] original=input.clone();
        SilenceStudy.Result result=SilenceStudy.compare(input,input.length,synthetic(150));
        assertArrayEquals(original,input);
        assertEquals(43,result.cuts);assertEquals(43,result.pairedGain);
        assertArrayEquals(new int[]{-1,-1,300,300},result.first);
        assertEquals(300,result.peakPcm);
    }
    @Test public void identicalTailsHaveNoGain(){
        short[] input=new short[96000];
        SilenceStudy.Result result=SilenceStudy.compare(input,input.length,synthetic(100));
        assertEquals(0,result.pairedGain);assertEquals(0,result.pairedLoss);
        assertArrayEquals(new int[]{400,300,300,300},result.first);
    }
    @Test public void asynchronousCountsAndInvalidData(){
        SilenceStudy study=new SilenceStudy(synthetic(250),System::nanoTime);
        short[] a=new short[96000];Arrays.fill(a,(short)9);
        study.submit(0,0,true,false,a,a.length);
        study.submit(1,0,true,true,new short[96000],96000);
        study.submit(0,1,false,true,new short[20],20);
        study.close();
        assertArrayEquals(new short[96000],a);
        assertTrue(study.report().contains("PENDING=0 INVALID=1"));
        assertTrue(study.report().contains("S300 CMD=1/1 NEG=1/1"));
        assertTrue(study.report().contains("LIVE CMD=0/1 NEG=1/1"));
    }
    @Test public void guidedTestsDoNotBeep(){
        Trials t=new Trials(90,10);
        t.start(0,0);
        for(int i=0;i<400;i++)assertFalse(t.evaluate(i>=90&&i<120?.99:0,i*30,i*30,0));
        assertEquals(1,t.success[0][0]);
    }
}
