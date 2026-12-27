package com.honorassistant.audiolab

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper

class AudioLabService : Service() {
    companion object {
        const val START = "com.honorassistant.audiolab.START"
        const val STOP = "com.honorassistant.audiolab.STOP"
        const val PLAY = "com.honorassistant.audiolab.PLAY"
        const val PAUSE = "com.honorassistant.audiolab.PAUSE"
        const val MEASURE = "com.honorassistant.audiolab.MEASURE"
        const val CHANNEL = "microphone_lab"
        @Volatile internal var snapshot = LabSnapshot()
            private set
    }
    private val handler = Handler(Looper.getMainLooper())
    private var engine: AudioEngine? = null
    private var finalError: String? = null
    private val ticker = object : Runnable {
        override fun run() {
            engine?.let { snapshot = it.snapshot() }
            if (engine != null) handler.postDelayed(this, 200)
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (engine == null) begin(intent)
            PLAY -> engine?.setPlayback(true)
            PAUSE -> engine?.setPlayback(false)
            MEASURE -> engine?.measure()
            STOP -> stopSelf()
            else -> stopSelf()
        }
        return START_NOT_STICKY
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
        snapshot = LabSnapshot(status = "Запуск…", config = cfg)
        try {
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
                .setContentText("Локальный тест. Записи не сохраняются.")
                .setContentIntent(home)
                .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Остановить", stopIntent).build())
                .setOngoing(true).build()
            startForeground(41, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            val next = AudioEngine(this, cfg) { message ->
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
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        val old = engine
        engine = null
        val last = old?.snapshot() ?: snapshot
        old?.stop()
        val error = finalError ?: last.error
        snapshot = last.copy(running = false, playing = false, refDb = -120.0,
            status = if (error == null) "Остановлено" else "Остановлено: ошибка", error = error)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
