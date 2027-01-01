package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

public class BargeGateTest {
 @Test public void loudSpeechWithoutVerifiedWakeNeverInterrupts(){
  BargeGate g=new BargeGate();short[] b=new short[320];
  for(int i=0;i<30;i++)g.add(i*320L,b,320,-20,-25);
  assertNull(g.confirm(false,0,3200));
 }
 @Test public void confirmedWakeKeepsOnlySpeechAfterItsBoundary(){
  BargeGate g=new BargeGate();short[] b=new short[320];
  Arrays.fill(b,(short)1000);
  for(int i=0;i<12;i++)g.add(i*320L,b,320,-25,-30);
  Arrays.fill(b,(short)2000);
  for(int i=12;i<16;i++)g.add(i*320L,b,320,-25,-30);
  short[] out=g.confirm(true,320,3840);
  assertNotNull(out);assertEquals(1280,out.length);assertEquals(2000,out[0]);
 }
 @Test public void lowEchoAndOutOfRangeBoundaryCannotInterrupt(){
  BargeGate g=new BargeGate();short[] b=new short[320];
  for(int i=0;i<20;i++)g.add(i*320L,b,320,-80,-15);
  assertNull(g.confirm(true,0,3200));
  g.reset();
  for(int i=0;i<20;i++)g.add(i*320L,b,320,-22,-25);
  assertNull(g.confirm(true,100,8000));
  assertNull(g.confirm(true,-1,3200));
 }
 @Test public void staleHistoryAndDiscontinuityAreRejected(){
  BargeGate g=new BargeGate();short[] b=new short[320];
  for(int i=0;i<300;i++)g.add(i*320L,b,320,-20,-25);
  assertNull(g.confirm(true,0,3200));
  g.add(100000L,b,320,-20,-25);
  assertNull(g.confirm(true,90000,99500));
 }
 @Test public void loudEchoRelativeToReferenceRejected(){
  BargeGate g=new BargeGate();short[] b=new short[320];
  for(int i=0;i<20;i++)g.add(i*320L,b,320,-35,-10);
  assertNull(g.confirm(true,0,3200));
 }

 @Test public void nearSpeechAboveResidualEchoCanInterruptOnlyWithVerifiedWake(){
  BargeGate g=new BargeGate();short[] b=new short[320];
  for(int i=0;i<30;i++)g.add(i*320L,b,320,-64,-12);
  for(int i=30;i<55;i++)g.add(i*320L,b,320,-35,-12);
  assertNotNull(g.confirm(true,9600,16000));
  assertNull(g.confirm(false,9600,16000));
 }
 @Test public void constantResidualDoesNotQualify(){
  BargeGate g=new BargeGate();short[] b=new short[320];
  for(int i=0;i<55;i++)g.add(i*320L,b,320,-35,-12);
  assertNull(g.confirm(true,9600,16000));
 }
}
