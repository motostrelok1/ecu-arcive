package com.honorassistant.audiolab;
import java.util.*;
public class ReadyRepliesTest {
 @org.junit.Test public void rotateAndCapture(){
  ReadyReplies r=new ReadyReplies();String prev="";
  for(int i=0;i<1000;i++){
   Set<String> bag=new HashSet<>();
   for(int j=0;j<12;j++){String line=r.next();assert bag.add(line);assert !prev.equals(line);prev=line;}
  }
  for(int seconds:new int[]{5,10,15,20}){
   VadSession v=new VadSession(10,1200,-80,-45,seconds);
   short[] silence=new short[320];
   for(int j=0;j<50*seconds-1;j++)v.add(silence,320);
   assert v.getStateName().equals("WAITING");
   v.add(silence,320);assert v.getStateName().equals("TIMEOUT");
  }
  assert EndWordGate.index("время приём",new String[]{"время","приём"},new double[]{.99,.95},new double[]{0,.65},new double[]{.5,1.2})==1;
  assert EndWordGate.index("на приём",new String[]{"на","приём"},new double[]{.99,.95},new double[]{0,.85},new double[]{.5,1.2})==-1;
  assert EndWordGate.stripTerminalMarker("Сколько времени, приём?").equals("Сколько времени");
  assert EndWordGate.stripTerminalMarker("Запись на приём").equals("Запись на приём");
 }
}
