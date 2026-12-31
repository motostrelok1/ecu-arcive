package com.honorassistant.audiolab

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** One explicit diagnostic session. Full-vocabulary local decoder, exact configured phrase gate; no saved idle audio/text. */
internal class WakeDetector(private val context: Context, val name: String,
    val margin: Int, val eouMs: Int, val probe: Boolean = false, val fast: Boolean = true, private val pool: WakeModelPool, private val endWord:Boolean=false, private val bargeSession:Boolean=false) {
    companion object {
        val names = listOf("Алиса", "Хэй Атлас", "Хэй Орион", "Хэй Илон", "Хэй Мага", "Хэй Ёж")
        private const val LIMIT_MS = 60_000L
        private const val PROBE_LIMIT_MS = 10_000L
        private const val ASSET_DIR = "vosk-model"
        private val modelLock = Any()
    }
    private data class Packet(val data: ShortArray, val epoch: Long, val at: Long, val startSample: Long)
    data class Hit(val boundary: Long, val boundaryAt: Long, val fast: Boolean, val continuation: Boolean, val wordStart: Long)
    @Volatile private var hit: Hit? = null
    @Volatile private var wordEndToHit = -1L
    @Volatile private var earlyCount = 0
    @Volatile private var hitType = "—"
    private val queue = ArrayBlockingQueue<Packet>(if(endWord)100 else 25)
    @Volatile private var state = "LOADING"
    @Volatile private var epoch = 0L
    @Volatile private var readyAt = 0L
    @Volatile private var startedAt = SystemClock.elapsedRealtime()
    @Volatile private var initMs = 0L
    @Volatile private var frames = 0L
    @Volatile private var suppressed = 0L
    @Volatile private var drops = 0L
    @Volatile private var rejected = 0L
    @Volatile private var decodeMs = 0L
    @Volatile private var hitMs = 0L
    @Volatile private var confidence = 0.0
    @Volatile private var supported = "—"
    @Volatile private var aliases = "—"
    @Volatile private var error = "—"
    // Present only for an explicitly requested one-utterance pronunciation probe.
    @Volatile private var probeReport = ""
    @Volatile private var thread: Thread? = null
    @Volatile private var feedAt = -1L
    @Volatile private var progressAt = -1L
    @Volatile private var nice = 99
    @Volatile private var cpuMask="?"
    fun workerStopped() = thread?.isAlive != true
    fun stalled(now:Long) = state == "LISTENING" &&
        VoiceHealth.decodeStalled(now, feedAt, progressAt, queue.size)
    @Synchronized fun cancelIfStalled(now:Long):Boolean {
        // Recheck under the same lock as verified HIT publication. Never discard a confirmed hit.
        if(!stalled(now))return false
        cancel()
        return true
    }
    fun healthReport(now:Long):String {
        fun age(at:Long)=if(at<0)-1 else (now-at).coerceAtLeast(0L)
        return "KWS_WORKER_ALIVE=${!workerStopped()}; KWS_QUEUE=${queue.size}; KWS_DECODED_FRAMES=$frames; KWS_FEED_AGE_MS=${age(feedAt)}; KWS_PROGRESS_AGE_MS=${age(progressAt)}; KWS_NICE=$nice; KWS_CPU_MASK=$cpuMask; KWS_DROPPED=$drops; KWS_SUPPRESSED=$suppressed"
    }
    fun start() { thread = Thread(::run, "lab-wake").also { it.start() } }
    fun active(): Boolean = state in listOf("LOADING", "LISTENING", "PAUSED", "HIT_PENDING")
    fun state(): String = state
    @Synchronized fun feed(data: ShortArray, n: Int, blocked: Boolean, startSample: Long) {
        if (!active() || (state == "LOADING" && !endWord)) return
        if (blocked) {
            if(state=="LOADING"){queue.clear();epoch++;return}
            suppressed++
            if (state == "HIT_PENDING") {
                state = "CANCELLED"
                queue.clear()
            } else if (state != "PAUSED") {
                state = "PAUSED"
                epoch++
                queue.clear()
            }
            return
        }
        if (state == "HIT_PENDING") return
        if (state == "PAUSED") {
            state = "LISTENING"
            epoch++
        }
        feedAt = SystemClock.elapsedRealtime()
        if (!queue.offer(Packet(data.copyOf(n), epoch, feedAt, startSample))) {
            drops += queue.size.toLong() + 1
            queue.clear()
            epoch++
        }
    }
    @Synchronized fun consumeHit(): Hit? {
        if (probe || state != "HIT_PENDING") return null
        val result = hit ?: return null
        state = "DETECTED"
        hit = null
        queue.clear()
        return result
    }
    @Synchronized fun cancel() {
        if (active() || probe) state = "CANCELLED"
        probeReport = ""
        hit = null
        queue.clear()
        // Poll exits within 100 ms; don't interrupt native initialization or asset copy.
    }
    private fun modelDir(): File = synchronized(modelLock) {
        val dir = File(context.filesDir, "vosk-ru-0.22")
        val marker = File(dir, ".complete")
        if (!marker.isFile) {
            dir.deleteRecursively()
            dir.mkdirs()
            fun copyAsset(path: String, dest: File) {
                val children = context.assets.list(path) ?: error("Model assets missing")
                if (children.isNotEmpty()) {
                    dest.mkdirs()
                    for (child in children) {
                        check(active()) { "Cancelled" }
                        copyAsset("$path/$child", File(dest, child))
                    }
                } else context.assets.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
            }
            copyAsset(ASSET_DIR, dir)
            check(File(dir, "am/final.mdl").length() > 0)
            marker.writeText("vosk-model-small-ru-0.22")
        }
        dir
    }
    private val useMww=fast && !probe && !endWord && name=="Алиса" && ModelSpec.local(context).isFile()
    private fun microWake(){
        val spec=ModelSpec.load(context,true)
        var decoder=Detector(spec)
        try {
            supported=name; aliases="алиса"
            synchronized(this){
                if(state!="LOADING")return
                readyAt=SystemClock.elapsedRealtime()
                progressAt=readyAt;initMs=readyAt-startedAt;state="LISTENING"
            }
            var generation=-1L
            var expected=-1L
            var segment=0L
            while(active() && state!="HIT_PENDING"){
                val pkt=queue.poll(100,TimeUnit.MILLISECONDS)?:continue
                if(pkt.epoch!=epoch||state!="LISTENING")continue
                if(pkt.epoch!=generation||pkt.startSample!=expected){
                    if(generation>=0){decoder.close();decoder=Detector(spec)}
                    generation=pkt.epoch;segment=pkt.startSample
                }
                check(pkt.data.size==320)
                expected=pkt.startSample+320
                val before=SystemClock.elapsedRealtime()
                for(offset in intArrayOf(0,160)){
                    val end=pkt.startSample+offset+160
                    if(decoder.feed(pkt.data,offset,end/16)){
                        synchronized(this){
                            if(state=="LISTENING"&&epoch==pkt.epoch){
                                // MWW reports a detection, not timestamps. Recover 160 ms before it.
                                val boundary=maxOf(segment,end-2560L)
                                val now=SystemClock.elapsedRealtime()
                                hit=Hit(boundary,pkt.at-(expected-boundary)/16,true,false,maxOf(segment,boundary-9600L))
                                confidence=decoder.average
                                hitType="MWW_ESTIMATE_160MS";hitMs=now-pkt.at
                                state="HIT_PENDING"
                            }
                        }
                        break
                    }
                }
                frames++;progressAt=SystemClock.elapsedRealtime();decodeMs+=progressAt-before
            }
        }finally{decoder.close()}
    }
    private fun run() {
        nice=WorkerProfile.foregroundNice()
        cpuMask=WorkerProfile.cpuMask()
        try {
            if(useMww){microWake();return}
            val dictionary = context.assets.open("wake-words.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.map { it.split('\t', limit = 2) }.filter { it.size == 2 }.associate { it[0] to it[1] }
            }
            supported = names.filter { dictionary.containsKey(it) }.joinToString(", ")
            val phrases = (dictionary[name] ?: error("Выбранная фраза отсутствует в лексиконе модели"))
                .split("|").filter { it.isNotBlank() }.toTypedArray()
            check(phrases.isNotEmpty())
            aliases = phrases.joinToString("|")
            if (!active()) return
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            val model = pool.acquire(modelDir().absolutePath)
            try {
                if (!active()) return
                // Full language graph, not a grammar forcing the wake phrase.
                fun newRecognizer() = Recognizer(model, 16000f).apply { setWords(true) }
                var rec = newRecognizer()
                try {
                    synchronized(this) {
                        if (state != "LOADING") return
                        readyAt = SystemClock.elapsedRealtime()
                        initMs = readyAt - startedAt
                        progressAt = readyAt
                        state = "LISTENING"
                    }
                    var currentEpoch = -1L
                    var segmentStart = -1L
                    var fed = 0L
                    var lastPartial = 0L
                    var partialStable = 0
                    fun resetDecoder() {
                        rec.close()
                        rec = newRecognizer()
                        segmentStart = -1L
                        fed = 0L
                        lastPartial = 0L
                        partialStable = 0
                    }
                    while (active() && state != "HIT_PENDING") {
                        if (SystemClock.elapsedRealtime() - readyAt >= (if (probe) PROBE_LIMIT_MS else LIMIT_MS)) {
                            synchronized(this) {
                                if (active() && state != "HIT_PENDING") state = "TIMEOUT"
                                queue.clear()
                            }
                            break
                        }
                        val packet = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                        if (packet.epoch != epoch || state != "LISTENING") continue
                        if (packet.epoch != currentEpoch ||
                            (segmentStart >= 0L && packet.startSample != segmentStart + fed)) {
                            if (currentEpoch != -1L) resetDecoder()
                            currentEpoch = packet.epoch
                        }
                        if (segmentStart < 0L) segmentStart = packet.startSample
                        val t = SystemClock.elapsedRealtime()
                        val finalized = rec.acceptWaveForm(packet.data, packet.data.size)
                        progressAt = SystemClock.elapsedRealtime()
                        fed += packet.data.size
                        frames++
                        // Partial is only a local hint. Never activate before checking the final words and confidence.
                        var forceFinal = false
                        if (!finalized && fast && !probe && fed - lastPartial >= 1280L) {
                            lastPartial = fed
                            val partial = JSONObject(rec.partialResult).optString("partial")
                            partialStable = if (if(endWord) EndWordGate.partialCandidate(partial) else WakeWordGate.partialPrefix(phrases, partial)) partialStable + 1 else 0
                            if (partialStable >= (if(endWord && EndWordGate.partialSuffix(partial)) 2 else 3)) { forceFinal = true; earlyCount++ }
                        }
                        if (!finalized && !forceFinal) {
                            decodeMs += SystemClock.elapsedRealtime() - t
                            continue
                        }
                        val result = JSONObject(if (forceFinal) rec.finalResult else rec.result)
                        progressAt = SystemClock.elapsedRealtime()
                        decodeMs += SystemClock.elapsedRealtime() - t
                        val items = result.optJSONArray("result")
                        val count = items?.length() ?: 0
                        val words = Array(count) { items!!.getJSONObject(it).optString("word") }
                        val conf = DoubleArray(count) { items!!.getJSONObject(it).optDouble("conf", Double.NaN) }
                        val text = result.optString("text")
                        val prefix = if (fast && !probe) WakeWordGate.prefixLength(phrases, text, words, conf) else 0
                        val starts = DoubleArray(count) { items!!.getJSONObject(it).optDouble("start", Double.NaN) }
                        val ends = DoubleArray(count) { items!!.getJSONObject(it).optDouble("end", Double.NaN) }
                        val marker = if(endWord) EndWordGate.index(text,words,conf,starts,ends) else -1
                        val decision = if(endWord) {
                            if(marker>=0) WakeWordGate.Decision.HIT else WakeWordGate.Decision.REJECT
                        } else if (fast && !probe && prefix > 0) WakeWordGate.Decision.HIT
                            else WakeWordGate.decide(probe, phrases, text, words, conf)
                        synchronized(this) {
                            if (packet.epoch == epoch && state == "LISTENING") {
                                when (decision) {
                                    WakeWordGate.Decision.HIT -> {
                                        // New recognizer per contiguous segment: word times relative to first fed sample.
                                        val nameWords = if (marker>=0) marker+1 else if (prefix > 0) prefix else count
                                        val firstWord = if(marker>=0) marker else 0
                                        val endSec = ends.getOrElse(nameWords-1){Double.NaN}
                                        val startSec=starts.getOrElse(firstWord){Double.NaN}
                                        val wordStart=if(startSec.isFinite() && startSec>=0) segmentStart+(startSec*16000).toLong() else -1L
                                        val boundary = if (endSec.isFinite() && endSec >= 0) segmentStart + (endSec * 16000).toLong() else -1L
                                        val valid = boundary in segmentStart..(segmentStart + fed)
                                        // Fast hand-off must have a trustworthy in-range boundary; do not export unknown pre-wake audio.
                                        if (fast && !valid) {
                                            error = "Нет границы слова"
                                            state = "ERROR"
                                        } else {
                                            val now = SystemClock.elapsedRealtime()
                                            val boundaryAt = if (valid) packet.at - (segmentStart + fed - boundary) * 1000L / 16000L else -1L
                                            wordEndToHit = if (valid) (now - boundaryAt).coerceAtLeast(0) else -1L
                                            confidence = if(marker>=0) conf[marker] else conf.take(nameWords).minOrNull() ?: 0.0
                                            hitMs = now - packet.at
                                            hitType = if (forceFinal) "EARLY_FINAL" else "ENDPOINT_FINAL"
                                            hit = Hit(boundary, boundaryAt, fast, !endWord && prefix > 0 && count > prefix, wordStart)
                                            state = "HIT_PENDING"
                                        }
                                        queue.clear()
                                    }
                                    WakeWordGate.Decision.REJECT -> rejected++
                                    WakeWordGate.Decision.PROBE_RESULT -> {
                                        // Limit display to first explicit sample; no persistence and never create a HIT.
                                        val safe = text.replace(Regex("[\\r\\n]"), " ").take(160)
                                        val timing = (0 until minOf(count, 8)).joinToString(" | ") { i ->
                                            val item = items!!.getJSONObject(i)
                                            val start = item.optDouble("start", Double.NaN)
                                            val end = item.optDouble("end", Double.NaN)
                                            "${words[i].take(32)}: conf=${"%.2f".format(Locale.US, conf[i])}, " +
                                                "${"%.2f".format(Locale.US, start)}–${"%.2f".format(Locale.US, end)}s"
                                        }
                                        val gap = if (count == 2) {
                                            val delta = items!!.getJSONObject(1).optDouble("start", Double.NaN) -
                                                items!!.getJSONObject(0).optDouble("end", Double.NaN)
                                            if (delta.isFinite()) (delta * 1000).toLong().toString() else "—"
                                        } else "—"
                                        val exact = WakeWordGate.acceptsAny(phrases, text, words, conf)
                                        probeReport = "PROBE_TEXT=$safe\nPROBE_WORDS=$timing\nPROBE_GAP_MS=$gap; EXACT_GATE=$exact"
                                        state = "PROBE_DONE"
                                        queue.clear()
                                    }
                                    WakeWordGate.Decision.IGNORE -> Unit
                                }
                                if (forceFinal && state == "LISTENING" && !endWord && !bargeSession) {
                                    // A rejected forced hypothesis cannot start midway through the same utterance.
                                    state = "EARLY_REJECTED"
                                    queue.clear()
                                }
                            }
                        }
                        if (state == "LISTENING") resetDecoder()
                    }
                } finally { rec.close() }
            } finally { pool.release() }
        } catch (e: Exception) {
            synchronized(this) {
                if (active() && state != "HIT_PENDING") {
                    error = if (supported != "—" && name !in supported.split(", ")) 
                        "Фраза отсутствует в лексиконе" else e.javaClass.simpleName
                    state = "ERROR"
                }
            }
        } catch (e: LinkageError) {
            synchronized(this) {
                if (active()) { state = "ERROR"; error = e.javaClass.simpleName }
            }
        } finally { queue.clear() }
    }
    fun report(): String = "KWS=$state; NAME=$name; MODE=${if(useMww) "MICRO_WAKE_WORD" else "FULL_VOCAB"}; PROFILE=${if (fast && !probe) "FAST_PREFIX" else "BASELINE_EXACT"}; SESSION=${if (probe) "PROBE" else if(endWord) "END_WORD" else if(bargeSession) "BARGE_WAKE" else "WAKE"}; SUPPORTED=$supported; ALIASES=$aliases\n" +
        "INIT_MS=$initMs; FRAMES=$frames; SUPPRESSED=$suppressed; DROPPED=$drops; REJECTED=$rejected\n" +
        "DECODE_MS=$decodeMs; LAST_FRAME_TO_HIT_MS=$hitMs; WORD_END_TO_HIT_EST_MS=$wordEndToHit; HIT_TYPE=$hitType; EARLY_FINAL_ATTEMPTS=$earlyCount; CONF=${"%.2f".format(Locale.US, confidence)}; ERROR=$error" +
        if (probe && probeReport.isNotBlank()) "\n$probeReport" else ""
}

/** Cache Vosk acoustic model for the microphone service lifetime. Each session
 * creates a fresh recognizer; close is deferred until the last lease exits. */
internal class WakeModelPool {
    private var model: Model? = null
    private var users=0
    private var closing=false
    @Synchronized fun acquire(path:String):Model {
        check(!closing)
        val value=model ?: Model(path).also { model=it }
        users++
        return value
    }
    @Synchronized fun release() {
        check(users>0);users--
        if(closing && users==0){model?.close();model=null}
    }
    fun close() {
        Thread({ synchronized(this) { closing=true;if(users==0){model?.close();model=null} } },"vosk-release").start()
    }
}
