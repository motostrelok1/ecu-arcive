package com.honorassistant.audiolab

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import android.os.SystemClock

internal data class LabConfig(
    val requestAec: Boolean = true,
    val communicationSource: Boolean = true,
    val lowLatency: Boolean = false
)

internal data class LabSnapshot(
    val running: Boolean = false,
    val playing: Boolean = false,
    val status: String = "Остановлено",
    val aec: String = "—",
    val captureRoute: String = "—",
    val playbackRoute: String = "—",
    val config: LabConfig = LabConfig(),
    val micDb: Double = -120.0,
    val refDb: Double = -120.0,
    val micPeak: Int = 0,
    val clipped: Long = 0,
    val captureSamples: Long = 0,
    val playbackSamples: Long = 0,
    val partialReads: Long = 0,
    val partialWrites: Long = 0,
    val underruns: Int = 0,
    val captureBuffer: Int = 0,
    val playbackBuffer: Int = 0,
    val performanceMode: String = "—",
    val systemVolume: String = "—",
    val measurement: Measurement? = null,
    val error: String? = null,
    val playbackKind: PlaybackKind = PlaybackKind.OFF,
    val sample: SampleInfo? = null,
    val exportStatus: String = "",
    val exporting: Boolean = false,
    val speech: String = "",
    val speechPending: Boolean = false,
    val vadState: String = "IDLE",
    val vadReport: String = "",
    val vadActive: Boolean = false,
    val vadExportable: Boolean = false,
    val wakeState: String = "IDLE",
    val wakeReport: String = "",
    val wakeActive: Boolean = false,
    val wakeProbe: Boolean = false,
    val cueBusy: Boolean = false,
    val cueReport: String = "",
    val autoActive: Boolean = false,
    val autoReport: String = "AUTO=OFF"
)

