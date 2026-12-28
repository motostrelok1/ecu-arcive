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
    val wakeActive: Boolean = false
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
    private val manager = context.getSystemService(AudioManager::class.java)
    private val synthesizer = SupertonicSpeech(context.assets)
    @Volatile private var speech: SpeechRun? = null
    private lateinit var record: AudioRecord
    private lateinit var track: AudioTrack
    private var aec: AcousticEchoCanceler? = null
    private var recordThread: Thread? = null
    private var renderThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val playbackWanted = AtomicReference(PlaybackKind.OFF)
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
        vad?.isActive() == true
    @Synchronized fun armWake(name: String, margin: Int, eouMs: Int): Boolean {
        if (!running.get() || busy() || wake?.active() == true || name !in WakeDetector.names ||
            margin !in listOf(6, 10, 14) || eouMs !in listOf(500, 800, 1200, 2000)) return false
        // Prior manual test audio cannot be exported as a pre-activation command.
        vad?.cancel()
        vad = null
        sample = null
        window = null
        wake = WakeDetector(appContext, name, margin, eouMs).also { it.start() }
        return true
    }
    @Synchronized fun cancelWake() { wake?.cancel() }
    @Synchronized private fun wakeFrame(data: ShortArray, n: Int) {
        val now = android.os.SystemClock.elapsedRealtime()
        val playback = playbackWanted.get() != PlaybackKind.OFF || activeKind != PlaybackKind.OFF || playing
        if (playback) lastPlaybackAt = now
        val detector = wake ?: return
        if (!detector.active() || !running.get()) return
        val blocked = playback || (lastPlaybackAt != 0L && now - lastPlaybackAt < 300L)
        detector.feed(data, n, blocked)
        if (!blocked && detector.consumeHit()) {
            // This frame is not passed to VAD: its ring begins strictly AFTER confirmation.
            armVad(detector.margin, detector.eouMs)
        }
    }
    @Synchronized fun armVad(margin: Int, eouMs: Int): Boolean {
        if (!running.get() || busy() || wake?.active() == true || margin !in listOf(6, 10, 14) || eouMs !in listOf(500, 800, 1200, 2000) ||
            playbackWanted.get() != activeKind) return false
        vad?.cancel()
        vadKind = activeKind
        vadVolume = "${manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/${manager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}"
        vad = VadSession(margin, eouMs)
        return true
    }
    @Synchronized fun cancelVad() { vad?.cancel() }
    @Synchronized fun completedVad(): Pair<SampleInfo, ShortArray>? {
        if (wake?.active() == true) return null
        val data = vad?.completed() ?: return null
        return SampleInfo(data.size, data.size, levels(data, data.size).db, vadKind, vadVolume) to data
    }
    @Synchronized fun setPlayback(kind: PlaybackKind) {
        if (running.get() && !busy() && playbackWanted.get() != PlaybackKind.TTS) playbackWanted.set(kind)
    }
    @Synchronized fun speak(text: String, sid: Int, speed: Float) {
        if (!running.get() || busy() || playbackWanted.get() != PlaybackKind.OFF ||
            speech?.let { it.cancelled.get() && !it.ended } == true || activeKind != PlaybackKind.OFF || sid !in 0..9 || speed !in .7f..1.5f) return
        val phrases = speechPhrases(text.take(1000))
        if (phrases.isEmpty()) return
        val run = SpeechRun(sid, speed, phrases)
        speech = run
        playbackWanted.set(PlaybackKind.TTS)
        synthesizer.launch(run)
    }
    @Synchronized fun stopSpeech() {
        if (playbackWanted.get() != PlaybackKind.TTS) return
        speech?.cancel()
        if (vad?.isActive() == true) cancelVad()
        if (sample?.snapshot()?.finished == false) sample = null
        if (window?.snapshot()?.finished == false) window = null
        playbackWanted.set(PlaybackKind.OFF)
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
            playbackWanted.set(PlaybackKind.OFF)
            onFault(message)
        }
    }
    private fun captureLoop() {
        val data = ShortArray(FRAME)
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
                captureRoute = describe(record.routedDevice)
                window?.add(data, n)
                sample?.add(data, n)
                vad?.add(data, n)
                wakeFrame(data, n)
            }
        } catch (e: Exception) { fault("Capture: ${e.message}") }
    }
    private fun renderLoop() {
        var signal = TestSignal()
        var voice = FixturePlayer(voiceFixture)
        val data = ShortArray(FRAME)
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            while (running.get()) {
                val requested = playbackWanted.get()
                val run = speech
                if (requested == PlaybackKind.OFF) {
                    val hadTrack = playing
                    if (playing) {
                        track.pause()
                        track.flush()
                        playing = false
                        activeKind = PlaybackKind.OFF
                        refDb = -120.0
                    }
                    if (run?.cancelled?.get() == true) {
                        run.playingAudio = false
                        if (hadTrack) run.flushed.compareAndSet(-1L, run.now())
                        run.ended = true
                    }
                    Thread.sleep(15)
                    continue
                }
                if (requested == PlaybackKind.TTS && !playing && run != null && !run.hasAudio()) {
                    if (run.done) { run.ended = true; playbackWanted.compareAndSet(requested, PlaybackKind.OFF) }
                    Thread.sleep(10)
                    continue
                }
                if (!playing) {
                    signal = TestSignal()
                    voice = FixturePlayer(voiceFixture)
                    track.play()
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
                        if (run.exhausted()) run.drain += data.size - real
                        else if (real < data.size) run.gapSamples += data.size - real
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
                    offset += n
                    playbackSamples += n
                    if (requested == PlaybackKind.TTS && run != null && real > 0)
                        run.firstWrite.compareAndSet(-1L, run.now())
                }
                refDb = if (offset > 0) levels(data, offset).db else -120.0
                underruns = track.underrunCount
                playbackRoute = describe(track.routedDevice)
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
    fun snapshot(status: String = if (running.get()) "МИКРОФОН ВКЛЮЧЁН" else "Остановлено"): LabSnapshot {
        val aecState = try {
            aec?.let { "enabled=${it.enabled}; $aecInitial" } ?: aecInitial
        } catch (_: Exception) { aecInitial }
        val volume = "${manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/${manager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}"
        return LabSnapshot(running.get(), playing, status, aecState, captureRoute, playbackRoute, config,
            micDb, refDb, micPeak, clipped, captureSamples, playbackSamples, partialReads,
            partialWrites, underruns, captureBuffer, playbackBuffer, performanceMode, volume,
            window?.snapshot(), error, activeKind, sample?.snapshot(),
            speech = speech?.report() ?: "", speechPending = playbackWanted.get() == PlaybackKind.TTS,
            vadState = vad?.getStateName() ?: "IDLE", vadReport = vad?.report() ?: "",
            vadActive = vad?.isActive() == true, vadExportable = vad?.canExport() == true,
            wakeState = wake?.state() ?: "IDLE", wakeReport = wake?.report() ?: "", wakeActive = wake?.active() == true)
    }
    fun stop() {
        if (!released.compareAndSet(false, true)) return
        running.set(false)
        cancelWake()
        cancelVad()
        playbackWanted.set(PlaybackKind.OFF)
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
