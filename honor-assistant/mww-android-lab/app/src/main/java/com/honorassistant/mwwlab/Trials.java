package com.honorassistant.mwwlab;
import java.util.*;

/** One inference stream, independent rolling gates. Guided scores are per complete opportunity. */
final class Trials {
    static final String[][] prompts={
        {"Алиса сколько сейчас времени","Алиса какая завтра погода","Алиса сколько будет два плюс два","Алиса расскажи анекдот","Алиса поставь таймер на пять минут"},
        {"Алина","Алисия","Василиса","Отлично","Сегодня хорошая погода"}
    };
    static final long STEP=6000;
    final double[] threshold={.90,.90,.80,.75,.65,.90};
    final int[] window={10,5,5,3,3,10};
    final Gate[] gates=new Gate[6];
    final long[][] counts=new long[3][6];
    final double[][] max=new double[3][6];
    final int[][] success=new int[2][6];
    final int[] complete=new int[2];
    final ArrayDeque<String> history=new ArrayDeque<>();
    final double[] peaks=new double[6];
    final int[] hits=new int[6];
    private final SilenceStudy study;
    private short[] pcm;
    private int length;
    private int group=-1,slot;
    private long begin,last;
    private int evaluations;
    private boolean broken;
    private String message="Свободное прослушивание";
    Trials(int pct,int size){this(pct,size,null);}
    Trials(int pct,int size,SilenceStudy study){
        this.study=study;
        if(pct<50||pct>99||size<1||size>20)throw new IllegalArgumentException();
        threshold[5]=pct/100.0;window[5]=size;reset();
    }
    synchronized void reset(){
        for(int i=0;i<6;i++)gates[i]=new Gate(threshold[i],window[i]);
        broken=true;
    }
    synchronized void append(short[] data,long at){
        if(study==null||!active()||at<begin)return;
        while(active()&&at>=begin+STEP)finishSlot();
        if(!active())return;
        if(pcm==null)pcm=new short[16*6300];
        if(length+data.length>pcm.length){broken=true;return;}
        System.arraycopy(data,0,pcm,length,data.length);
        length+=data.length;
    }
    synchronized boolean busy(){return study!=null&&study.busy();}
    void drain(){if(study!=null)study.close();}
    synchronized boolean active(){return group>=0;}
    synchronized boolean start(int type,long now){
        if(active()||busy()||type<0||type>1)return false;
        group=type;slot=0;begin=now+2000;clearSlot();return true;
    }
    private void clearSlot(){Arrays.fill(peaks,0);Arrays.fill(hits,0);evaluations=0;broken=false;}
    synchronized String prompt(long now){
        if(!active())return busy()?"Завершаю сравнение…":message;
        long left=now-begin;
        if(left<0)return "Приготовьтесь…";
        if(left>=STEP)return "Обработка…";
        return (slot+1)+"/5  "+(left<4500?prompts[group][slot]:"Пауза…");
    }
    private void finishSlot(){
        boolean ok=!broken&&evaluations>0;
        if(study!=null){
            study.submit(group,slot,ok,hits[0]>0,pcm==null?new short[0]:pcm,length);
            pcm=null;length=0;
        }
        if(ok)complete[group]++;
        StringBuilder b=new StringBuilder(group==0?"CMD":"NEG").append(slot+1).append(ok?"":" INVALID");
        for(int i=0;i<6;i++){
            if(ok&&hits[i]>0)success[group][i]++;
            b.append(String.format(Locale.US," %c=%.3f/%d",'A'+i,peaks[i],hits[i]));
        }
        if(history.size()==50)history.removeFirst();
        history.add(b.toString());
        begin+=STEP;clearSlot();
        if(++slot==5){message=group==0?"Команды завершены. Нажмите «Похожие слова».":"Серия завершена. Скопируйте отчёт.";group=-1;}
    }
    synchronized void stop(){if(pcm!=null)Arrays.fill(pcm,(short)0);pcm=null;length=0;if(active()){message="Серия прервана";group=-1;}}
    synchronized boolean evaluate(double score,long audioMs,long at,int mode){
        if(last!=0&&at-last>250&&active()&&at>=begin)broken=true;
        last=at;
        while(active()&&at>=begin+STEP)finishSlot();
        boolean marked=active()&&at>=begin;
        if(marked)evaluations++;
        boolean cue=false;
        for(int i=0;i<6;i++){
            boolean detected=gates[i].update(score,audioMs);
            double avg=gates[i].average;
            max[mode][i]=Math.max(max[mode][i],avg);
            if(detected)counts[mode][i]++;
            if(marked){peaks[i]=Math.max(peaks[i],avg);if(detected)hits[i]++;}
            if(i==5)cue=detected;
        }
        return cue && !marked;
    }
    synchronized String report(){
        StringBuilder b=new StringBuilder("Профили • команды / ложные • события UI, HOME, OFF • пики\n");
        for(int i=0;i<6;i++)b.append(String.format(Locale.US,"%c %.2f×%d CMD=%d/%d NEG=%d/%d HIT=%d,%d,%d MAX=%.3f,%.3f,%.3f%n",
            'A'+i,threshold[i],window[i],success[0][i],complete[0],success[1][i],complete[1],counts[0][i],counts[1][i],counts[2][i],max[0][i],max[1][i],max[2][i]));
        b.append("Попытки: пик/события. В сериях звук выключен.\n");
        for(String line:history)b.append(line).append('\n');
        return (study==null?"":study.report())+b.toString();
    }
}
