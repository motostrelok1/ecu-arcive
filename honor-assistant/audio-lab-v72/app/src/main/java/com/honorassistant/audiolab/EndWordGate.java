package com.honorassistant.audiolab;

import java.util.Locale;

/** Exact terminal marker only, not substrings. A pause before the marker
 * distinguishes a radio-style "приём" from a word inside an ordinary question. */
final class EndWordGate {
    private static boolean marker(String w){
        return w!=null&&(w.equalsIgnoreCase("прием")||w.equalsIgnoreCase("приём"));
    }
    static boolean partialSuffix(String partial) {
        if(partial==null||partial.isBlank())return false;
        String[] words=partial.trim().split("\\s+");
        return marker(words[words.length-1]);
    }
    static int index(String text,String[] words,double[] confidence,double[] starts,double[] ends) {
        if(text==null||words==null||confidence==null||starts==null||ends==null||
            words.length==0||words.length!=confidence.length||words.length!=starts.length||words.length!=ends.length||
            !text.trim().toLowerCase(Locale.ROOT).equals(String.join(" ",words).toLowerCase(Locale.ROOT)))return -1;
        int i=words.length-1;
        if(!marker(words[i])||!Double.isFinite(confidence[i])||confidence[i]<WakeWordGate.MIN_CONFIDENCE||confidence[i]>1||
            !Double.isFinite(starts[i])||!Double.isFinite(ends[i])||starts[i]<0||ends[i]<starts[i])return -1;
        if(i>0&&(!Double.isFinite(ends[i-1])||starts[i]-ends[i-1]<0.20))return -1;
        return i;
    }
}
