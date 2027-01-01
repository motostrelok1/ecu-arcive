package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;
public class LatencyStatsTest {
 @Test public void percentilesAndBound(){
  LatencyStats s=new LatencyStats();assertEquals(-1,s.percentile(50));
  s.add(-1);assertEquals(0,s.size());
  for(int i=1;i<=100;i++)s.add(i);
  assertEquals(50,s.percentile(50));assertEquals(95,s.percentile(95));
  for(int i=101;i<=250;i++)s.add(i);
  assertEquals(128,s.size());assertEquals(186,s.percentile(50));
 }
}
