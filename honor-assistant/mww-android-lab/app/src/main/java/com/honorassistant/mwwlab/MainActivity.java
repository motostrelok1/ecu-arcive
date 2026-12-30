package com.honorassistant.mwwlab;
import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.provider.Settings;
import android.view.View;
import android.widget.*;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class MainActivity extends Activity {
    static volatile boolean visible;
    private final Handler h=new Handler(Looper.getMainLooper());
    private TextView status,model;
    private Button positive,negative,settings;
    private TextView prompt;
    private int pct=90,size=10;
    private Button importButton,alisa,jarvis,stop;
    private boolean pendingAlisa, pendingStart, resumed, askedNotifications;
    private String startError;
    private String report(){return startError!=null?startError:WakeService.report();}
    private void fail(String message){pendingStart=false;startError=message;refresh();}
    @Override protected void onSaveInstanceState(Bundle b){
        b.putBoolean("pendingStart",pendingStart);
        b.putBoolean("pendingAlisa",pendingAlisa);
        b.putBoolean("askedNotifications",askedNotifications);
        super.onSaveInstanceState(b);
    }
    private final Runnable tick=new Runnable(){public void run(){refresh();h.postDelayed(this,200);}};
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        if(b!=null){
            pendingStart=b.getBoolean("pendingStart");
            pendingAlisa=b.getBoolean("pendingAlisa");
            askedNotifications=b.getBoolean("askedNotifications");
        }
        LinearLayout outer=new LinearLayout(this);outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(22,24,22,16);
        pct=getPreferences(0).getInt("pct",90);size=getPreferences(0).getInt("size",10);
        TextView title=new TextView(this);title.setText("Honor Wake Lab 0.3.0");title.setTextSize(24);outer.addView(title);
        TextView info=new TextView(this);info.setText("Читайте подсказки без паузы после имени. В сериях сигналы отключены. Аудио только в памяти.");
        info.setTextSize(15);outer.addView(info);
        model=new TextView(this);outer.addView(model);
        importButton=button(outer,"Импорт модели «Алиса» (.tflite)",()-> {
            new android.app.AlertDialog.Builder(this).setTitle("Локальная модель").setMessage(
                "Импортируйте известный файл alisa_mww.tflite только при наличии права использовать его. В APK русские веса не включены. Модель останется в приватной памяти приложения.")
                .setNegativeButton("Отмена",null).setPositiveButton("Выбрать файл",(d,w)->{
                    Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(i,11);
                }).show();
        });
        LinearLayout launch=new LinearLayout(this);outer.addView(launch);
        alisa=button(launch,"Слушать Алису",()->start(true));
        jarvis=button(launch,"Hey Jarvis",()->start(false));
        settings=button(outer,"",()->{
            LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
            NumberPicker a=new NumberPicker(this),w=new NumberPicker(this);
            a.setMinValue(50);a.setMaxValue(99);a.setValue(pct);
            w.setMinValue(1);w.setMaxValue(20);w.setValue(size);
            LinearLayout picks=new LinearLayout(this);picks.setGravity(android.view.Gravity.CENTER);
            picks.addView(a);picks.addView(w);panel.addView(picks);
            new android.app.AlertDialog.Builder(this).setTitle("F • порог (%) и окно").setMessage("Слева порог, справа число оценок. Профили A–E сохраняются.")
                .setView(panel).setNegativeButton("Отмена",null).setPositiveButton("Готово",(dialog,which)->{
                    a.clearFocus();w.clearFocus();pct=a.getValue();size=w.getValue();
                    getPreferences(0).edit().putInt("pct",pct).putInt("size",size).apply();refresh();
                }).show();
        });
        LinearLayout tests=new LinearLayout(this);outer.addView(tests);
        positive=button(tests,"Команды",()->series(0));
        negative=button(tests,"Похожие слова",()->series(1));
        prompt=new TextView(this);prompt.setTextSize(19);prompt.setTypeface(null,1);outer.addView(prompt);
        LinearLayout actions=new LinearLayout(this);actions.setOrientation(LinearLayout.HORIZONTAL);outer.addView(actions);
        stop=button(actions,"Стоп",()->{WakeService s=WakeService.instance;if(s!=null)s.requestStop();});
        button(actions,"Копировать",()->{
            ((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Wake Lab",report()));
            Toast.makeText(this,"Отчёт скопирован",Toast.LENGTH_SHORT).show();
        });
        button(actions,"TXT",()->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.setType("text/plain");i.addCategory(Intent.CATEGORY_OPENABLE);
            i.putExtra(Intent.EXTRA_TITLE,"HonorWakeLab-report.txt");startActivityForResult(i,12);
        });
        status=new TextView(this);status.setTextSize(14);status.setTextIsSelectable(true);
        ScrollView scroll=new ScrollView(this);scroll.addView(status);outer.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(outer);refresh();
    }
    private Button button(LinearLayout v,String label,Runnable run){Button b=new Button(this);b.setText(label);b.setOnClickListener(x->run.run());v.addView(b);return b;}
    @Override protected void onResume(){super.onResume();visible=true;resumed=true;resumeStart();h.removeCallbacks(tick);tick.run();}
    @Override protected void onPause(){visible=false;resumed=false;h.removeCallbacks(tick);super.onPause();}
    private void series(int type){
        WakeService s=WakeService.instance;
        if(s!=null&&s.ready&&s.trials!=null)s.trials.start(type,SystemClock.elapsedRealtime());
        refresh();
    }
    private void refresh(){
        boolean exists=ModelSpec.local(this).isFile(),busy=WakeService.instance!=null;
        model.setText(exists?"Алиса: локальная модель импортирована":"Алиса: модель ещё не импортирована");
        importButton.setEnabled(!busy&&!pendingStart);alisa.setEnabled(exists&&!busy&&!pendingStart);jarvis.setEnabled(!busy&&!pendingStart);stop.setEnabled(busy);
        WakeService s=WakeService.instance;
        Trials t=s==null?null:s.trials;
        boolean live=t!=null&&s.ready, guided=live&&(t.active()||t.busy());
        positive.setEnabled(live&&!guided);negative.setEnabled(live&&!guided);
        prompt.setKeepScreenOn(guided);
        prompt.setText(live?t.prompt(SystemClock.elapsedRealtime()):"");
        settings.setEnabled(!busy&&!pendingStart);
        settings.setText("Свободный режим F • "+pct+"% • окно "+size);
        settings.setVisibility(busy?View.GONE:View.VISIBLE);
        importButton.setVisibility(busy?View.GONE:View.VISIBLE);
        alisa.setVisibility(busy?View.GONE:View.VISIBLE);jarvis.setVisibility(busy?View.GONE:View.VISIBLE);
        status.setText(report());
    }
    private void start(boolean a){
        if(pendingStart||WakeService.instance!=null)return;
        pendingAlisa=a;pendingStart=true;startError="Запуск микрофона…";refresh();
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},21);return;
        }
        resumeStart();
    }
    private void resumeStart(){
        if(!resumed||!pendingStart)return;
        if(WakeService.instance!=null){pendingStart=false;startError=null;return;}
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            fail("Нет доступа к микрофону. Откройте настройки Honor Wake Lab → Разрешения → Микрофон и разрешите доступ при использовании.");return;
        }
        if(Build.VERSION.SDK_INT>=33&&!askedNotifications&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            askedNotifications=true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},22);return;
        }
        pendingStart=false;startError=null;
        Intent i=new Intent(this,WakeService.class).putExtra("alisa",pendingAlisa).putExtra("pct",pct).putExtra("size",size);
        try{startForegroundService(i);}catch(RuntimeException e){fail("Ошибка запуска микрофона: "+e);}
    }
    @Override public void onRequestPermissionsResult(int req,String[] p,int[] grant){
        super.onRequestPermissionsResult(req,p,grant);
        if(req==21&&(grant.length==0||grant[0]!=PackageManager.PERMISSION_GRANTED)){
            fail("Микрофон недоступен. Откройте настройки Honor Wake Lab → Разрешения → Микрофон и разрешите доступ при использовании.");return;
        }
        if(req==21||req==22)resumeStart();
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        try {
            if(req==11){
                if(WakeService.instance!=null)throw new IllegalStateException("Остановите тест");
                ModelSpec.importAlisa(this,getContentResolver().openInputStream(data.getData()));
                Toast.makeText(this,"Модель проверена по SHA256",Toast.LENGTH_LONG).show();
            }else if(req==12){
                try(OutputStream o=getContentResolver().openOutputStream(data.getData(),"wt")){
                    if(o==null)throw new java.io.IOException("Файл недоступен");
                    o.write(report().getBytes(StandardCharsets.UTF_8));
                }
                Toast.makeText(this,"Отчёт сохранён",Toast.LENGTH_SHORT).show();
            }
        }catch(Exception e){Toast.makeText(this,e.getMessage(),Toast.LENGTH_LONG).show();}
        refresh();
    }
}
