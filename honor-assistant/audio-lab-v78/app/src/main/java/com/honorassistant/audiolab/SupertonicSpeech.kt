package com.honorassistant.audiolab

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class SpeechRun(val sid: Int, val speed: Float, phrases: List<String>, startPhrase: Int = 0, val leadingPhrases:Int=0,
    val notice:WaitNotice?=null, deferred:Boolean=false) {
    @Volatile private var start = System.nanoTime()
    @Volatile var phrases=phrases
        private set
    @Volatile var startPhrase=startPhrase
        private set
    @Volatile var planInstalled=!deferred
        private set
    val noticeFirstWrite=AtomicLong(-1)
    var noticeSamples=0
        private set
    fun installPlan(plan:List<String>,resume:Int) {
        check(!planInstalled && !cancelled.get() && plan.isNotEmpty())
        phrases=plan;startPhrase=resume;confirmedPhrases=resume
        start=System.nanoTime();planInstalled=true
    }
    val cancelled = AtomicBoolean(false)
    val queue = ArrayBlockingQueue<ShortArray>(2)
    val firstCallback = AtomicLong(-1)
    val firstReady = AtomicLong(-1)
    val firstWrite = AtomicLong(-1)
    val stopRequest = AtomicLong(-1)
    val flushed = AtomicLong(-1)
    @Volatile var workerStartMs = -1L
    @Volatile var workerNice = 99
    @Volatile var workerCpuMask = "?"
    @Volatile var firstGenWallMs = -1L
    @Volatile var firstGenThreadCpuMs = -1L
    @Volatile var firstGenProcessCpuMs = -1L
    @Volatile var loadMs = -1L
    @Volatile var modelCached = false
    @Volatile var modelRate = 0
    @Volatile var modelSpeakers = 0
    @Volatile var audioRate = 0
    @Volatile var synthMs = 0L
    @Volatile var readyCached=false
    @Volatile var generatedSamples = 0L
    @Volatile var generated = 0
    @Volatile var done = false
    @Volatile var ended = false
    @Volatile var error: String? = null
    @Volatile var gapSamples = 0L
    @Volatile var overlapping = 0
    @Volatile var playingAudio = false
    // Render-thread owned.
    private var chunk: ShortArray? = null
    private var cursor = 0
    var drain = 0
    // Render-thread only. Track accepted frames include silence gaps.
    private var sentFrames=0L
    private var headBase=0L
    private val phraseEnds=java.util.ArrayDeque<Long>()
    private var confirmedLeading=0
    @Volatile var confirmedPhrases=startPhrase
        private set
    fun beginTrack(head:Int){headBase=head.toLong() and 0xffffffffL}
    fun written(n:Int,head:Int){
        sentFrames+=n
        val played=((head.toLong() and 0xffffffffL)-headBase) and 0xffffffffL
        if(played>sentFrames)return
        // Conservative 80 ms extra overlap: AudioTrack position is not acoustic proof.
        while(phraseEnds.isNotEmpty() && played >= phraseEnds.peekFirst() + 1280L){
            phraseEnds.removeFirst();if(confirmedLeading<leadingPhrases)confirmedLeading++ else confirmedPhrases++
        }
    }
    fun now() = (System.nanoTime() - start) / 1_000_000
    fun cancel() {
        stopRequest.compareAndSet(-1, now())
        cancelled.set(true)
        queue.clear()
    }
    private fun answerReady() = firstReady.get()>=0 || queue.isNotEmpty()
    fun hasAudio() = queue.isNotEmpty() || notice?.let { it.available(System.nanoTime(),answerReady(),cancelled.get() || (done && !it.inProgress())) }==true
    /** Returns number of real PCM samples. Pad only while waiting or draining. */
    fun fill(out: ShortArray): Int {
        out.fill(0)
        noticeSamples=notice?.let { it.fill(out,System.nanoTime(),answerReady(),cancelled.get() || (done && !it.inProgress())) }?:0
        var written = noticeSamples
        while (written < out.size && !cancelled.get()) {
            if (chunk == null) { chunk = queue.poll(); cursor = 0 }
            val c = chunk ?: break
            val n = minOf(out.size - written, c.size - cursor)
            c.copyInto(out, written, cursor, cursor + n)
            written += n; cursor += n
            if (cursor == c.size) { chunk = null; phraseEnds.addLast(sentFrames+written) }
        }
        return written-noticeSamples
    }
    fun exhausted() = done && queue.isEmpty() && chunk == null && notice?.inProgress()!=true
    fun report(): String {
        fun ms(v: Long) = if (v < 0) "—" else "$v ms"
        val duration = generatedSamples.toDouble()/RATE
        val rtf = if (duration > 0) String.format(Locale.US, "%.3f", synthMs/1000.0/duration) else "—"
        return listOf(
            "ENGINE=${if(sid>=10) "Silero/RuVoice" else "Supertonic"}; VOICE=${if(sid>=10) SileroSpeech.names[sid-10] else sid.toString()}; SID=$sid; speed=$speed; phrases=$generated/${phrases.size}; RESUME_FROM=$startPhrase; CONFIRMED_PHRASES=$confirmedPhrases; ACK_LEADING=$leadingPhrases",
            "TTS: " + (error?.let { "ошибка: $it" } ?: if (cancelled.get()) "отменено" else if (ended) "завершено" else if (done) "воспроизведение" else "синтез/подготовка"),
            "MODEL_INIT=${ms(loadMs)}; MODEL_CACHED=$modelCached; CALLBACK_FIRST=${ms(firstCallback.get())}",
            "MODEL_RATE=$modelRate; MODEL_SPEAKERS=$modelSpeakers; AUDIO_RATE=$audioRate; TRACK_RATE=$RATE",
            "READY_CACHE_HIT=$readyCached; PCM_FIRST=${ms(firstReady.get())}; TRACK_FIRST_WRITE=${ms(firstWrite.get())}",
            "TTS_WORKER_START_MS=$workerStartMs; TTS_NICE=$workerNice; TTS_CPU_MASK=$workerCpuMask; FIRST_GEN_WALL_MS=$firstGenWallMs; FIRST_GEN_THREAD_CPU_MS=$firstGenThreadCpuMs; FIRST_GEN_PROCESS_CPU_MS=$firstGenProcessCpuMs",
            "SYNTH_MS=$synthMs; AUDIO_S=${String.format(Locale.US, "%.2f", duration)}; RTF=$rtf",
            "OVERLAP_PHRASES=$overlapping; GAP_MS=${gapSamples*1000/RATE}",
            "STOP_TO_FLUSH=${if (stopRequest.get() >= 0 && flushed.get() >= 0) ms(flushed.get()-stopRequest.get()) else "—"}"
        ).joinToString("\n")
    }
}

