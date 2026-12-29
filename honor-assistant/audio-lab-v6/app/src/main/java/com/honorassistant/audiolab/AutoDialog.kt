package com.honorassistant.audiolab

import android.os.Handler
import android.os.SystemClock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Service-main-thread coordinator. Only bridge calls run on background workers. */
internal class AutoDialog(
    private val handler: Handler,
    private val engine: AudioEngine,
    private val client: BridgeClient,
    private val name: String,
    private val margin: Int,
    private val eou: Int,
    private val cue: Int,
    private val sid: Int,
    private val speed: Float
) {
    private enum class Phase { CHECKING, ARMING, WAIT_WAKE, ASR, SPEAKING, COOLDOWN, ERROR, OFF }
    private var phase = Phase.CHECKING
    val active: Boolean get() = phase != Phase.ERROR && phase != Phase.OFF
    private var error = "—"
    private var readyMs = -1L
    private var asrMs = -1L
    private var bridgeMs = -1L
    private var eouToTts = -1L
    private var utteranceDoneAt = -1L
    private var speechAt = -1L
    private var endToFirstWrite = -1L
    private var turns = 0
    private var quietSince = -1L
    private var cooldownAt = 0L
    private var text = ""
    private var answer = ""
    private fun now() = SystemClock.elapsedRealtime()

    fun start() {
        Thread({
            val result = runCatching { client.ping() }
            handler.post {
                if (phase != Phase.CHECKING) return@post
                result.fold({ readyMs = it; phase = Phase.ARMING },
                    { fail("GigaAM недоступен: " + bridgeFailureReport(it)) })
            }
        }, "auto-asr-ping").start()
    }
    private fun fail(message: String) {
        phase = Phase.ERROR
        error = message
        client.close()
        engine.cancelAuto()
    }
    fun stop() {
        phase = Phase.OFF
        client.close()
        engine.cancelAuto()
        text = ""; answer = ""; error = "—"
    }
    private fun cooldown() {
        phase = Phase.COOLDOWN
        quietSince = -1L
        cooldownAt = now()
        utteranceDoneAt = -1L
    }
    fun tick(s: LabSnapshot) {
        if (!active) return
        if (!s.running) { fail("Микрофон остановлен"); return }
        when (phase) {
            Phase.ARMING -> {
                if (s.playing || s.cueBusy || s.speechPending || s.vadActive || s.wakeActive) return
                if (!engine.armWake(name,margin,eou,cue,probe=false,fast=true)) {
                    fail("Не удалось запустить KWS")
                } else phase = Phase.WAIT_WAKE
            }
            Phase.WAIT_WAKE -> {
                if (s.wakeState == "ERROR") { fail("Ошибка KWS"); return }
                if (s.wakeState in listOf("TIMEOUT","EARLY_REJECTED","CANCELLED")) {
                    cooldown(); return
                }
                if (s.wakeState != "DETECTED") return
                if (!engine.autoCueOk()) { fail("Ошибка сигнала"); return }
                if (s.vadState in listOf("TIMEOUT","LIMIT","CANCELLED") && !s.cueBusy) {
                    engine.cancelAuto(); cooldown(); return
                }
                if (s.vadState != "DONE") return
                if (utteranceDoneAt < 0) utteranceDoneAt = now()
                // Wait until END has been played before allowing the answer. Never export a file.
                if (s.cueBusy || s.playing) return
                val pcm = engine.takeAutoVad() ?: run {
                    if (now() - utteranceDoneAt > 3000) fail("Нет завершённой фразы")
                    return
                }
                phase = Phase.ASR // claim exactly once before worker launch
                asrMs = -1; bridgeMs = -1; eouToTts = -1; endToFirstWrite = -1
                text = ""; answer = ""
                val started = now()
                Thread({
                    val result = try { runCatching { client.recognize(pcm) } } finally { pcm.fill(0) }
                    val elapsed = now() - started
                    handler.post {
                        if (phase != Phase.ASR) return@post // stop/error superseded request
                        result.fold({
                            readyMs = it.readyMs; asrMs = it.asrMs; bridgeMs = elapsed
                            text = it.text.trim().replace(Regex("[\\r\\n]+"), " ")
                            val instant = Instant.now()
                            val fmt = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
                            answer = LocalReply.reply(text,
                                fmt.withZone(ZoneId.systemDefault()).format(instant),
                                fmt.withZone(ZoneId.of("Europe/Moscow")).format(instant))
                            if (!engine.speak(answer,sid,speed)) { fail("Не удалось начать синтез"); return@fold }
                            speechAt = now()
                            eouToTts = speechAt - utteranceDoneAt
                            phase = Phase.SPEAKING
                        }, { fail("Ошибка GigaAM: " + bridgeFailureReport(it)) })
                    }
                }, "auto-asr-turn").start()
            }
            Phase.SPEAKING -> {
                val first = engine.autoSpeechFirstWrite()
                if (first >= 0 && endToFirstWrite < 0) endToFirstWrite = speechAt - utteranceDoneAt + first
                when (engine.autoSpeechStatus()) {
                    "DONE" -> { turns++; cooldown() }
                    "ERROR" -> fail("Ошибка синтеза Supertonic")
                }
            }
            Phase.COOLDOWN -> {
                // Do not treat a continuing rejected utterance or assistant echo as a new wake.
                if (s.cueBusy || s.playing || s.speechPending || s.micDb > -56.0) {
                    quietSince = -1L
                } else if (quietSince < 0) quietSince = now()
                if (quietSince >= 0 && now() - quietSince >= 600 && now()-cooldownAt >= 350) phase = Phase.ARMING
            }
            else -> Unit
        }
    }
    fun report() = "AUTO=${phase.name}; TURNS=$turns; ASR_READY_MS=$readyMs; ASR_MS=$asrMs; BRIDGE_MS=$bridgeMs; " +
        "VAD_DONE_TO_TTS_REQUEST_MS=$eouToTts; VAD_DONE_TO_FIRST_WRITE_EST_MS=$endToFirstWrite; AUTO_ERROR=$error\n" +
        "TEXT: ${text.ifBlank { "—" }}\nANSWER: ${answer.ifBlank { "—" }}"
}