internal class AudioEngine(
    context: Context,
    private val config: LabConfig,
    private val voiceFixture: ShortArray,
    private val onFault: (String) -> Unit
) {
    private val appContext = context.applicationContext
    @Volatile private var wake: WakeDetector? = null
    private var lastPlaybackAt = 0L
    private data class PendingWake(val margin: Int, val eouMs: Int, val noiseDb: Double, var ready: Boolean = false)
    private data class CueRun(val type: CueSignal.Type, val pcm: ShortArray,
        val requestedAt: Long = android.os.SystemClock.elapsedRealtime())
    // One level per explicit KWS session; shared by both cues, independent of TTS.
    @Volatile private var cuePercent = CueSignal.DEFAULT_PERCENT
    @Volatile private var cueRun: CueRun? = null
    @Volatile private var pendingWake: PendingWake? = null
    private var keywordVad: VadSession? = null
    // Direct captures are permitted only by the explicitly activated auto session.
    private var directCapture = false
    private var directEndQueued = false
    private var bargeGate: BargeGate? = null
    private var bargeDetector: WakeDetector? = null
    private var bargeName = "Алиса"
    private var bargeHandoff = false
    @Volatile private var bargeWordHits = 0
    @Volatile private var bargeRejected = 0
    @Volatile private var bargeWordToHit = -1L
    private var endDetector: WakeDetector? = null
    private var endFedUntil=-1L
    private var endWordEnabled = false
    private var autoPrompt = false
    private var separateReady=false
    @Synchronized fun pendingReadiness()=separateReady
    fun stopWarmReplies()=synthesizer.stopWarm()
    fun warmReplies(sid:Int,speed:Float)=synthesizer.warmReplies(sid,speed)
    private var wakePromptAt = -1L
    private var wakeOnlyEnd = false
    @Volatile private var endWordHits = 0
    @Volatile private var endWordStatus = "OFF"
    private var bargeMargin = 10
    private var bargeEou = 1200
    private var bargeHit = false
    @Volatile private var bargeCount = 0
    private val wakeModels = WakeModelPool()
    @Volatile private var bargeFlushMs = -1L
    // Only awake diagnostic session can use the rolling PCM, until a confirmed boundary.
    private val wakePcm = WakePcmRing(RATE * 5)
    private var fastVad: VadSession? = null
    private var endAfterStart = false
    // Only pending for a bounded decision after a verified fast wake.
    private var pendingSmartStart = false
    private var smartObserved = 0
    private var smartExtra = 0
    private var smartDecodedContinuation = false
    @Volatile private var startPolicy = "—"
    @Volatile private var wakeBoundaryAt = -1L
    @Volatile private var wordEndToStartWrite = -1L
    @Volatile private var handoffMs = 0L
    private val noiseProfile = DoubleArray(25)
    private val ambientLevels=DoubleArray(100)
    private var ambientCount=0
    private var ambientWrite=0
    private var promptNoise=-80.0
    private var noiseCount = 0
    private var noiseWrite = 0
    @Volatile private var startCues = 0
    @Volatile private var endCues = 0
    @Volatile private var startCueMs = -1L
    @Volatile private var endCueMs = -1L
    @Volatile private var cueError = "—"
    private fun cueBusy() = cueRun != null || pendingWake != null
    private val manager = context.getSystemService(AudioManager::class.java)
    private val synthesizer = SupertonicSpeech(appContext)
    @Volatile private var speech: SpeechRun? = null
    private lateinit var record: AudioRecord
    private lateinit var track: AudioTrack
    private var aec: AcousticEchoCanceler? = null
    private var recordThread: Thread? = null
    @Volatile private var renderThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val playbackWanted = AtomicReference(PlaybackKind.OFF)
    private fun signalRender() { renderThread?.let { LockSupport.unpark(it) } }
    private fun requestPlayback(kind: PlaybackKind) {
        playbackWanted.set(kind)
        signalRender()
    }
    @Volatile private var captureAt = -1L
    @Volatile private var captureLevelNonzeroAt = -1L
    // Aggregates only, single capture-thread writer. No audio or detected words stored.
    @Volatile private var captureFrameCount=0L
    @Volatile private var captureZeroFrames=0L
    @Volatile private var captureSpeechLevelFrames=0L
    @Volatile private var captureSpeechLevelAt=-1L
    fun captureHealthCounts()=longArrayOf(captureFrameCount,captureZeroFrames,captureSpeechLevelFrames)
    fun captureLastAt() = captureAt
    fun wakeWorkerStopped() = wake?.workerStopped() != false
    fun wakeStalled(now:Long) = wake?.stalled(now) == true
    @Synchronized fun cancelStalledWake(now:Long):Boolean {
        if(!running.get() || busy() || playing || playbackWanted.get()!=PlaybackKind.OFF)return false
        val d=wake ?: return false
        if(!d.cancelIfStalled(now))return false
        wakePcm.clear()
        return true
    }
    fun healthReport():String {
        val now=SystemClock.elapsedRealtime()
        fun age(at:Long)=if(at<0)-1 else (now-at).coerceAtLeast(0L)
        val silenced=runCatching { record.activeRecordingConfiguration?.isClientSilenced }.getOrNull()
        return "CAPTURE_AGE_MS=${age(captureAt)}; MIC_NONZERO_AGE_MS=${age(captureLevelNonzeroAt)}; MIC_ABOVE_MINUS56_AGE_MS=${age(captureSpeechLevelAt)}; MIC_CLIENT_SILENCED=${silenced ?: "UNKNOWN"}; RX=$captureSamples; " +
            (wake?.healthReport(now) ?: "KWS_WORKER_ALIVE=false")
    }
    private val faultSent = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private var previousMode: Int? = null
    private var selectedSpeaker = false
    @Volatile private var playing = false
    @Volatile private var activeKind = PlaybackKind.OFF
    @Volatile private var aecInitial = "—"
    @Volatile private var captureRoute = "—"
    @Volatile private var playbackRoute = "—"
    @Volatile private var micDb = -120.0
    @Volatile private var refDb = -120.0
    @Volatile private var micPeak = 0
    @Volatile private var clipped = 0L
    @Volatile private var captureSamples = 0L
    @Volatile private var playbackSamples = 0L
    @Volatile private var partialReads = 0L
    @Volatile private var partialWrites = 0L
    @Volatile private var underruns = 0
    @Volatile private var captureBuffer = 0
    @Volatile private var playbackBuffer = 0
    @Volatile private var performanceMode = "—"
    @Volatile private var error: String? = null
    @Volatile private var window: MeterWindow? = null
    @Volatile private var sample: PcmCapture? = null
    @Volatile private var vad: VadSession? = null
    @Volatile private var vadKind = PlaybackKind.OFF
    @Volatile private var vadVolume = "—"

    // Service verifies RECORD_AUDIO and notification permission before calling.
    @SuppressLint("MissingPermission")
    fun start() {
        check(!running.get())
        try {
            check(manager.mode == AudioManager.MODE_NORMAL) {
                "Аудиорежим занят другим приложением/звонком. Завершите связь и повторите."
            }
            previousMode = manager.mode
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            val speaker = manager.availableCommunicationDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            } ?: throw IllegalStateException("Встроенный динамик недоступен")
            selectedSpeaker = manager.setCommunicationDevice(speaker)
            check(selectedSpeaker) { "Не удалось выбрать встроенный динамик" }

            val recMin = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val outMin = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(recMin > 0 && outMin > 0) { "PCM16 mono 16 кГц недоступен на этом маршруте" }
            val source = if (config.communicationSource) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                else MediaRecorder.AudioSource.MIC
            record = AudioRecord.Builder().setAudioSource(source)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(recMin, FRAME * 2 * 4)).build()
            check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
            captureBuffer = record.bufferSizeInFrames
            check(record.sampleRate == RATE) { "Фактическая частота захвата не 16 кГц" }
            configureAec()

            val builder = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(outMin, FRAME * 2 * 4))
            if (config.lowLatency) builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            track = builder.build()
            check(track.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack not initialized" }
            check(track.sampleRate == RATE) { "Фактическая частота вывода не 16 кГц" }
            playbackBuffer = track.bufferSizeInFrames
            performanceMode = when (track.performanceMode) {
                AudioTrack.PERFORMANCE_MODE_LOW_LATENCY -> "LOW_LATENCY"
                AudioTrack.PERFORMANCE_MODE_POWER_SAVING -> "POWER_SAVING"
                else -> "NONE"
            }

            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Микрофон не запустился" }
            running.set(true)
            captureAt=SystemClock.elapsedRealtime()
            recordThread = Thread(::captureLoop, "lab-capture").also { it.start() }
            renderThread = Thread(::renderLoop, "lab-render").also { it.start() }
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
            stop()
            throw e
        }
    }

    private fun configureAec() {
        if (!AcousticEchoCanceler.isAvailable()) {
            aecInitial = "API: отсутствует; системная обработка источника возможна"
            return
        }
        try {
            aec = AcousticEchoCanceler.create(record.audioSessionId)
            val effect = aec
            if (effect == null) {
                aecInitial = "API: create вернул null"
                return
            }
            val before = effect.enabled
            val controlled = effect.hasControl()
            val rc = if (controlled) effect.setEnabled(config.requestAec) else -1
            aecInitial = "default=$before; hasControl=$controlled; setEnabled=$rc"
        } catch (e: Exception) {
            aecInitial = "API: ошибка ${e.javaClass.simpleName}"
        }
    }
    private fun busy(): Boolean = sample?.snapshot()?.finished == false || window?.snapshot()?.finished == false ||
        vad?.isActive() == true || cueBusy()
    @Synchronized fun armWake(name: String, margin: Int, eouMs: Int, levelPercent: Int, probe: Boolean = false, fast: Boolean = true, autoPromptEnabled:Boolean=false, endWord:Boolean=false): Boolean {
        if (!running.get() || busy() || wake?.active() == true || name !in WakeDetector.names ||
            margin !in listOf(6, 10, 14) || eouMs !in listOf(500, 800, 1200, 2000)) return false
        directCapture = false
        directEndQueued = false
        disarmBarge(); bargeHit = false;bargeHandoff=false
        stopEndWord()
        separateReady=false;autoPrompt=autoPromptEnabled;endWordEnabled=endWord
        wakePromptAt=-1L;wakeOnlyEnd=false
        // Prior manual test audio cannot be exported as a pre-activation command.
        vad?.cancel()
        vad = null
        sample = null
        window = null
        keywordVad = null
        fastVad = null
        endAfterStart = false
        pendingSmartStart = false
        smartObserved = 0
        smartExtra = 0
        smartDecodedContinuation = false
        startPolicy = "—"
        wakePcm.clear()
        wakeBoundaryAt = -1L
        wordEndToStartWrite = -1L
        handoffMs = 0L
        noiseCount = 0
        noiseWrite = 0
        ambientCount=0;ambientWrite=0;promptNoise=-80.0
        cuePercent = CueSignal.clampPercent(levelPercent)
        startCues = 0
        endCues = 0
        startCueMs = -1L
        endCueMs = -1L
        cueError = "—"
        wake?.cancel()
        wake = WakeDetector(appContext, name, margin, eouMs, probe, fast, wakeModels).also { it.start() }
        return true
    }
    @Synchronized fun cancelWake() { wake?.cancel(); wakePcm.clear() }
    @Synchronized private fun wakeFrame(data: ShortArray, n: Int, db: Double) {
        val now = android.os.SystemClock.elapsedRealtime()
        val playback = playbackWanted.get() != PlaybackKind.OFF || activeKind != PlaybackKind.OFF || playing
        if (playback) lastPlaybackAt = now
        val detector = wake ?: return
        if (!detector.active() || !running.get()) { wakePcm.clear(); return }
        val blocked = playback || (lastPlaybackAt != 0L && now - lastPlaybackAt < 300L)
        if (blocked) {
            noiseCount = 0
            noiseWrite = 0
            wakePcm.clear()
        } else if (detector.state() == "LISTENING" && (!detector.fast || detector.probe || db <= -45.0)) {
            // Scalar level history only; no pre-activation PCM in the VAD.
            noiseProfile[noiseWrite] = db
            noiseWrite = (noiseWrite + 1) % noiseProfile.size
            noiseCount = minOf(noiseCount + 1, noiseProfile.size)
        }
        // Separate scalar history includes TV sound as well as silence; no audio is stored here.
        if(!blocked && detector.state()=="LISTENING"){
            ambientLevels[ambientWrite]=db
            ambientWrite=(ambientWrite+1)%ambientLevels.size
            ambientCount=minOf(ambientCount+1,ambientLevels.size)
        }
        // Include frames before/after decoder hit, but never write idle PCM out.
        val frameStart = captureSamples - n
        if (!blocked && detector.fast && !detector.probe && detector.state() in listOf("LISTENING", "PAUSED", "HIT_PENDING"))
            wakePcm.append(frameStart, data, n)
        detector.feed(data, n, blocked, frameStart)
        val hit = if (!blocked && !detector.probe) detector.consumeHit() else null
        if (hit != null) {
            val noise = if (detector.fast && noiseCount >= 5) noiseProfile.copyOf(noiseCount).sortedArray()[noiseCount / 4]
                else if (noiseCount == noiseProfile.size) noiseProfile.sortedArray()[noiseProfile.size / 4] else -120.0
            wakeBoundaryAt = hit.boundaryAt
            if(autoPrompt){
                promptNoise=if(ambientCount>=25)ambientLevels.copyOf(ambientCount).sortedArray()[ambientCount/4] else -80.0
                wakePcm.clear()
                separateReady=true
                startPolicy="WAIT_FOR_READY_REPLY"
                return
            }
            if (!hit.fast) {
                startPolicy = "BASELINE_START"
                pendingWake = PendingWake(detector.margin, detector.eouMs, noise)
                queueCue(CueSignal.Type.START)
            } else {
                val postName = wakePcm.from(hit.boundary)
                wakePcm.clear()
                if (postName == null) {
                    cueError = "Граница имени за пределами RAM-буфера"
                    return
                }
                handoffMs = postName.size * 1000L / RATE
                vad?.cancel()
                vadKind = PlaybackKind.OFF
                vadVolume = "${manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/${manager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}"
                val next = VadSession(detector.margin, detector.eouMs, noise, -45)
                vad = next
                keywordVad = next
                fastVad = next
                startEndWord(postName,hit.boundary)
                next.add(postName, postName.size)
                postName.fill(0)
                pendingSmartStart = true
                startPolicy = "PENDING"
                smartObserved = postName.size
                smartExtra = 0
                smartDecodedContinuation = hit.continuation
                decideSmartStart(next)
                if (!next.isActive() && fastVad === next) {
                    keywordVad = null
                    queueCue(CueSignal.Type.END)
                }
            }
        }
    }
    // Only the confirmed wake may enter this decision. The VAD always continues.
    private fun decideSmartStart(take: VadSession) {
        if (!pendingSmartStart) return
        // At a confirmed interruption the render thread still owns AudioTrack.
        // Leave the VAD running and only select/play START after pause/flush.
        if(bargeHandoff && (playing || activeKind!=PlaybackKind.OFF || playbackWanted.get()!=PlaybackKind.OFF))return
        val decision = if (!take.isActive()) SmartStartCue.Decision.SKIP else
            SmartStartCue.decide(smartDecodedContinuation, take.hasSpeechCandidate(), take.hasPartialOnset(), smartObserved, smartExtra)
        when (decision) {
            SmartStartCue.Decision.WAIT -> Unit
            SmartStartCue.Decision.SKIP -> {
                pendingSmartStart = false
                startPolicy = "SKIPPED_CONTINUOUS"
            }
            SmartStartCue.Decision.START -> {
                pendingSmartStart = false
                startPolicy = "START_AFTER_PAUSE"
                queueCue(CueSignal.Type.START)
            }
        }
    }
    // Called under the AudioEngine monitor. No concurrent playback or cue is allowed.
    private fun queueCue(type: CueSignal.Type) {
        if (type == CueSignal.Type.END && cueRun?.type == CueSignal.Type.START) {
            endAfterStart = true
            return
        }
        if (!running.get() || playbackWanted.get() != PlaybackKind.OFF || activeKind != PlaybackKind.OFF || cueRun != null) {
            cueError = "Маршрут занят"
            if (type == CueSignal.Type.START) {
                pendingWake = null
                fastVad?.cancel()
                fastVad = null
                keywordVad = null
                endAfterStart = false
            }
            return
        }
        cueRun = CueRun(type, CueSignal.create(type, cuePercent))
        requestPlayback(PlaybackKind.CUE)
    }
    @Synchronized private fun processVadFrame(data: ShortArray, n: Int) {
        val pending = pendingWake
        if (pending != null && pending.ready && running.get()) {
            // Skip this frame, which may have been captured during the tail of the cue.
            // The next captured frame is the first VAD input.
            vad?.cancel()
            vadKind = PlaybackKind.OFF
            vadVolume = "${manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/${manager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}"
            val next = VadSession(pending.margin, pending.eouMs, pending.noiseDb)
            vad = next
            keywordVad = next
            startEndWord()
            pendingWake = null
            return
        }
        val take = vad ?: return
        if (!take.isActive()) {
            if(pendingSmartStart && take===fastVad)decideSmartStart(take)
            return
        }
        take.add(data, n)
        if (pendingSmartStart && take === fastVad) {
            smartObserved += n
            smartExtra += n
            decideSmartStart(take)
        }
        if (!take.isActive() && take === keywordVad) {
            keywordVad = null
            queueCue(CueSignal.Type.END)
        }
    }
    @Synchronized fun armVad(margin: Int, eouMs: Int): Boolean {
        if (!running.get() || busy() || wake?.active() == true || margin !in listOf(6, 10, 14) || eouMs !in listOf(500, 800, 1200, 2000) ||
            playbackWanted.get() != activeKind) return false
        vad?.cancel()
        vadKind = activeKind
        vadVolume = "${manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/${manager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}"
        keywordVad = null
        fastVad = null
        endAfterStart = false
        pendingSmartStart = false
        vad = VadSession(margin, eouMs)
        return true
    }
    @Synchronized fun cancelVad() {
        if (pendingWake != null) {
            pendingWake = null
            if (cueRun?.type == CueSignal.Type.START) playbackWanted.compareAndSet(PlaybackKind.CUE, PlaybackKind.OFF)
        }
        pendingSmartStart = false
        val wasKeyword = keywordVad != null && keywordVad?.isActive() == true
        keywordVad = null
        vad?.cancel()
        if (wasKeyword && running.get()) queueCue(CueSignal.Type.END)
    }
    @Synchronized fun completedVad(): Pair<SampleInfo, ShortArray>? {
        if (wake?.active() == true) return null
        val data = vad?.completed() ?: return null
        return SampleInfo(data.size, data.size, levels(data, data.size).db, vadKind, vadVolume) to data
    }
    @Synchronized fun armPromptCommand(margin: Int, eouMs: Int): Boolean {
        if (!running.get() || busy() || wake?.active() == true || playing ||
            playbackWanted.get() != PlaybackKind.OFF || activeKind != PlaybackKind.OFF) return false
        vad?.cancel()
        keywordVad = null; fastVad = null; pendingSmartStart = false
        directCapture = true; directEndQueued = false
        vadKind = PlaybackKind.OFF
        vadVolume = "—"
        // One capture granted by a confirmed wake and spoken readiness prompt only.
        val seconds=appContext.getSharedPreferences("auto77",0).getInt("seconds",10)
        vad = VadSession(margin,eouMs,promptNoise,-28,seconds)
        wakePromptAt=-1L;wakeOnlyEnd=false;bargeHandoff=false
        startPolicy="AFTER_WAKE_PROMPT"
        startEndWord()
        return true
    }
    private fun newBargeDetector()=WakeDetector(appContext,bargeName,bargeMargin,bargeEou,
        probe=false,fast=true,pool=wakeModels,bargeSession=true).also{it.start()}
    @Synchronized fun armBarge(name:String, margin: Int, eouMs: Int) {
        disarmBarge()
        bargeHit = false
        bargeMargin = margin; bargeEou = eouMs;bargeName=name
        bargeFlushMs = -1
        if(config.communicationSource && config.requestAec) {
            bargeGate=BargeGate()
            bargeDetector=newBargeDetector()
        }
    }
    @Synchronized private fun bargeFrame(data: ShortArray,n: Int,db: Double) {
        val gate=bargeGate ?: return
        val run=speech ?: return
        val detector=bargeDetector ?: return
        val frameStart=captureSamples-n
        val allowed=playbackWanted.get()==PlaybackKind.TTS && activeKind==PlaybackKind.TTS &&
            (run.firstWrite.get()>=0 || run.noticeFirstWrite.get()>=0) && !run.cancelled.get() &&
            runCatching{aec?.enabled==true}.getOrDefault(false)
        if(!allowed){gate.reset();detector.feed(data,n,true,frameStart);return}
        if(!detector.active()){
            if(detector.state() in listOf("TIMEOUT","EARLY_REJECTED","DETECTED","CANCELLED")){
                gate.reset();bargeDetector=newBargeDetector()
            }
            return // ERROR fails closed; never fall back to an energy-triggered interruption.
        }
        gate.add(frameStart,data,n,db,refDb)
        detector.feed(data,n,false,frameStart)
        val hit=detector.consumeHit() ?: return
        val postName=gate.confirm(hit.fast,hit.wordStart,hit.boundary)
        gate.reset()
        if(postName==null){bargeRejected++;bargeDetector=newBargeDetector();return}
        if(playbackWanted.get()!=PlaybackKind.TTS || run.ended){
            postName.fill(0);return
        }
        // Finalized exact wake + near-end evidence are the only automatic TTS cancellation path.
        bargeWordHits++;bargeWordToHit=(android.os.SystemClock.elapsedRealtime()-hit.boundaryAt).coerceAtLeast(0)
        bargeGate=null;bargeHit=true;bargeCount++;bargeHandoff=true
        run.cancel()
        requestPlayback(PlaybackKind.OFF)
        vad?.cancel()
        keywordVad=null
        fastVad=null
        if(autoPrompt){
            postName.fill(0)
            separateReady=true
            directCapture=false
            pendingSmartStart=false
            stopEndWord()
            return
        }
        directCapture=true;directEndQueued=false;vadKind=PlaybackKind.TTS;vadVolume="—"
        val next=VadSession(bargeMargin,bargeEou,-80.0,-45)
        vad=next;fastVad=next
        wakePromptAt=android.os.SystemClock.elapsedRealtime()+2000L;wakeOnlyEnd=false
        startPolicy="PENDING";pendingSmartStart=true;smartObserved=postName.size;smartExtra=0
        smartDecodedContinuation=hit.continuation
        wakeBoundaryAt=hit.boundaryAt
        handoffMs=postName.size*1000L/RATE
        startEndWord(postName,hit.boundary)
        next.add(postName,postName.size);postName.fill(0)
        decideSmartStart(next)
    }
    @Synchronized fun takeBargeHit(): Boolean {
        val hit = bargeHit;bargeHit=false;return hit
    }
    @Synchronized fun disarmBarge() {
        bargeGate?.reset();bargeGate=null
        bargeDetector?.cancel()
    }
    private fun stopEndWord() {
        endDetector?.cancel();endDetector=null;endFedUntil=-1L
    }
    private fun startEndWord(seed:ShortArray?=null,seedStart:Long=-1L) {
        stopEndWord()
        if(!endWordEnabled){endWordStatus="OFF";return}
        endWordStatus="ARMED"
        endDetector=WakeDetector(appContext,"Приём",10,1200,probe=false,fast=true,
            pool=wakeModels,endWord=true).also{d->
                if(seed!=null && seedStart>=0){
                    var pos=0
                    while(pos<seed.size){
                        val n=minOf(FRAME,seed.size-pos)
                        val frame=seed.copyOfRange(pos,pos+n)
                        d.feed(frame,n,false,seedStart+pos)
                        frame.fill(0);pos+=n
                    }
                    endFedUntil=seedStart+seed.size
                }
                d.start()
            }
    }
    @Synchronized private fun endWordFrame(data:ShortArray,n:Int) {
        val detector=endDetector ?:return
        val take=vad ?:return
        if(!take.isActive()){stopEndWord();return}
        val frameStart=captureSamples-n
        val flushingBarge=bargeHandoff && activeKind==PlaybackKind.TTS && playbackWanted.get()==PlaybackKind.OFF
        val blocked=!flushingBarge && (playing || activeKind!=PlaybackKind.OFF || playbackWanted.get()!=PlaybackKind.OFF)
        if(frameStart>=endFedUntil){detector.feed(data,n,blocked,frameStart);endFedUntil=captureSamples}
        if(blocked || flushingBarge)return
        val hit=detector.consumeHit()
        if(hit==null){
            if(!detector.active()){
                endWordStatus=detector.state()
                if(detector.state() in listOf("TIMEOUT","EARLY_REJECTED","CANCELLED"))startEndWord()
            }
            return
        }
        val result=if(hit.wordStart>=0 && hit.wordStart<=hit.boundary && hit.boundary<=captureSamples)
            take.finishBeforeTail(captureSamples-hit.wordStart) else VadSession.EndResult.INVALID
        endWordStatus=result.name
        if(result==VadSession.EndResult.CUT){
            endWordHits++;if(pendingSmartStart)startPolicy="SKIPPED_CONTINUOUS";pendingSmartStart=false;stopEndWord()
            if(keywordVad===take){keywordVad=null;queueCue(CueSignal.Type.END)}
        }else if(result==VadSession.EndResult.EMPTY && directCapture && separateReady==false && wakePromptAt<0){
            // A verified stop marker with no usable preceding speech closes the capture.
            endWordHits++;take.cancel();stopEndWord();directEndQueued=true
            queueCue(CueSignal.Type.END)
        }else if(result==VadSession.EndResult.EMPTY && wakePromptAt>=0){
            endWordHits++;wakeOnlyEnd=true;pendingSmartStart=false
            keywordVad=null;take.cancel();stopEndWord();queueCue(CueSignal.Type.END)
        }else startEndWord()
    }
    @Synchronized fun continuousCommand()=startPolicy=="SKIPPED_CONTINUOUS"
    @Synchronized fun wakePromptEligible()=wakePromptAt>=0 && endWordEnabled
    @Synchronized fun takeWakePrompt():Boolean {
        if(separateReady){
            if(cueBusy() || playing || activeKind!=PlaybackKind.OFF ||
                playbackWanted.get()!=PlaybackKind.OFF || speech?.let{!it.ended}==true)return false
            separateReady=false
            cancelWake();disarmBarge();stopEndWord()
            bargeHandoff=false
            return true
        }
        if(wakePromptAt<0 || cueBusy() || playing || activeKind!=PlaybackKind.OFF ||
            playbackWanted.get()!=PlaybackKind.OFF)return false
        val take=vad ?:return false
        val timed=android.os.SystemClock.elapsedRealtime()>=wakePromptAt &&
            take.getStateName()=="WAITING" && !take.hasPartialOnset()
        if(!wakeOnlyEnd&&!timed)return false
        wakePromptAt=-1L;wakeOnlyEnd=false;pendingSmartStart=false
        keywordVad=null;fastVad=null;directCapture=false;directEndQueued=false;bargeHandoff=false
        take.cancel();stopEndWord();cancelWake();disarmBarge()
        return true
    }
    @Synchronized fun bargeLatency(): Long = bargeFlushMs
    @Synchronized fun takeAutoVad(): ShortArray? {
        if (cueBusy() || playing || activeKind != PlaybackKind.OFF || playbackWanted.get() != PlaybackKind.OFF) return null
        if(vad?.getStateName()=="DONE"){wakePromptAt=-1L;wakeOnlyEnd=false;stopEndWord()}
        if (directCapture) {
            if (vad?.getStateName() != "DONE") return null
            if (!directEndQueued) {
                directEndQueued=true
                queueCue(CueSignal.Type.END)
                return null
            }
            return vad?.takeCompleted()
        }
        if (wake?.probe != false || wake?.state() != "DETECTED") return null
        return vad?.takeCompleted()
    }
    @Synchronized fun cancelAuto() {
        separateReady=false
        disarmBarge();bargeHit=false;directCapture=false;directEndQueued=false
        stopEndWord();wakePromptAt=-1L;wakeOnlyEnd=false;bargeHandoff=false
        cancelWake()
        pendingWake = null
        pendingSmartStart = false
        keywordVad = null
        fastVad = null
        endAfterStart = false
        vad?.cancel()
        speech?.cancel()
        requestPlayback(PlaybackKind.OFF)
    }
    @Synchronized fun autoCueOk() = cueError == "—"
    @Synchronized fun autoSpeechConfirmed(): Int = speech?.confirmedPhrases ?: 0
    @Synchronized fun autoSpeechFirstWrite(): Long = speech?.firstWrite?.get() ?: -1L
    fun speechPerfSummary():String = speech?.let {
        "TTS_DISPATCH=${it.workerStartMs}; TTS_NICE=${it.workerNice}; TTS_CPU_MASK=${it.workerCpuMask}; GEN_WALL=${it.firstGenWallMs}; GEN_THREAD_CPU=${it.firstGenThreadCpuMs}; GEN_PROC_CPU=${it.firstGenProcessCpuMs}"
    } ?: "TTS_PERF=UNKNOWN"
    @Synchronized fun autoSpeechStatus(): String {
        val run = speech ?: return "ERROR"
        if (run.error != null || run.cancelled.get()) return "ERROR"
        return if (run.ended && !playing && playbackWanted.get() == PlaybackKind.OFF) "DONE" else "RUNNING"
    }
    @Synchronized fun setPlayback(kind: PlaybackKind) {
        if (running.get() && !busy() && playbackWanted.get() != PlaybackKind.TTS) requestPlayback(kind)
    }
    fun loadWaitNotices(sid:Int)=WaitNoticeCatalog.load(appContext.assets,if(sid>=10)7 else sid)
    @Synchronized fun autoNoticeWrite():Pair<Int,Long>? {
        val run=speech ?: return null
        val clip=run.notice?.clip ?: return null
        val at=run.noticeFirstWrite.get()
        return if(at>=0)clip.id to at else null
    }
    @Synchronized fun beginAutoResponse(sid:Int,speed:Float,notice:WaitNotice?):Boolean {
        if(!running.get() || busy() || playbackWanted.get()!=PlaybackKind.OFF ||
            speech?.let { it.cancelled.get() && !it.ended }==true || activeKind!=PlaybackKind.OFF ||
            sid !in 0..14 || speed !in .7f..1.5f)return false
        speech=SpeechRun(sid,speed,emptyList(),notice=notice,deferred=true)
        requestPlayback(PlaybackKind.TTS)
        return true
    }
    @Synchronized fun completeAutoResponse(text:String,resumeFrom:Int=0,suppressNotice:Boolean=false):Boolean {
        val run=speech?:return false
        if(run.cancelled.get() || run.planInstalled || playbackWanted.get()!=PlaybackKind.TTS)return false
        val phrases=speechPhrases(RussianSpeechNormalizer.normalize(text))
        if(phrases.isEmpty())return false
        val start=resumeFrom.coerceIn(0,phrases.lastIndex)
        if(suppressNotice)run.notice?.suppressed=true
        run.installPlan(phrases.drop(start),start)
        synthesizer.launch(run,::signalRender)
        return true
    }
    @Synchronized fun speak(text: String, sid: Int, speed: Float, resumeFrom: Int = 0, acknowledgement:String?=null): Boolean {
        if (!running.get() || busy() || playbackWanted.get() != PlaybackKind.OFF ||
            speech?.let { it.cancelled.get() && !it.ended } == true || activeKind != PlaybackKind.OFF || sid !in 0..14 || speed !in .7f..1.5f) return false
        val phrases = speechPhrases(RussianSpeechNormalizer.normalize(text))
        if (phrases.isEmpty()) return false
        val start = resumeFrom.coerceIn(0,phrases.lastIndex)
        val lead=if(acknowledgement.isNullOrBlank()) emptyList() else speechPhrases(acknowledgement)
        val run = SpeechRun(sid, speed, lead+phrases.drop(start),start,lead.size)
        speech = run
        requestPlayback(PlaybackKind.TTS)
        synthesizer.launch(run, ::signalRender)
        return true
    }
    @Synchronized fun stopSpeech() {
        if (playbackWanted.get() != PlaybackKind.TTS) return
        speech?.cancel()
        if (vad?.isActive() == true) cancelVad()
        if (sample?.snapshot()?.finished == false) sample = null
        if (window?.snapshot()?.finished == false) window = null
        requestPlayback(PlaybackKind.OFF)
    }
    @Synchronized fun measure() {
        if (running.get() && !busy() && wake?.active() != true && playbackWanted.get() == activeKind) window = MeterWindow()
    }
    @Synchronized fun recordSample(): Boolean {
        if (!running.get() || busy() || wake?.active() == true || playbackWanted.get() != activeKind) return false
        val volume = "${manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/${manager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}"
        sample = PcmCapture(activeKind, volume)
        return true
    }
    @Synchronized fun completedSample(): Pair<SampleInfo, ShortArray>? {
        if (wake?.active() == true) return null
        val take = sample ?: return null
        return take.completed()?.let { take.snapshot() to it }
    }
    private fun fault(message: String) {
        if (!running.get()) return
        error = message
        if (faultSent.compareAndSet(false, true)) {
            running.set(false)
            requestPlayback(PlaybackKind.OFF)
            onFault(message)
        }
    }
    private fun captureLoop() {
        val data = ShortArray(FRAME)
        var routeAt=-1000L
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            while (running.get()) {
                val n = record.read(data, 0, data.size, AudioRecord.READ_BLOCKING)
                if (n <= 0) {
                    if (running.get()) fault("AudioRecord.read=$n")
                    break
                }
                if (!running.get()) break
                if (n != data.size) partialReads++
                val lv = levels(data, n)
                micDb = lv.db; micPeak = lv.peak; clipped += lv.clipped
                captureSamples += n
                captureAt=SystemClock.elapsedRealtime()
                if(lv.peak>0)captureLevelNonzeroAt=captureAt
                else captureZeroFrames++
                if(lv.db>=-56.0){captureSpeechLevelFrames++;captureSpeechLevelAt=captureAt}
                captureFrameCount++
                if(captureAt-routeAt>=1000L){captureRoute=describe(record.routedDevice);routeAt=captureAt}
                window?.add(data, n)
                sample?.add(data, n)
                // Feed the old VAD first: the triggering frame is already in the barge seed.
                processVadFrame(data, n)
                bargeFrame(data,n,lv.db)
                wakeFrame(data, n, lv.db)
                endWordFrame(data,n)
            }
        } catch (e: Exception) { fault("Capture: ${e.message}") }
    }
    private fun renderLoop() {
        var signal = TestSignal()
        var voice = FixturePlayer(voiceFixture)
        val data = ShortArray(FRAME)
        var routeAt=-1000L
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            while (running.get()) {
                val requested = playbackWanted.get()
                val run = speech
                if (requested == PlaybackKind.CUE) {
                    val cue = cueRun
                    if (cue != null) renderCue(cue)
                    else playbackWanted.compareAndSet(PlaybackKind.CUE, PlaybackKind.OFF)
                    continue
                }
                if (requested == PlaybackKind.OFF) {
                    val hadTrack = playing
                    if (playing) {
                        track.pause()
                        track.flush()
                        playing = false
                        activeKind = PlaybackKind.OFF
                        refDb = -120.0
                    }
                    synchronized(this) {
                        // A start cue can be cancelled before the render thread sees it.
                        if (playbackWanted.get() == PlaybackKind.OFF && cueRun != null) cueRun = null
                    }
                    if (run?.cancelled?.get() == true) {
                        run.playingAudio = false
                        if (hadTrack) {
                            run.flushed.compareAndSet(-1L, run.now())
                            if (run.stopRequest.get() >= 0) bargeFlushMs = run.flushed.get()-run.stopRequest.get()
                        }
                        run.ended = true
                    }
                    LockSupport.parkNanos(100_000_000L)
                    continue
                }
                if (requested == PlaybackKind.TTS && !playing && run != null && !run.hasAudio()) {
                    if (run.done) { run.ended = true; playbackWanted.compareAndSet(requested, PlaybackKind.OFF) }
                    LockSupport.parkNanos(100_000_000L)
                    continue
                }
                if (!playing) {
                    signal = TestSignal()
                    voice = FixturePlayer(voiceFixture)
                    if(requested==PlaybackKind.TTS)run?.beginTrack(track.playbackHeadPosition)
                    track.play()
                    routeAt=-1000L
                    activeKind = requested
                    playing = true
                }
                if (requested != activeKind) {
                    track.pause()
                    track.flush()
                    playing = false
                    activeKind = PlaybackKind.OFF
                    continue
                }
                var real = 0
                when (activeKind) {
                    PlaybackKind.VOICE -> voice.fill(data)
                    PlaybackKind.NOISE -> signal.fill(data)
                    PlaybackKind.TTS -> {
                        checkNotNull(run)
                        run.playingAudio = true
                        real = run.fill(data)
                        val occupied=real+run.noticeSamples
                        if (run.exhausted()) run.drain += data.size - occupied
                        else if (occupied < data.size) run.gapSamples += data.size - occupied
                    }
                    else -> data.fill(0)
                }
                var offset = 0
                while (offset < data.size && running.get() && playbackWanted.get() == requested) {
                    val n = track.write(data, offset, data.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (n <= 0) {
                        if (running.get() && playbackWanted.get() == requested) fault("AudioTrack.write=$n")
                        break
                    }
                    if (n != data.size - offset) partialWrites++
                    val before=offset
                    offset += n
                    playbackSamples += n
                    if (requested == PlaybackKind.TTS && run != null) {
                        run.written(n,track.playbackHeadPosition)
                        if(run.noticeSamples>0 && before<run.noticeSamples)
                            run.noticeFirstWrite.compareAndSet(-1L,SystemClock.elapsedRealtime())
                        if(real>0 && offset>run.noticeSamples && before<run.noticeSamples+real)
                            run.firstWrite.compareAndSet(-1L, run.now())
                    }
                }
                refDb = if (offset > 0) levels(data, offset).db else -120.0
                underruns = track.underrunCount
                val routeNow=SystemClock.elapsedRealtime()
                if(routeNow-routeAt>=1000L){playbackRoute=describe(track.routedDevice);routeAt=routeNow}
                // Write enough trailing silence to let queued speech drain before pause/flush.
                if (requested == PlaybackKind.TTS && run != null && run.exhausted() &&
                    run.drain >= playbackBuffer + FRAME && playbackWanted.compareAndSet(requested, PlaybackKind.OFF)) {
                    run.playingAudio = false
                    run.ended = true
                }
            }
        } catch (e: InterruptedException) {
            if (running.get()) fault("Render interrupted")
        } catch (e: Exception) { fault("Render: ${e.message}") }
    }
    /** Only the render thread owns the shared AudioTrack while the cue is playing. */
    private fun renderCue(cue: CueRun) {
        val data = ShortArray(FRAME)
        var sent = 0L
        var complete = false
        var failure = false
        val base = track.playbackHeadPosition.toLong() and 0xffffffffL
        val deadline = android.os.SystemClock.elapsedRealtime() + 1500L
        try {
            if (!running.get() || playbackWanted.get() != PlaybackKind.CUE) return
            track.play()
            activeKind = PlaybackKind.CUE
            playing = true
            while (running.get() && playbackWanted.get() == PlaybackKind.CUE &&
                android.os.SystemClock.elapsedRealtime() < deadline) {
                val head = ((track.playbackHeadPosition.toLong() and 0xffffffffL) - base) and 0xffffffffL
                if (sent >= cue.pcm.size && head >= cue.pcm.size && head <= sent) {
                    complete = true
                    break
                }
                data.fill(0)
                if (sent < cue.pcm.size) {
                    val from = sent.toInt()
                    val count = minOf(FRAME, cue.pcm.size - from)
                    System.arraycopy(cue.pcm, from, data, 0, count)
                }
                var offset = 0
                while (offset < FRAME && running.get() && playbackWanted.get() == PlaybackKind.CUE) {
                    val n = track.write(data, offset, FRAME - offset, AudioTrack.WRITE_BLOCKING)
                    if (n <= 0) {
                        failure = running.get() && playbackWanted.get() == PlaybackKind.CUE
                        break
                    }
                    if (n != FRAME - offset) partialWrites++
                    if (sent == 0L) {
                        val dt = android.os.SystemClock.elapsedRealtime() - cue.requestedAt
                        if (cue.type == CueSignal.Type.START) {
                            startCueMs = dt
                            if (wakeBoundaryAt >= 0L) wordEndToStartWrite =
                                (android.os.SystemClock.elapsedRealtime() - wakeBoundaryAt).coerceAtLeast(0)
                        } else endCueMs = dt
                    }
                    sent += n.toLong()
                    offset += n
                    playbackSamples += n.toLong()
                }
                refDb = if (offset > 0) levels(data, offset).db else -120.0
                underruns = track.underrunCount
                playbackRoute=describe(track.routedDevice)
                if (offset < FRAME) break
            }
        } finally {
            // Pause/flush only after playback-head reached the cue including its silent tail,
            // or cancellation/error. Hardware/acoustic latency still needs device testing.
            runCatching { track.pause() }
            runCatching { track.flush() }
            playing = false
            activeKind = PlaybackKind.OFF
            refDb = -120.0
            synchronized(this) {
                val stillRequested = running.get() && playbackWanted.get() == PlaybackKind.CUE
                playbackWanted.compareAndSet(PlaybackKind.CUE, PlaybackKind.OFF)
                if (cueRun === cue) {
                    if (stillRequested && complete) {
                        if (cue.type == CueSignal.Type.START) {
                            startCues++
                            pendingWake?.ready = true
                        } else endCues++
                    } else if (stillRequested) {
                        cueError = if (failure) "AudioTrack.write" else "Тайм-аут вывода сигнала"
                        if (cue.type == CueSignal.Type.START) pendingWake = null
                    }
                    cueRun = null
                    if (cue.type == CueSignal.Type.START) {
                        if (!stillRequested || !complete) {
                            fastVad?.cancel()
                            fastVad = null
                            keywordVad = null
                            endAfterStart = false
                        } else if (endAfterStart) {
                            endAfterStart = false
                            queueCue(CueSignal.Type.END)
                        }
                    }
                }
            }
        }
    }
    fun prewarmSpeech(sid:Int) { synthesizer.prewarm(sid) }
    fun snapshot(status: String = if (running.get()) "МИКРОФОН ВКЛЮЧЁН" else "Остановлено", detailed:Boolean=true): LabSnapshot {
        val aecState = try {
            aec?.let { "enabled=${it.enabled}; $aecInitial" } ?: aecInitial
        } catch (_: Exception) { aecInitial }
        val volume = if(detailed) "${manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/${manager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}" else "—"
        return LabSnapshot(running.get(), playing, status, aecState, captureRoute, playbackRoute, config,
            micDb, refDb, micPeak, clipped, captureSamples, playbackSamples, partialReads,
            partialWrites, underruns, captureBuffer, playbackBuffer, performanceMode, volume,
            window?.snapshot(), error, activeKind, sample?.snapshot(),
            speech = if(detailed) speech?.report() ?: "" else "", speechPending = playbackWanted.get() == PlaybackKind.TTS,
            vadState = vad?.getStateName() ?: "IDLE", vadReport = if(detailed) vad?.report() ?: "" else "",
            vadActive = vad?.isActive() == true, vadExportable = vad?.canExport() == true,
            wakeState = wake?.state() ?: "IDLE", wakeReport = if(detailed || wake?.state()=="DETECTED") wake?.report() ?: "" else "", wakeActive = wake?.active() == true, wakeProbe = wake?.probe == true,
            cueBusy = cueBusy(), cueReport = if(!detailed) "" else "CUE_START=$startCues; CUE_END=$endCues; CUE_PEAK_PERCENT=$cuePercent; " +
                "START_WRITE_MS=$startCueMs; END_WRITE_MS=$endCueMs; WORD_END_TO_START_WRITE_EST_MS=$wordEndToStartWrite; HANDOFF_MS=$handoffMs; START_POLICY=$startPolicy; CUE_ERROR=$cueError; BARGE_COUNT=$bargeCount; BARGE_STOP_TO_FLUSH_MS=$bargeFlushMs; BARGE_MODE=WAKE_WORD_ONLY; BARGE_KWS_HITS=$bargeWordHits; BARGE_REJECTED=$bargeRejected; BARGE_WORD_END_TO_HIT_EST_MS=$bargeWordToHit; BARGE_KWS_STATE=${bargeDetector?.state() ?: "OFF"}; PROMPT_NOISE_DB=$promptNoise; END_WORD=$endWordStatus; END_WORD_HITS=$endWordHits")
    }
    fun stop() {
        if (!released.compareAndSet(false, true)) return
        running.set(false)
        cancelAuto()
        wakeModels.close()
        requestPlayback(PlaybackKind.OFF)
        speech?.let { if (!it.ended) it.cancel() }
        synthesizer.close()
        // Unblock blocking native read/write before joining, then release.
        if (::record.isInitialized) runCatching { record.stop() }
        if (::track.isInitialized) {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
        recordThread?.interrupt()
        renderThread?.interrupt()
        recordThread?.let { runCatching { it.join(750) } }
        renderThread?.let { runCatching { it.join(750) } }
        runCatching { aec?.release() }
        aec = null
        if (::record.isInitialized) runCatching { record.release() }
        if (::track.isInitialized) runCatching { track.release() }
        if (selectedSpeaker) runCatching { manager.clearCommunicationDevice() }
        selectedSpeaker = false
        previousMode?.let { saved ->
            if (manager.mode == AudioManager.MODE_IN_COMMUNICATION) runCatching { manager.mode = saved }
        }
        previousMode = null
        playing = false
        activeKind = PlaybackKind.OFF
        sample = null
        refDb = -120.0
    }
    private fun describe(d: AudioDeviceInfo?): String {
        if (d == null) return "—"
        val type = when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "BUILTIN_MIC"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "EARPIECE"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT_SCO"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BT_A2DP"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
            else -> "type=${d.type}"
        }
        return "$type (id=${d.id})"
    }
}
