package com.honorassistant.audiolab

import android.os.Handler
import android.os.SystemClock
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Main-thread state machine; native init and recognition run off main. */
internal class AutoDialog(
    private val handler: Handler, private val engine: AudioEngine, private val client: AsrBackend,
    private val historyDir: File, private val name: String, private val margin: Int,
    private val eou: Int, private val cue: Int, private val sid: Int, private val speed: Float,
    private val barge: Boolean,
    private val endWord:Boolean, private val waitNoticeMs:Int,
    private val screenMode:()->String
) {
    private enum class Phase { CHECKING, ARMING, WAIT_WAKE, WAIT_COMMAND, BARGE_CAPTURE, ASR, SPEAKING, COOLDOWN, RECOVER_WAKE, ERROR, OFF }
    private var phaseAt = now()
    private val trace=VoiceHealth.Trace(96)
    private val backgroundTrace=VoiceHealth.Trace(24)
    private var lastBgHealthAt=-1L
    private var lastBgCounts=longArrayOf(0,0,0)
    private val watchdog=VoiceHealth.Watchdog()
    private var lastMode=""
    private var lastTickAt=-1L
    private var maxTickGap=0L
    private var phase = Phase.CHECKING
        set(value) {
            if(field==value)return
            val t=now()
            trace.add(t-openedAt,screenMode(),turns,"${field.name}>${value.name}[${t-phaseAt}ms]")
            field=value
            phaseAt=t
            watchdog.resetObservation()
        }
    val active: Boolean get() = phase != Phase.ERROR && phase != Phase.OFF
    private var error = "—"
    private var readyMs = -1L
    private var asrMs = -1L
    private var bridgeMs = -1L
    private var eouToTts = -1L
    private var endToFirstWrite = -1L
    private var utteranceDoneAt = -1L
    private var wakeOnlyCandidate=false
    private var speechAt = -1L
    private var turns = 0
    private var completed = 0
    private var interrupted = 0
    private var emptyCount = 0
    private var endTextCleaned = 0
    private var quietSince = -1L
    private val replies=ReadyReplies()
    private val promptGrant=PromptGrant()
    private var closeSession = false
    private var promptReply=false
    private var noticeClips=emptyList<NoticeClip>()
    private var noticeError="—"
    private var lastNoticeId=-1
    private var noticeCount=0
    private var noticeDelay=-1L
    private var noticeRecorded=false
    private var recognizing=false
    private var recognitionGeneration=0L
    private var noticeInterruptions=0
    private var bargeArmed=false
    private var text = ""
    private var answer = ""
    private var store: ConversationStore? = null
    private var router: DialogRouter? = null
    private var playingTurn: ConversationStore.Turn? = null
    private var lastWakeMs = -1L
    private var lastBargeFlush = -1L
    private var bargeMetricPending = false
    private val asrStats=LatencyStats()
    private val eouStats=LatencyStats()
    private val wakeStats=LatencyStats()
    private val flushStats=LatencyStats()
    private val openedAt=now()
    private fun now()=SystemClock.elapsedRealtime()

    private fun note(event:String)=trace.add(now()-openedAt,screenMode(),turns,event)

    fun start() {
        Thread({
            val nice=WorkerProfile.foregroundNice()
            val result=runCatching {
                val history=ConversationStore(historyDir)
                val ms=client.prepare()
                val clips=if(waitNoticeMs>0)runCatching{engine.loadWaitNotices(sid)} else Result.success(emptyList<NoticeClip>())
                Triple(history,ms,clips)
            }
            handler.post {
                if(phase!=Phase.CHECKING)return@post
                result.fold({
                    store=it.first; router=DialogRouter(it.first); readyMs=it.second
                    it.third.fold({clips->noticeClips=clips},{e->noticeError=e.javaClass.simpleName})
                    note("ASR_INIT=$readyMs; NICE=$nice; WAIT_CLIPS=${noticeClips.size}")
                    engine.prewarmSpeech(sid)
                    engine.warmReplies(sid,speed)
                    phase=Phase.ARMING
                },{fail("Инициализация ASR/памяти: "+client.failure(it))})
            }
        },"auto-init").start()
    }
    private fun markPlayback(status:String) {
        val t=playingTurn ?: return
        playingTurn=null
        try { store?.update(t,status,if(status==ConversationStore.INTERRUPTED) engine.autoSpeechConfirmed() else 0) } catch(e:Exception) { error="HISTORY_WRITE="+e.javaClass.simpleName }
    }
    private fun fail(message:String) {
        markPlayback(ConversationStore.FAILED)
        engine.stopWarmReplies();promptGrant.clear();phase=Phase.ERROR;error=message
        client.close()
        engine.cancelAuto()
    }
    fun stop() {
        markPlayback(ConversationStore.INTERRUPTED)
        engine.stopWarmReplies();promptGrant.clear();phase=Phase.OFF;client.close();engine.cancelAuto()
        text="";answer="";error="—"
    }
    private fun cooldown(afterReadiness:Boolean=false) {
        engine.disarmBarge()
        if(!afterReadiness)promptGrant.clear()
        phase=Phase.COOLDOWN;quietSince=-1
        utteranceDoneAt=-1;wakeOnlyCandidate=false
    }
    private fun discardCapture() {
        engine.cancelAuto();cooldown(false)
    }
    private fun speakPrompt() {
        promptGrant.grantForVerifiedWakePrompt()
        promptReply=true;playingTurn=null;closeSession=false
        text="";answer=replies.next()
        note("READY_REPLY="+answer)
        val prepared=phase==Phase.ASR
        if(!prepared){utteranceDoneAt=now();noticeRecorded=true}
        endToFirstWrite=-1
        speechAt=now();eouToTts=-1
        val ok=if(prepared)engine.completeAutoResponse(answer,suppressNotice=true) else engine.speak(answer,sid,speed)
        if(!ok){if(!handleBarge())fail("Не удалось озвучить готовность");return}
        if(barge && (!prepared || !bargeArmed)){engine.armBarge(name,margin,eou);bargeArmed=true}
        phase=Phase.SPEAKING
    }
    private fun recordNotice() {
        if(noticeRecorded)return
        val hit=engine.autoNoticeWrite()?:return
        noticeRecorded=true;lastNoticeId=hit.first;noticeCount++
        noticeDelay=(hit.second-utteranceDoneAt).coerceAtLeast(0)
        note("WAIT_NOTICE_ID=${hit.first}; EOU_TO_NOTICE=$noticeDelay")
        if(phase==Phase.ASR && barge && !bargeArmed){engine.armBarge(name,margin,eou);bargeArmed=true}
    }
    private fun handleBarge():Boolean {
        if(!engine.takeBargeHit())return false
        recordNotice()
        if(phase==Phase.ASR){recognitionGeneration++;noticeInterruptions++;note("WAIT_NOTICE_INTERRUPTED")}
        else {interrupted++;markPlayback(ConversationStore.INTERRUPTED)}
        promptReply=false;promptGrant.clear()
        utteranceDoneAt=-1;wakeOnlyCandidate=false;bargeMetricPending=true;phase=Phase.BARGE_CAPTURE
        return true
    }
    private fun beginRecognition(s:LabSnapshot) {
        // A cancelled in-flight ASR may finish natively; discard its result and serialize the next call.
        if(recognizing)return
        if(engine.pendingReadiness() && (s.playing || s.speechPending || s.cueBusy))return
        if(engine.takeWakePrompt()){
            speakPrompt();return
        }
        if(engine.pendingReadiness())return
        if(s.vadState in listOf("TIMEOUT","LIMIT","CANCELLED") && !s.cueBusy) {
            note("CAPTURE_DISCARDED="+s.vadState)
            discardCapture();return
        }
        if(s.vadState!="DONE")return
        if(utteranceDoneAt<0){utteranceDoneAt=now();wakeOnlyCandidate=engine.wakePromptEligible()}
        if(s.cueBusy||s.playing||s.speechPending)return
        if(!engine.autoCueOk()){fail("Ошибка сигнала");return}
        val pcm=engine.takeAutoVad() ?: run {
            if(now()-utteranceDoneAt>3500)fail("Нет завершённой фразы / END")
            return
        }
        engine.disarmBarge()
        noticeRecorded=false;noticeDelay=-1;bargeArmed=false
        val notice=if(waitNoticeMs>0 && noticeClips.isNotEmpty()){
            val i=WaitNoticeGate.choose(noticeClips.size,lastNoticeId,kotlin.random.Random.nextInt())
            val delay=(waitNoticeMs-(now()-utteranceDoneAt)).coerceAtLeast(0)
            WaitNotice(noticeClips[i],System.nanoTime()+delay*1_000_000L)
        }else null
        if(!engine.beginAutoResponse(sid,speed,notice)){pcm.fill(0);fail("Не удалось подготовить ответ");return}
        phase=Phase.ASR
        recognizing=true
        val generation=++recognitionGeneration
        asrMs=-1;bridgeMs=-1;eouToTts=-1;endToFirstWrite=-1
        val started=now()
        Thread({
            val nice=WorkerProfile.foregroundNice()
            val cpuMask=WorkerProfile.cpuMask()
            val workerAt=now()
            val cpu=android.os.Debug.threadCpuTimeNanos()
            val processCpu=android.os.Process.getElapsedCpuTime()
            val result=try {runCatching {client.recognize(pcm)}} finally {pcm.fill(0)}
            val elapsed=now()-started
            val threadMs=(android.os.Debug.threadCpuTimeNanos()-cpu)/1_000_000
            val processMs=android.os.Process.getElapsedCpuTime()-processCpu
            handler.post {
                recognizing=false
                if(phase!=Phase.ASR || generation!=recognitionGeneration)return@post
                if(handleBarge())return@post
                result.fold({
                    readyMs=it.readyMs;asrMs=it.asrMs;bridgeMs=elapsed;asrStats.add(asrMs)
                    note("ASR_DONE=$asrMs; WALL=$elapsed; DISPATCH=${workerAt-started}; THREAD_CPU=$threadMs; PROC_CPU=$processMs; NICE=$nice; CPU_MASK=$cpuMask")
                    text=it.text.trim().replace(Regex("[\\r\\n]+")," ")
                    if(text.isBlank())emptyCount++
                    if(wakeOnlyCandidate && ConversationStore.normal(text).matches(Regex("(?:алиса )?при[её]м"))){
                        speakPrompt();return@fold
                    }
                    if(endWord) {
                        val clean=EndWordGate.stripTerminalMarker(text)
                        if(clean!=text){text=clean;endTextCleaned++}
                    }
                    val instant=Instant.now()
                    val fmt=DateTimeFormatter.ofPattern("HH:mm",Locale.US)
                    val reply=try {
                        checkNotNull(router).route(text,
                            fmt.withZone(ZoneId.systemDefault()).format(instant),
                            fmt.withZone(ZoneId.of("Europe/Moscow")).format(instant))
                    } catch(e:Exception) {
                        // A failed durable history write is explicit, not silently ignored.
                        fail("Ошибка памяти: "+e.javaClass.simpleName);return@fold
                    }
                    answer=reply.text;playingTurn=reply.turn;closeSession=reply.closeSession;promptReply=false
                    turns++
                    speechAt=now();eouToTts=speechAt-utteranceDoneAt
                    if(!engine.completeAutoResponse(answer,reply.resumeFrom)){
                        if(handleBarge())markPlayback(ConversationStore.INTERRUPTED)
                        else fail("Не удалось начать синтез")
                        return@fold
                    }
                    if(closeSession)engine.disarmBarge()
                    else if(barge && !bargeArmed){engine.armBarge(name,margin,eou);bargeArmed=true}
                    phase=Phase.SPEAKING
                },{fail("Ошибка ASR: "+client.failure(it))})
            }
        },"auto-asr-turn").start()
    }
    fun tick(s:LabSnapshot,mode:String) {
        if(!active)return
        val tickAt=now()
        if(lastTickAt>=0){
            val gap=tickAt-lastTickAt
            maxTickGap=maxOf(maxTickGap,gap)
            if(gap>=500)trace.add(tickAt-openedAt,mode,turns,"CONTROL_GAP_MS=$gap; RX=${s.captureSamples}")
        }
        lastTickAt=tickAt
        if(mode!=lastMode || (mode!="UI" && tickAt-lastBgHealthAt>=10000L)) {
            // Snapshot while screen is off; a report after unlock alone cannot distinguish silence.
            val counts=engine.captureHealthCounts()
            if(lastBgHealthAt>=0 && (mode!="UI" || lastMode!="UI")){
                backgroundTrace.add(tickAt-openedAt,mode,turns,
                    "FROM=$lastMode; WINDOW_MS=${tickAt-lastBgHealthAt}; PCM_FRAMES=${counts[0]-lastBgCounts[0]}; "+
                    "ZERO=${counts[1]-lastBgCounts[1]}; ABOVE_MINUS56=${counts[2]-lastBgCounts[2]}; KWS=${s.wakeState}; "+engine.healthReport())
            }
            lastBgHealthAt=tickAt;lastBgCounts=counts
        }
        if(mode!=lastMode) {
            trace.add(now()-openedAt,mode,turns,"MODE_CHANGED; RX=${s.captureSamples}; KWS=${s.wakeState}")
            lastMode=mode
        }
        if(!s.running){fail("Микрофон остановлен");return}
        if(!s.aec.startsWith("enabled=true")){fail("Потерян AEC");return}
        if(bargeMetricPending){
            val ms=engine.bargeLatency()
            if(ms>=0){lastBargeFlush=ms;flushStats.add(ms);bargeMetricPending=false}
        }
        when(phase) {
            Phase.ARMING -> {
                if(!engine.wakeWorkerStopped()){
                    if(now()-phaseAt>VoiceHealth.RECOVERY_EXIT_MS) fail("KWS: старый поток не завершился")
                    return
                }
                if(s.playing||s.cueBusy||s.speechPending||s.vadActive||s.wakeActive)return
                if(!engine.armWake(name,margin,eou,cue,probe=false,fast=true,autoPromptEnabled=true,endWord=endWord))fail("Не удалось запустить KWS")
                else phase=Phase.WAIT_WAKE
            }
            Phase.WAIT_WAKE -> {
                if(s.wakeState=="ERROR"){fail("Ошибка KWS");return}
                if(s.wakeState in listOf("TIMEOUT","EARLY_REJECTED","CANCELLED")){
                    cooldown();return
                }
                if(s.wakeState!="DETECTED"){
                    val safe=s.wakeState=="LISTENING" && !s.vadActive && !s.cueBusy && !s.playing && !s.speechPending
                    val t=now()
                    when(watchdog.observe(t,engine.captureLastAt(),engine.wakeStalled(t),safe)){
                        VoiceHealth.Action.CAPTURE_STALLED -> fail("WATCHDOG: нет PCM от микрофона")
                        VoiceHealth.Action.WAKE_STALLED -> fail("WATCHDOG: KWS повторно завис")
                        VoiceHealth.Action.REARM_WAKE -> if(engine.cancelStalledWake(t)){
                            watchdog.recovered()
                            note("KWS_REARM_REQUEST")
                            phase=Phase.RECOVER_WAKE
                        }
                        else -> Unit
                    }
                    if(s.wakeState=="LOADING" && now()-phaseAt>30000L)
                        fail("WATCHDOG: KWS не загрузился")
                    return
                }
                if(lastWakeMs<0){
                    val ms=Regex("WORD_END_TO_HIT_EST_MS=(-?\\d+)").find(s.wakeReport)?.groupValues?.get(1)?.toLongOrNull()?:-1
                    if(ms>=0){lastWakeMs=ms;wakeStats.add(ms);note("WAKE_HIT=$ms; RX=${s.captureSamples}")}
                }
                if(!engine.autoCueOk()){fail("Ошибка сигнала");return}
                phase=Phase.WAIT_COMMAND
                beginRecognition(s)
            }
            Phase.WAIT_COMMAND,Phase.BARGE_CAPTURE -> beginRecognition(s)
            Phase.ASR -> {recordNotice();handleBarge()}
            Phase.SPEAKING -> {
                recordNotice()
                val first=engine.autoSpeechFirstWrite()
                if(!promptReply && first>=0 && endToFirstWrite<0) {
                    endToFirstWrite=speechAt-utteranceDoneAt+first;eouStats.add(endToFirstWrite)
                    note("FIRST_WRITE=$first; EOU_TO_WRITE=$endToFirstWrite; "+engine.speechPerfSummary())
                }
                if(handleBarge())return
                when(engine.autoSpeechStatus()) {
                    "DONE"->{val forced=promptReply;if(!forced)completed++;markPlayback(ConversationStore.FINISHED);promptReply=false;cooldown(forced)}
                    "ERROR"->{
                        // The capture thread may have cancelled between the hit check and status read.
                        if(!handleBarge())fail("Ошибка синтеза Supertonic")
                    }
                }
            }
            Phase.RECOVER_WAKE -> {
                if(engine.wakeWorkerStopped()){
                    note("KWS_REARM_READY")
                    lastWakeMs=-1;phase=Phase.ARMING
                }else if(now()-phaseAt>VoiceHealth.RECOVERY_EXIT_MS)fail("WATCHDOG: KWS не завершился после отмены")
            }
            Phase.COOLDOWN -> {
                // This is an output-route tail guard, not an ambient silence detector.
                // TV noise cannot reopen recording or postpone return to KWS.
                if(s.cueBusy||s.playing||s.speechPending){quietSince=-1;return}
                if(quietSince<0)quietSince=now()
                if(now()-quietSince>=300) {
                    if(promptGrant.consume() && engine.armPromptCommand(margin,eou))phase=Phase.WAIT_COMMAND
                    else {lastWakeMs=-1;phase=Phase.ARMING}
                }
            }
            else->Unit
        }
    }
    fun report():String {
        val topic=store?.current()?.title ?: "—"
        return "AUTO=${phase.name}; TURNS=$turns; ASR_READY_MS=$readyMs; ASR_MS=$asrMs; BRIDGE_MS=$bridgeMs; "+
            "VAD_DONE_TO_TTS_REQUEST_MS=$eouToTts; VAD_DONE_TO_FIRST_WRITE_EST_MS=$endToFirstWrite; AUTO_ERROR=$error\n"+
            "ASR_BACKEND=${client.label}; SESSION_FOLLOWUP=false; WAKE_POLICY=EACH_COMMAND; BARGE_ENABLED=$barge; END_WORD_ENABLED=$endWord; END_TEXT_CLEANED=$endTextCleaned; DONE=$completed; INTERRUPTED=$interrupted; EMPTY=$emptyCount; ELAPSED_S=${(now()-openedAt)/1000}\n"+
            "LATENCY_ASR[${asrStats.report()}]; LATENCY_WAKE_EST[${wakeStats.report()}]; LATENCY_VAD_TO_WRITE_EST[${eouStats.report()}]; LATENCY_FLUSH[${flushStats.report()}]; LAST_BARGE_FLUSH_MS=$lastBargeFlush\n"+
            "WAIT_NOTICE_MS=$waitNoticeMs; WAIT_CLIPS=${noticeClips.size}; WAIT_NOTICE_COUNT=$noticeCount; LAST_NOTICE_ID=$lastNoticeId; EOU_TO_NOTICE_MS=$noticeDelay; WAIT_NOTICE_INTERRUPTED=$noticeInterruptions; WAIT_NOTICE_ERROR=$noticeError\n"+
            "WATCHDOG_REARMS=${watchdog.retries()}; MAX_CONTROL_GAP_MS=$maxTickGap; PHASE_AGE_MS=${now()-phaseAt}; ${engine.healthReport()}\n"+
            "TURN_TRACE: ${trace.report()}\n"+
            "BACKGROUND_TRACE: ${backgroundTrace.report()}\n"+
            "TOPIC: $topic\nTEXT: ${text.ifBlank { "—" }}\nANSWER: ${answer.ifBlank { "—" }}"
    }
}
