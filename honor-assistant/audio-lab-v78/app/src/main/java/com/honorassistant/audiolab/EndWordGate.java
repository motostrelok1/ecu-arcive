package com.honorassistant.audiolab;

import java.util.Locale;
import java.util.regex.Pattern;

/** Final confidence and word timings are required. A detached marker can be
 * followed by background transcription: do not require silence of the entire room. */
final class EndWordGate {
    private static final double GAP = 0.20;
    private static final Pattern TAIL=Pattern.compile("(?iu)(?:^|\\s|[,;.!?])при[её]м[.!?…;,\\s]*$");
    private static boolean marker(String w){return w!=null&&(w.equalsIgnoreCase("прием")||w.equalsIgnoreCase("приём"));}
    static boolean partialSuffix(String partial) {
        if(partial==null||partial.isBlank())return false;
        String[] words=partial.trim().split("\\s+");
        return marker(words[words.length-1]);
    }
    static boolean partialCandidate(String partial) {
        if(partial==null||partial.isBlank())return false;
        for(String word:partial.trim().split("\\s+"))if(marker(word))return true;
        return false;
    }
    static int index(String text,String[] words,double[] confidence,double[] starts,double[] ends) {
        if(text==null||words==null||confidence==null||starts==null||ends==null||
            words.length==0||words.length!=confidence.length||words.length!=starts.length||words.length!=ends.length||
            !text.trim().toLowerCase(Locale.ROOT).equals(String.join(" ",words).toLowerCase(Locale.ROOT)))return -1;
        for(int i=0;i<words.length;i++){
            if(!marker(words[i])||!Double.isFinite(confidence[i])||confidence[i]<WakeWordGate.MIN_CONFIDENCE||confidence[i]>1||
                !Double.isFinite(starts[i])||!Double.isFinite(ends[i])||starts[i]<0||ends[i]<=starts[i])continue;
            if(i>0){
                if(words[i-1].matches("(?iu)на|за|про|в|для|повторный|личный|первый"))continue;
                double gap=starts[i]-ends[i-1];
                if(!Double.isFinite(gap) || gap < (confidence[i]>=0.90 ? 0.12 : GAP))continue;
            }
            // If more speech followed, a distinct pause is required on both sides.
            // Ordinary "приём лекарств" remains an ordinary phrase.
            if(i+1<words.length){
                double after=starts[i+1]-ends[i];
                boolean detached=i>0 && confidence[i]>=0.95 && starts[i]-ends[i-1]>=0.28;
                if(!Double.isFinite(after)||after<(detached?0.08:GAP))continue;
            }
            return i;
        }
        return -1;
    }
    /** Fallback for terminal marker left in a completed VAD/ASR transcript.
     * The configured radio convention reserves a detached terminal word.
     * Preserve common normal expressions, e.g. "записаться на приём". */
    static String stripTerminalMarker(String raw){
        if(raw==null||raw.isBlank())return raw;
        var m=TAIL.matcher(raw.strip());
        if(!m.find()||m.start()==0)return raw;
        String head=raw.strip().substring(0,m.start()).stripTrailing();
        String normal=ConversationStore.normal(head);
        if(normal.isEmpty()||normal.matches(".*(?:^| )(?:на|в|за|про|о|об|по|для|этот|такой|первый|повторный|следующий|личный|платный|бесплатный|врачебный|докторский|технический|боевой|новый|мой|твой|ваш|их|его|ее|один|одиннадцать|одну)$"))return raw;
        // Strip only delimiter punctuation, keep the substantive question.
        return head.replaceFirst("[,;]+$","").stripTrailing();
    }
}