/** Native model calls (including release) are serialized, never on capture/render/main. */
internal class SupertonicSpeech(context: android.content.Context) {
    private val assets=context.assets
    private val readyCache=ReadyCache(java.io.File(context.cacheDir,"ready"))
    @Volatile private var warming:SpeechRun?=null
    fun stopWarm(){ warming?.cancelled?.set(true); warming=null }
    fun warmReplies(sid:Int,speed:Float){
        stopWarm()
        if(sid !in 10..14)return
        val job=SpeechRun(sid,speed,emptyList())
        warming=job
        // Queue just one phrase at a time so a user request can take priority.
        fun enqueue(i:Int){
            if(i>=ReadyReplies.ALL.size || job.cancelled.get())return
            worker.execute {
                if(job.cancelled.get())return@execute
                val phrase=ReadyReplies.ALL[i]
                try {
                    if(readyCache.get(sid,speed,phrase)==null){
                        val t=silero.select(job)
                        if(job.cancelled.get())return@execute
                        val pcm=silero.generate(t,job,phrase)
                        if(!job.cancelled.get())readyCache.put(sid,speed,phrase,pcm)
                    }
                    enqueue(i+1)
                }catch(_:Exception){ /* normal playback will retry */ }
            }
        }
        enqueue(0)
    }
    private val silero=SileroSpeech(context)
    companion object {
        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "supertonic-worker").apply { isDaemon = true } }
    }
    private var model: OfflineTts? = null
    fun prewarm(sid:Int) {
        worker.execute {
            WorkerProfile.foregroundNice()
            // Failure is retried/reported by the normal speech path.
            try { if(sid>=10) silero.ready() else if(model==null) model=open() } catch (_: Exception) {} catch (_: LinkageError) {}
        }
    }
    fun launch(run: SpeechRun, signalRender:()->Unit) {
        worker.execute {
            try {
                if (run.cancelled.get()) return@execute
                check(run.planInstalled)
                run.workerStartMs=run.now()
                run.workerNice=WorkerProfile.foregroundNice()
                run.workerCpuMask=WorkerProfile.cpuMask()
                if(run.sid>=10){
                    val engine by lazy { silero.select(run) }
                    for(phrase in run.phrases){
                        if(run.cancelled.get()) break
                        val started=System.nanoTime()
                        val cached=readyCache.get(run.sid,run.speed,phrase)
                        val pcm=if(cached!=null){
                            run.readyCached=true
                            run.audioRate=RATE
                            cached
                        }else silero.generate(engine,run,phrase).also {
                            readyCache.put(run.sid,run.speed,phrase,it)
                        }
                        if(run.cancelled.get()) break
                        val duration=(System.nanoTime()-started)/1_000_000
                        if(run.generated==0)run.firstGenWallMs=duration
                        else if(run.playingAudio)run.overlapping++
                        check(pcm.isNotEmpty() && pcm.size<=30*RATE)
                        run.synthMs+=duration
                        run.generatedSamples+=pcm.size
                        run.generated++
                        run.firstReady.compareAndSet(-1L,run.now())
                        while(!run.cancelled.get()&&!run.queue.offer(pcm,30,TimeUnit.MILLISECONDS)) {}
                        signalRender()
                    }
                    return@execute
                }
                val loadStart = System.nanoTime()
                run.modelCached = model != null
                val tts = model ?: open().also { model = it }
                run.loadMs = (System.nanoTime()-loadStart)/1_000_000
                run.modelSpeakers = tts.numSpeakers()
                run.modelRate = tts.sampleRate()
                check(run.sid in 0 until run.modelSpeakers) { "SID ${run.sid} недоступен; MODEL_SPEAKERS=${run.modelSpeakers}; MODEL_RATE=${run.modelRate}" }
                check(run.modelRate in 8000..96000) { "Неподдерживаемая частота: MODEL_RATE=${run.modelRate}; MODEL_SPEAKERS=${run.modelSpeakers}" }
                for (phrase in run.phrases) {
                    if (run.cancelled.get()) break
                    val hadPrevious = run.generated > 0
                    val started = System.nanoTime()
                    val threadCpu=android.os.Debug.threadCpuTimeNanos()
                    val processCpu=android.os.Process.getElapsedCpuTime()
                    val audio = tts.generateWithConfigAndCallback(phrase,
                        GenerationConfig(sid = run.sid, speed = run.speed, numSteps = 8, extra = mapOf("lang" to "ru"))) { pcm ->
                        if (pcm.isNotEmpty()) run.firstCallback.compareAndSet(-1L, run.now())
                        if (run.cancelled.get()) 0 else 1
                    }
                    if(!hadPrevious){
                        run.firstGenWallMs=(System.nanoTime()-started)/1_000_000
                        run.firstGenThreadCpuMs=(android.os.Debug.threadCpuTimeNanos()-threadCpu)/1_000_000
                        run.firstGenProcessCpuMs=android.os.Process.getElapsedCpuTime()-processCpu
                    }
                    if (run.cancelled.get()) break
                    if (hadPrevious && run.playingAudio) run.overlapping++
                    run.audioRate = audio.sampleRate
                    check(audio.sampleRate in 8000..96000) { "Неподдерживаемая AUDIO_RATE=${audio.sampleRate}; MODEL_RATE=${run.modelRate}" }
                    check(audio.samples.isNotEmpty()) { "TTS вернул пустое аудио; SID=${run.sid}; AUDIO_RATE=${run.audioRate}" }
                    val pcm = speechPcm(audio.samples, audio.sampleRate)
                    check(pcm.isNotEmpty() && pcm.size <= 30*RATE) { "Unexpected phrase duration" }
                    run.synthMs += (System.nanoTime()-started)/1_000_000
                    run.generatedSamples += pcm.size
                    run.generated++
                    run.firstReady.compareAndSet(-1L, run.now())
                    while (!run.cancelled.get() && !run.queue.offer(pcm, 100, TimeUnit.MILLISECONDS)) { /* bounded prefetch */ }
                    signalRender()
                }
            } catch (e: Exception) {
                if(!run.cancelled.get()) { run.error = e.message ?: e.javaClass.simpleName; if(run.sid>=10) silero.close() }
            } catch (e: LinkageError) {
                run.error = e.message ?: e.javaClass.simpleName
            } finally {
                run.done = true
                if (run.cancelled.get()) run.queue.clear()
                signalRender()
            }
        }
    }
    fun close() { stopWarm();worker.execute { silero.close(); model?.release(); model = null } }
    private fun open(): OfflineTts {
        val dir = "model"
        return OfflineTts(assets, OfflineTtsConfig(model = OfflineTtsModelConfig(
            supertonic = OfflineTtsSupertonicModelConfig(
                durationPredictor = "$dir/duration_predictor.int8.onnx",
                textEncoder = "$dir/text_encoder.int8.onnx",
                vectorEstimator = "$dir/vector_estimator.int8.onnx",
                vocoder = "$dir/vocoder.int8.onnx",
                ttsJson = "$dir/tts.json", unicodeIndexer = "$dir/unicode_indexer.bin",
                voiceStyle = "$dir/voice.bin"),
            numThreads = 2, debug = false, provider = "cpu"), maxNumSentences = 1))
    }
}
