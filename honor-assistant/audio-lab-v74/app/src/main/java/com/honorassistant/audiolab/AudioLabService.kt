package com.honorassistant.audiolab

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.KeyguardManager
import android.content.Intent
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.BatteryManager
import android.os.Debug
import android.os.SystemClock
import android.content.IntentFilter
import java.io.File

class AudioLabService : Service() {
    companion object {
        const val AUTO_START = "com.honorassistant.audiolab.AUTO_START"
        const val AUTO_STOP = "com.honorassistant.audiolab.AUTO_STOP"
        const val START = "com.honorassistant.audiolab.START"
        const val STOP = "com.honorassistant.audiolab.STOP"
        const val UI_HIDDEN = "com.honorassistant.audiolab.UI_HIDDEN"
        const val UI_VISIBLE = "com.honorassistant.audiolab.UI_VISIBLE"
        const val PLAY = "com.honorassistant.audiolab.PLAY"
        const val SPEAK = "com.honorassistant.audiolab.SPEAK"
        const val STOP_SPEECH = "com.honorassistant.audiolab.STOP_SPEECH"
        const val PLAY_VOICE = "com.honorassistant.audiolab.PLAY_VOICE"
        const val WAKE_ARM = "com.honorassistant.audiolab.WAKE_ARM"
        const val WAKE_PROBE = "com.honorassistant.audiolab.WAKE_PROBE"
        const val WAKE_CANCEL = "com.honorassistant.audiolab.WAKE_CANCEL"
        const val VAD_ARM = "com.honorassistant.audiolab.VAD_ARM"
        const val VAD_CANCEL = "com.honorassistant.audiolab.VAD_CANCEL"
        const val VAD_EXPORT = "com.honorassistant.audiolab.VAD_EXPORT"
        const val CAPTURE = "com.honorassistant.audiolab.CAPTURE"
        const val EXPORT = "com.honorassistant.audiolab.EXPORT"
        const val PAUSE = "com.honorassistant.audiolab.PAUSE"
        const val MEASURE = "com.honorassistant.audiolab.MEASURE"
        const val CHANNEL = "microphone_lab"
        @Volatile internal var snapshot = LabSnapshot()
            private set
    }
    private val handler = Handler(Looper.getMainLooper())
    private var engine: AudioEngine? = null
    private var auto: AutoDialog? = null
    private var autoFallback = "AUTO=OFF"
    private var finalError: String? = null
    private var uiVisible=true
    private var reportAt=0L
    private var modeAt=0L
    private var mode="UI"
    private fun screenMode(force:Boolean=false):String {
        val now=SystemClock.elapsedRealtime()
        if(force || modeAt==0L || now-modeAt>=500L){
            val pm=getSystemService(PowerManager::class.java)
            val keyguard=getSystemService(KeyguardManager::class.java)
            mode=when {
                !pm.isInteractive -> "SCREEN_OFF"
                keyguard.isKeyguardLocked -> "LOCKED"
                uiVisible -> "UI"
                else -> "HOME"
            }
            modeAt=now
        }
        return mode
    }
    private var exportStatus = ""
    private var exporting = false
    private var lock: PowerManager.WakeLock? = null
    private var resourceAt=0L
    private var serviceAt=0L
    private var cpuAt=0L
    private var batteryStart=-1
    private var resourceReport=""
    private fun resourcesReport():String {
        val now=SystemClock.elapsedRealtime()
        if(resourceAt!=0L && now-resourceAt<30000L)return resourceReport
        resourceAt=now
        val battery=getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val temp=registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1)?:-1
        val pm=getSystemService(PowerManager::class.java)
        val elapsed=(now-serviceAt).coerceAtLeast(1L)
        val cpu=(android.os.Process.getElapsedCpuTime()-cpuAt).coerceAtLeast(0L)*100.0/elapsed
        val pss=Debug.getPss()/1024
        resourceReport="UPTIME_S=${elapsed/1000}; CPU_AVG_PERCENT=${"%.1f".format(Locale.US,cpu)}; PSS_MB=$pss; BATTERY_START=$batteryStart; BATTERY_NOW=$battery; BATTERY_TEMP_TENTHS_C=$temp; THERMAL_STATUS=${pm.currentThermalStatus}; SCREEN_INTERACTIVE=${pm.isInteractive}; WAKE_LOCK=${lock?.isHeld==true}; BATTERY_EXEMPT=${pm.isIgnoringBatteryOptimizations(packageName)}; FGS_MIC=true; UI_VISIBLE=$uiVisible"
        return resourceReport
    }
    private val ticker = object : Runnable {
        override fun run() {
            engine?.let {
                val now=SystemClock.elapsedRealtime()
                val screen=screenMode()
                auto?.tick(it.snapshot(detailed=false), screen)
                if(!uiVisible && auto?.active != true){
                    snapshot=it.snapshot().copy(autoReport=(auto?.report() ?: autoFallback)+"\n"+resourcesReport(),autoActive=false)
                    stopSelf()
                    return
                }
                val period=if(uiVisible && screen=="UI") 160L else 1000L
                if(reportAt==0L || now-reportAt>=period){
                    reportAt=now
                    snapshot = it.snapshot().copy(exportStatus = exportStatus, exporting = exporting,
                        autoActive = auto?.active == true, autoReport = (auto?.report() ?: autoFallback)+"\n"+resourcesReport()+"; TURN_MODE=$screen")
                }
            }
            if (engine != null) handler.postDelayed(this, 80)
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if(action==UI_VISIBLE || action==UI_HIDDEN){
            uiVisible=action==UI_VISIBLE
            screenMode(true);reportAt=0L;resourceAt=0L
            if(!uiVisible && auto?.active!=true)stopSelf()
            return START_NOT_STICKY
        }
        if (auto?.active == true && action !in listOf(AUTO_STOP,STOP)) return START_NOT_STICKY
        when (intent?.action) {
            AUTO_START -> if (intent != null) beginAuto(intent)
            AUTO_STOP -> {
                auto?.stop()
                autoFallback = auto?.report() ?: "AUTO=OFF"
                auto = null
            }
            START -> if (engine == null) begin(intent)
            PLAY -> engine?.setPlayback(PlaybackKind.NOISE)
            SPEAK -> engine?.speak(intent.getStringExtra("text") ?: "", intent.getIntExtra("sid", 7),
                intent.getFloatExtra("speed", 1f))
            STOP_SPEECH -> engine?.stopSpeech()
            PLAY_VOICE -> engine?.setPlayback(PlaybackKind.VOICE)
            PAUSE -> engine?.setPlayback(PlaybackKind.OFF)
            CAPTURE -> if (!exporting && engine?.recordSample() == true) exportStatus = ""
            WAKE_ARM, WAKE_PROBE -> if (!exporting && engine?.armWake(intent.getStringExtra("name") ?: "",
                intent.getIntExtra("margin", 10), intent.getIntExtra("eouMs", 1200),
                intent.getIntExtra("cuePercent", CueSignal.DEFAULT_PERCENT), intent.action == WAKE_PROBE, intent.getBooleanExtra("fastWake", true)) == true) exportStatus = ""
            WAKE_CANCEL -> engine?.cancelWake()
            VAD_ARM -> if (!exporting && engine?.armVad(intent.getIntExtra("margin", 10), intent.getIntExtra("eouMs", 800)) == true) exportStatus = ""
            VAD_CANCEL -> engine?.cancelVad()
            VAD_EXPORT -> exportSample(true)
            EXPORT -> exportSample(false)
            MEASURE -> engine?.measure()
            STOP -> stopSelf()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun beginAuto(intent: Intent) {
        val e = engine ?: return
        val s = e.snapshot()
        if (exporting || s.wakeActive || s.vadActive || s.cueBusy || s.playing || s.speechPending ||
            s.measurement?.finished == false || s.sample?.finished == false) {
            autoFallback = "AUTO=ERROR; завершите ручной тест"
            return
        }
        if (!s.config.communicationSource || !s.aec.startsWith("enabled=true")) {
            autoFallback = "AUTO=ERROR; нужен VOICE_COMMUNICATION и активный AEC"
            return
        }
        auto?.stop()
        auto = null
        try {
            val client:AsrBackend = if(intent.getBooleanExtra("bridgeMode",false))
                BridgeAsr(BridgeClient(intent.getStringExtra("bridgeToken")?.trim() ?: ""))
                else EmbeddedAsr(assets)
            auto = AutoDialog(handler,e,client,File(filesDir,"conversations"),"Алиса",
                intent.getIntExtra("margin",10),intent.getIntExtra("eouMs",1200),
                intent.getIntExtra("cuePercent",CueSignal.DEFAULT_PERCENT),
                intent.getIntExtra("sid",7),intent.getFloatExtra("speed",1f),
                intent.getBooleanExtra("barge",true),
                intent.getBooleanExtra("endWord",true),
                intent.getStringExtra("acknowledgement").takeIf { it in listOf("Поняла.","Дайте подумать.") } ?: "Поняла.",
                {screenMode(true)})
                .also { it.start() }
            exportStatus = ""
        } catch (_: Exception) {
            autoFallback = "AUTO=ERROR; проверьте настройки ASR/токен резервного моста"
        }
    }
    private fun begin(intent: Intent) {
        val notifications = getSystemService(NotificationManager::class.java)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !notifications.areNotificationsEnabled()) {
            snapshot = LabSnapshot(status = "Нет разрешения на микрофон или уведомления",
                error = "Разрешите микрофон и уведомления")
            stopSelf()
            return
        }
        val cfg = LabConfig(intent.getBooleanExtra("aec", true),
            intent.getBooleanExtra("communication", true),
            intent.getBooleanExtra("lowLatency", false))
        autoFallback = "AUTO=OFF"
        snapshot = LabSnapshot(status = "Запуск…", config = cfg)
        try {
            val voice = assets.open("test_voice.wav").use { WaveIO.readFixture(it) }
            notifications.createNotificationChannel(NotificationChannel(CHANNEL,
                "Honor Audio Lab — микрофон", NotificationManager.IMPORTANCE_LOW))
            check(notifications.getNotificationChannel(CHANNEL).importance != NotificationManager.IMPORTANCE_NONE) {
                "Канал уведомлений микрофона отключён"
            }
            val stopIntent = PendingIntent.getService(this, 1,
                Intent(this, AudioLabService::class.java).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val home = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notice = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Honor Audio Lab: микрофон")
                .setContentText("Локальный захват с явным запуском. Авто-режим использует GigaAM на телефоне.")
                .setContentIntent(home)
                .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Остановить", stopIntent).build())
                .setOngoing(true).build()
            startForeground(60, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            val power=getSystemService(PowerManager::class.java)
            lock=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"HonorAssistant:MicSession").apply {
                setReferenceCounted(false);acquire()
            }
            serviceAt=SystemClock.elapsedRealtime();cpuAt=android.os.Process.getElapsedCpuTime()
            batteryStart=getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            resourceAt=0L;reportAt=0L;modeAt=0L
            val next = AudioEngine(this, cfg, voice) { message ->
                handler.post {
                    finalError = message
                    stopSelf()
                }
            }
            engine = next
            next.start()
            handler.post(ticker)
        } catch (e: Exception) {
            finalError = e.message ?: e.javaClass.simpleName
            snapshot = snapshot.copy(status = "Ошибка", error = finalError)
            stopSelf()
        }
    }
    private fun exportSample(vad: Boolean) {
        if (exporting) return
        val current = engine ?: return
        val take = (if (vad) current.completedVad() else current.completedSample()) ?: return
        val (info, data) = take
        val state = current.snapshot()
        val aec = if (state.config.requestAec) "aec-on" else "aec-off"
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val fileName = if (vad) "honor_vad074_${aec}_${info.mode.name.lowercase(Locale.US)}_${stamp}.wav"
            else "honor_${aec}_${info.mode.name.lowercase(Locale.US)}_${stamp}.wav"
        exporting = true
        exportStatus = "Сохранение WAV…"
        val resolver = applicationContext.contentResolver
        Thread({
            val result = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/HonorAudioLab")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("Не удалось создать WAV")
                try {
                    val out = resolver.openOutputStream(uri) ?: error("Нет доступа на запись")
                    out.use { WaveIO.write(it, data) }
                    val published = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                    check(resolver.update(uri, published, null, null) == 1) { "Не удалось опубликовать WAV" }
                } catch (e: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
                "Download/HonorAudioLab/$fileName"
            }
            handler.post {
                if (engine === current) {
                    exporting = false
                    exportStatus = result.fold({ "Сохранён: $it" }, { "Ошибка WAV: ${it.message}" })
                }
            }
        }, "lab-wav-export").start()
    }

    override fun onDestroy() {
        val errorReport=auto?.takeUnless { it.active }?.report()?.takeIf { it.startsWith("AUTO=ERROR") }
        auto?.stop()
        val finalAuto=(errorReport ?: auto?.report() ?: autoFallback)+"\n"+resourceReport+"; TURN_MODE="+screenMode(true)
        auto = null
        handler.removeCallbacksAndMessages(null)
        val old = engine
        engine = null
        val last = old?.snapshot() ?: snapshot
        old?.stop()
        val error = finalError ?: last.error
        snapshot = last.copy(running = false, playing = false, refDb = -120.0,
            playbackKind = PlaybackKind.OFF, sample = null, exporting = false, exportStatus = exportStatus, speechPending = false, vadActive = false, vadExportable = false, wakeActive = false, wakeProbe = false, cueBusy = false, autoActive = false, autoReport = finalAuto,
            wakeState = if (last.wakeActive || last.wakeProbe) "CANCELLED" else last.wakeState,
            wakeReport = if (last.wakeActive || last.wakeProbe) "KWS=CANCELLED (service stopped)" else last.wakeReport,
            vadState = if (last.vadState != "IDLE") "CANCELLED" else "IDLE",
            status = if (error == null) "Остановлено" else "Остановлено: ошибка", error = error)
        lock?.let { if(it.isHeld)it.release() };lock=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
