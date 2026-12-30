package com.honorassistant.mwwlab;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import android.os.Process;

public final class WakeService extends Service {
    static volatile WakeService instance;
    private static volatile String lastReport="Остановлено. Выберите модель.";
    private static final String CHANNEL="wake_lab";
    private static final int RATE=16000,FRAME=320,MAX_SESSION_MS=600000;
    private final AtomicBoolean running=new AtomicBoolean(false);
    private final ArrayBlockingQueue<Packet> queue=new ArrayBlockingQueue<>(20);
    private final AtomicLong epoch=new AtomicLong();
    private volatile AudioRecord record;
    private volatile String error="—",name="—",sha="—",aec="—";
    private volatile long start,finish,initMs,workerNs,processCpuStart;
    private volatile int audioBuffer,readErrors;
    private volatile long pssKb,stopPending;
    private volatile String clientSilenced="unknown";
    private volatile boolean wakeHeld;
    private volatile String cpuMask="—";
    private PowerManager power;
    private PowerManager.WakeLock lock;
    volatile Trials trials;
    volatile boolean ready;
    private int pct,size;
    private final Metrics metrics=new Metrics();
    private volatile Thread capture;
    static final String[] MODES={"UI","HOME","SCREEN_OFF"};
    static final class Packet {
        final short[] pcm; final long index,epoch,at; final int mode;
        Packet(short[] pcm,long index,long epoch,long at,int mode){this.pcm=pcm;this.index=index;this.epoch=epoch;this.at=at;this.mode=mode;}
    }
    static final class Metrics{
        final long[] rx=new long[3],decoded=new long[3],dropped=new long[3],zero=new long[3],infer=new long[3],hits=new long[3],maxAge=new long[3],maxPeak=new long[3],maxReadGap=new long[3];
        final double[] score=new double[3];final long[][] histogram=new long[3][102];
        final ArrayDeque<String> events=new ArrayDeque<>();
        long resets,overflow,stale;
        synchronized void receive(int mode,short[] pcm,long gap){rx[mode]++;maxReadGap[mode]=Math.max(maxReadGap[mode],gap);int p=0;for(short v:pcm)p=Math.max(p,Math.abs((int)v));if(p==0)zero[mode]++;maxPeak[mode]=Math.max(maxPeak[mode],p);}
        synchronized void drop(Packet p){dropped[p.mode]++;}
        synchronized void tick(Packet p,long age,long ms,long n,double peak) {
            decoded[p.mode]++;infer[p.mode]+=n;maxAge[p.mode]=Math.max(maxAge[p.mode],age);
            score[p.mode]=Math.max(score[p.mode],peak);histogram[p.mode][(int)Math.min(101,ms)]++;
        }
        synchronized void hit(Packet p,long elapsed,double score){
            hits[p.mode]++;
            event(String.format(Locale.ROOT,"%dms/%s HIT score=%.3f sample=%d",elapsed,MODES[p.mode],score,p.index*FRAME));
        }
        synchronized void event(String s){if(events.size()==64)events.removeFirst();events.addLast(s);}
        synchronized void reset(){resets++;}
        synchronized void overflow(){overflow++;}
        synchronized void stale(){stale++;}
        long p95(int mode){long total=0,acc=0;for(long n:histogram[mode])total+=n;if(total==0)return -1;long q=(total*95+99)/100;for(int i=0;i<histogram[mode].length;i++){acc+=histogram[mode][i];if(acc>=q)return i;}return -1;}
    }
    @Override public void onCreate(){
        super.onCreate();power=(PowerManager)getSystemService(POWER_SERVICE);
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"Honor Wake Lab",NotificationManager.IMPORTANCE_LOW));
        instance=this;
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null){stopSelf();return START_NOT_STICKY;}
        if("stop".equals(i.getAction())){requestStop();if(!running.get()&&start==0)stopSelf();return START_NOT_STICKY;}
        if(!running.compareAndSet(false,true))return START_NOT_STICKY;
        start=SystemClock.elapsedRealtime();processCpuStart=Process.getElapsedCpuTime();
        Intent open=new Intent(this,MainActivity.class);
        PendingIntent pi=PendingIntent.getActivity(this,1,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent end=PendingIntent.getService(this,2,new Intent(this,WakeService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
        Notification n=new Notification.Builder(this,CHANNEL).setContentTitle("Honor Wake Lab")
            .setContentText("Микрофон: локальный тест KWS, до 10 минут").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi).setOngoing(true).addAction(new Notification.Action.Builder(null,"Стоп",end).build()).build();
        if(Build.VERSION.SDK_INT>=29)startForeground(1,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);else startForeground(1,n);
        boolean alisa=i.getBooleanExtra("alisa",false);
        pct=i.getIntExtra("pct",90);size=i.getIntExtra("size",10);
        Thread t=new Thread(()->runTest(alisa),"mww-decode");t.start();
        return START_NOT_STICKY;
    }
    void requestStop(){
        running.set(false);
        AudioRecord r=record;
        if(r!=null) try{r.stop();}catch(RuntimeException ignored){}
    }
    private int mode(){return power!=null&&!power.isInteractive()?2:(MainActivity.visible?0:1);}
    private void captureLoop(AudioRecord r){
        try{Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);}catch(Exception ignored){}
        long index=0,last=SystemClock.elapsedRealtime();
        try {
            while(running.get()){
                if(SystemClock.elapsedRealtime()-start>=MAX_SESSION_MS){running.set(false);break;}
                short[] pcm=new short[FRAME];int offset=0;
                while(offset<FRAME&&running.get()){
                    int n=r.read(pcm,offset,FRAME-offset,AudioRecord.READ_BLOCKING);
                    if(n<=0){if(running.get()){readErrors++;throw new IllegalStateException("AudioRecord.read="+n);}return;}
                    offset+=n;
                }
                if(offset!=FRAME)break;
                long now=SystemClock.elapsedRealtime();int m=mode();metrics.receive(m,pcm,now-last);last=now;
                Packet p=new Packet(pcm,index++,epoch.get(),now,m);
                if(!queue.offer(p)){
                    epoch.incrementAndGet();metrics.overflow();metrics.drop(p);
                    ArrayList<Packet> old=new ArrayList<>();queue.drainTo(old);for(Packet x:old)metrics.drop(x);
                }
            }
        }catch(RuntimeException e){if(running.get()){error="capture: "+e.getMessage();running.set(false);}}
    }
    private void runTest(boolean useAlisa){
        Detector detector=null;AcousticEchoCanceler ec=null;ToneGenerator tone=null;AudioRecord r=null;
        long cpu0=Debug.threadCpuTimeNanos();
        try {
            try{Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND);}catch(Exception ignored){}
            cpuMask=readCpuMask();
            lock=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"HonorWakeLab:probe");lock.acquire(MAX_SESSION_MS+30000);wakeHeld=lock.isHeld();
            ModelSpec spec=ModelSpec.load(this,useAlisa);name=spec.name;sha=spec.sha;
            if(useAlisa)trials=new Trials(pct,size,new SilenceStudy(()->new SilenceStudy.Run(){
                final Detector replay=new Detector(spec);
                public double feed(short[] samples,int pos){
                    long old=replay.inferences;
                    replay.feed(samples,pos,pos/16+10);
                    return replay.inferences==old?-1:replay.average;
                }
                public void close(){replay.close();}
            },Debug::threadCpuTimeNanos));
            long t0=SystemClock.elapsedRealtime();detector=new Detector(spec);initMs=SystemClock.elapsedRealtime()-t0;
            int min=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
            if(min<=0)throw new IllegalStateException("Invalid input buffer size "+min);
            audioBuffer=Math.max(min,FRAME*2*4);
            r=new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()).setBufferSizeInBytes(audioBuffer).build();
            record=r;
            if(r.getState()!=AudioRecord.STATE_INITIALIZED)throw new IllegalStateException("AudioRecord not initialized");
            if(AcousticEchoCanceler.isAvailable()){
                ec=AcousticEchoCanceler.create(r.getAudioSessionId());
                if(ec!=null){int rc=ec.setEnabled(true);aec="enabled="+ec.getEnabled()+" control="+ec.hasControl()+" rc="+rc;}
            }
            try{tone=new ToneGenerator(AudioManager.STREAM_MUSIC,65);}catch(RuntimeException e){metrics.event("CUE_UNAVAILABLE");}
            if(!running.get())return;
            r.startRecording();
            if(r.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new IllegalStateException("AudioRecord did not start");
            final AudioRecord rr=r;
            capture=new Thread(()->captureLoop(rr),"mww-capture");capture.start();
            long expected=-1,decoderEpoch=0,lastResource=0;
            while(running.get()){
                if(SystemClock.elapsedRealtime()-start>=MAX_SESSION_MS){running.set(false);break;}
                Packet p=queue.poll(200,TimeUnit.MILLISECONDS);
                if(p==null){workerNs=Debug.threadCpuTimeNanos()-cpu0;continue;}
                if(p.epoch!=epoch.get()){metrics.drop(p);continue;}
                if(p.epoch!=decoderEpoch||(expected!=-1&&p.index!=expected)){
                    detector.close();detector=new Detector(spec);metrics.reset();if(trials!=null)trials.reset();decoderEpoch=p.epoch;
                }
                expected=p.index+1;
                long decodeAt=SystemClock.elapsedRealtime(),before=detector.inferences;
                if(trials!=null)trials.append(p.pcm,p.at-10);
                boolean hit=false;
                double packetPeak=0;
                for(int offset=0;offset<320;offset+=160){
                    long t=p.index*20+10+offset/16;
                    long prev=detector.inferences;
                    boolean detected=detector.feed(p.pcm,offset,t);
                    if(detector.inferences==prev)continue;
                    if(p.epoch!=epoch.get()||!running.get()){metrics.stale();break;}
                    if(trials!=null)detected=trials.evaluate(detector.current,t,p.at-10+offset/16,p.mode);
                    double avg=trials==null?detector.average:trials.gates[5].average;
                    packetPeak=Math.max(packetPeak,avg);
                    hit|=detected;
                    ready=true;
                }
                long millis=SystemClock.elapsedRealtime()-decodeAt;
                metrics.tick(p,decodeAt-p.at,millis,detector.inferences-before,packetPeak);
                if(hit&&running.get()){
                    metrics.hit(p,SystemClock.elapsedRealtime()-start,packetPeak);
                    if(tone!=null)tone.startTone(ToneGenerator.TONE_PROP_BEEP,110);
                }
                workerNs=Debug.threadCpuTimeNanos()-cpu0;
                if(decodeAt-lastResource>=5000){
                    lastResource=decodeAt;pssKb=Debug.getPss();
                    if(Build.VERSION.SDK_INT>=29)try {
                        AudioRecordingConfiguration cfg=r.getActiveRecordingConfiguration();
                        clientSilenced=cfg==null?"unknown":String.valueOf(cfg.isClientSilenced());
                    }catch(RuntimeException ignored){}
                }
            }
        }catch(Throwable e){error=e.getClass().getSimpleName()+": "+String.valueOf(e.getMessage());}
        finally {
            ready=false;if(trials!=null)trials.stop();
            running.set(false);
            if(r!=null)try{r.stop();}catch(Exception ignored){}
            Thread c=capture;if(c!=null){try{c.join(1500);}catch(InterruptedException ignored){Thread.currentThread().interrupt();}}
            stopPending=queue.size();queue.clear();
            if(ec!=null)ec.release();
            if(r!=null)r.release();
            record=null;
            if(tone!=null)tone.release();
            if(detector!=null)try{detector.close();}catch(RuntimeException ignored){}
            if(trials!=null)trials.drain();
            if(lock!=null&&lock.isHeld())lock.release();wakeHeld=false;
            pssKb=Debug.getPss();finish=SystemClock.elapsedRealtime();
            lastReport=makeReport();
            new Handler(Looper.getMainLooper()).post(()->{stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});
        }
    }
    static String readCpuMask(){
        try{for(String s:java.nio.file.Files.readAllLines(java.nio.file.Paths.get("/proc/thread-self/status")))if(s.startsWith("Cpus_allowed_list:"))return s.substring(s.indexOf(':')+1).trim();}catch(Exception ignored){}
        return "—";
    }
    static String report(){WakeService s=instance;return s==null?lastReport:s.makeReport();}
    private String makeReport(){
        long end=finish==0?SystemClock.elapsedRealtime():finish,elapsed=Math.max(1,end-start);
        synchronized(metrics){
            StringBuilder b=new StringBuilder();
            if(trials!=null)b.append(trials.report());
            b.append("Honor Wake Lab 0.3.0\n").append(running.get()?"СЛУШАЕТ (или инициализируется)":"ОСТАНОВЛЕНО").append("\nMODEL=").append(name).append("\nSHA256=").append(sha)
                .append("\nPCM=16000 mono PCM16 20ms • frontend 10ms • CPU threads 1")
                .append("\nAEC=").append(aec).append("; BUFFER_BYTES=").append(audioBuffer)
                .append("\nUPTIME_S=").append(elapsed/1000).append("; MODE=").append(MODES[mode()])
                .append("; MODEL_INIT_MS=").append(initMs)
                .append("\nQUEUE=").append(queue.size()).append("; OVERFLOWS=").append(metrics.overflow).append("; RESETS=").append(metrics.resets).append("; STALE=").append(metrics.stale).append("; STOP_PENDING=").append(stopPending)
                .append("\nCPU_MASK_AT_START=").append(cpuMask).append("; WORKER_CPU_MS=").append(workerNs/1000000)
                .append("; PROCESS_CPU_PERCENT=").append(String.format(Locale.ROOT,"%.2f",100.0*(Process.getElapsedCpuTime()-processCpuStart)/elapsed))
                .append("\nPSS_KB=").append(pssKb).append("; WAKE_LOCK=").append(wakeHeld)
                .append("; BATTERY_EXEMPT=").append(power!=null&&power.isIgnoringBatteryOptimizations(getPackageName()))
                .append("; MIC_CLIENT_SILENCED=").append(clientSilenced).append("; READ_ERRORS=").append(readErrors).append("; ERROR=").append(error).append("\n");
            for(int m=0;m<3;m++){
                b.append("\n").append(MODES[m]).append(": RX=").append(metrics.rx[m]).append("; DECODED=").append(metrics.decoded[m]).append("; DROPPED=").append(metrics.dropped[m])
                    .append("; ZERO=").append(metrics.zero[m]).append("; MIC_PEAK=").append(metrics.maxPeak[m])
                    .append("; INFER=").append(metrics.infer[m]).append("; HITS=").append(metrics.hits[m])
                    .append("; PEAK_SCORE=").append(String.format(Locale.ROOT,"%.3f",metrics.score[m]))
                    .append("; DECODE_P95_MS=").append(metrics.p95(m)).append("; QUEUE_MAX_AGE_MS=").append(metrics.maxAge[m])
                    .append("; READ_GAP_MAX_MS=").append(metrics.maxReadGap[m]);
            }
            b.append("\n\nEVENTS\n");for(String s:metrics.events)b.append(s).append('\n');
            return b.toString();
        }
    }
    @Override public void onDestroy(){requestStop();if(instance==this)instance=null;super.onDestroy();}
}
