package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;
public class BargeGateTest {
 @Test public void rejectsEchoAndIndividualBlips(){
  BargeGate g=new BargeGate();short[] b=new short[320];
  for(int i=0;i<50;i++)assertNull(g.add(b,320,-80,-30));
  for(int i=0;i<5;i++)assertNull(g.add(b,320,-22,-25));
  assertNull(g.add(b,320,-80,-25));
  for(int i=0;i<5;i++)assertNull(g.add(b,320,-22,-25));
 }
 @Test public void sustainedDoubleTalkKeepsOnset(){
  BargeGate g=new BargeGate();short[] b=new short[320];Arrays.fill(b,(short)800);
  for(int i=0;i<5;i++)assertNull(g.add(b,320,-28,-30));
  short[] seed=g.add(b,320,-28,-30);assertNotNull(seed);
  assertEquals(1920,seed.length);assertEquals(800,seed[0]);
  assertNull(g.add(b,320,-28,-30));
 }
 @Test public void ignoresLoudReferenceLeak(){
  BargeGate g=new BargeGate();short[] b=new short[320];
  for(int i=0;i<30;i++)assertNull(g.add(b,320,-35,-10));
 }
 @Test public void gateSeedFeedsVadWithoutLosingOnset(){
  BargeGate gate=new BargeGate();short[] b=new short[320];Arrays.fill(b,(short)2500);
  for(int i=0;i<5;i++)assertNull(gate.add(b,320,-22,-30));
  short[] seed=gate.add(b,320,-22,-30);
  VadSession vad=new VadSession(10,1200,-80,-45);
  vad.add(seed,seed.length);
  for(int i=0;i<20;i++)vad.add(b,b.length);
  short[] quiet=new short[320];for(int i=0;i<60;i++)vad.add(quiet,quiet.length);
  assertEquals("DONE",vad.getStateName());
  short[] result=vad.takeCompleted();assertNotNull(result);assertEquals(2500,result[0]);assertNull(vad.takeCompleted());
 }
}
