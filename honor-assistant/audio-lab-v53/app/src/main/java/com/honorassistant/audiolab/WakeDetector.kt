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
    val margin: Int, val eouMs: Int, val probe: Boolean = false) {
    companion object {
        val names = listOf("Хэй Атлас", "Хэй Орион", "Хэй Илон", "Хэй Мага", "Хэй Ёж", "Алиса")
        private const val LIMIT_MS = 60_000L
        private const val PROBE_LIMIT_MS = 10_000L
        private const val ASSET_DIR = "vosk-model"
        private val modelLock = Any()
    }
    private data class Packet(val data: ShortArray, val epoch: Long, val at: Long)
    private val queue = ArrayBlockingQueue<Packet>(25)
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
    private var thread: Thread? = null
    fun start() { thread = Thread(::run, "lab-wake").also { it.start() } }
    fun active(): Boolean = state in listOf("LOADING", "LISTENING", "PAUSED", "HIT_PENDING")
    fun state(): String = state
    @Synchronized fun feed(data: ShortArray, n: Int, blocked: Boolean) {
        if (!active() || state == "LOADING") return
        if (blocked) {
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
        if (!queue.offer(Packet(data.copyOf(n), epoch, SystemClock.elapsedRealtime()))) {
            drops += queue.size.toLong() + 1
            queue.clear()
            epoch++
        }
    }
    @Synchronized fun consumeHit(): Boolean {
        if (probe || state != "HIT_PENDING") return false
        state = "DETECTED"
        queue.clear()
        return true
    }
    @Synchronized fun cancel() {
        if (active() || probe) state = "CANCELLED"
        probeReport = ""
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
    private fun run() {
        try {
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
            Model(modelDir().absolutePath).use { model ->
                if (!active()) return
                // Full language graph, not a grammar forcing the wake phrase.
                Recognizer(model, 16000f).use { rec ->
                    rec.setWords(true)
                    synchronized(this) {
                        if (state != "LOADING") return
                        readyAt = SystemClock.elapsedRealtime()
                        initMs = readyAt - startedAt
                        state = "LISTENING"
                    }
                    var currentEpoch = -1L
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
                        if (packet.epoch != currentEpoch) {
                            rec.reset()
                            currentEpoch = packet.epoch
                        }
                        val t = SystemClock.elapsedRealtime()
                        val finalized = rec.acceptWaveForm(packet.data, packet.data.size)
                        frames++
                        decodeMs += SystemClock.elapsedRealtime() - t
                        if (!finalized) continue
                        // Ordinary KWS never retains/logs recognized text. The explicit probe returns one final result in RAM.
                        val result = JSONObject(rec.result)
                        val items = result.optJSONArray("result")
                        val count = items?.length() ?: 0
                        val words = Array(count) { items!!.getJSONObject(it).optString("word") }
                        val conf = DoubleArray(count) { items!!.getJSONObject(it).optDouble("conf", Double.NaN) }
                        val text = result.optString("text")
                        val decision = WakeWordGate.decide(probe, phrases, text, words, conf)
                        synchronized(this) {
                            if (packet.epoch == epoch && state == "LISTENING") {
                                when (decision) {
                                    WakeWordGate.Decision.HIT -> {
                                        confidence = conf.minOrNull() ?: 0.0
                                        hitMs = SystemClock.elapsedRealtime() - packet.at
                                        state = "HIT_PENDING"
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
                            }
                        }
                    }
                }
            }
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
    fun report(): String = "KWS=$state; NAME=$name; MODE=FULL_VOCAB; SESSION=${if (probe) "PROBE" else "WAKE"}; SUPPORTED=$supported; ALIASES=$aliases\n" +
        "INIT_MS=$initMs; FRAMES=$frames; SUPPRESSED=$suppressed; DROPPED=$drops; REJECTED=$rejected\n" +
        "DECODE_MS=$decodeMs; LAST_FRAME_TO_HIT_MS=$hitMs; CONF=${"%.2f".format(Locale.US, confidence)}; ERROR=$error" +
        if (probe && probeReport.isNotBlank()) "\n$probeReport" else ""
}
