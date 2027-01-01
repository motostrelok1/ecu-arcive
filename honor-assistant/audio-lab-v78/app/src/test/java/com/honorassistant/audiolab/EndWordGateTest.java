package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

public class EndWordGateTest {
 @Test public void acceptsStandaloneMarkerAndPausedSuffix(){
  assertTrue(EndWordGate.partialSuffix("сколько времени приём"));
  assertEquals(0,EndWordGate.index("прием",new String[]{"прием"},new double[]{.99},new double[]{.1},new double[]{.7}));
  assertEquals(1,EndWordGate.index("время приём",new String[]{"время","приём"},new double[]{.98,.91},new double[]{0,.85},new double[]{.5,1.3}));
 }
 @Test public void rejectsOrdinaryUsageAndAmbiguousMarker(){
  assertFalse(EndWordGate.partialSuffix("приемник"));
  assertEquals(-1,EndWordGate.index("прием лекарств",new String[]{"прием","лекарств"},new double[]{.99,.99},new double[]{0,.55},new double[]{.45,1}));
  assertEquals(-1,EndWordGate.index("на прием",new String[]{"на","прием"},new double[]{.99,.99},new double[]{0,.25},new double[]{.20,1}));
  assertEquals(-1,EndWordGate.index("прием",new String[]{"прием"},new double[]{.6},new double[]{0},new double[]{.6}));
 }
 @Test public void trimsMarkerEvenWithTrailingNoise(){
  VadSession v=new VadSession(10,1200,-80,-45);
  short[] say=new short[320];Arrays.fill(say,(short)2200);
  for(int i=0;i<30;i++)v.add(say,say.length);
  short[] marker=new short[320];Arrays.fill(marker,(short)3000);
  for(int i=0;i<20;i++)v.add(marker,marker.length);
  assertEquals(VadSession.EndResult.CUT,v.finishBeforeTail(20*320L));
  assertEquals("DONE",v.getStateName());short[] pcm=v.takeCompleted();
  assertEquals(30*320,pcm.length);assertEquals(2200,pcm[pcm.length-1]);
  assertNull(v.takeCompleted());
 }
 @Test public void markerWithoutQuestionCreatesNoCommand(){
  VadSession v=new VadSession(10,1200,-80,-45);
  short[] marker=new short[320];Arrays.fill(marker,(short)3000);
  for(int i=0;i<20;i++)v.add(marker,marker.length);
  assertEquals(VadSession.EndResult.EMPTY,v.finishBeforeTail(20*320L));
  assertNull(v.takeCompleted());
 }

 @Test public void detachedMarkerCanPrecedeContinuingBackgroundWords(){
  assertEquals(1,EndWordGate.index("время приём видео",new String[]{"время","приём","видео"},new double[]{.99,.98,.92},new double[]{0,.85,1.4},new double[]{.5,1.3,1.8}));
  assertEquals(-1,EndWordGate.index("на приём врача",new String[]{"на","приём","врача"},new double[]{.99,.98,.92},new double[]{0,.85,1.4},new double[]{.5,1.3,1.8}));
 }
}
