package com.honorassistant.audiolab

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

internal interface AsrBackend {
    val label: String
    fun prepare(): Long
    fun recognize(pcm: ShortArray): BridgeClient.Result
    fun close()
    fun failure(error: Throwable): String
}

internal class BridgeAsr(private val client: BridgeClient): AsrBackend {
    override val label = "TERMUX_BRIDGE"
    override fun prepare() = client.ping()
    override fun recognize(pcm: ShortArray) = client.recognize(pcm)
    override fun close() = client.close()
    override fun failure(error: Throwable) = bridgeFailureReport(error)
}

/** GigaAM-v4 CTC E2E, pinned Sherpa-compatible INT8 export. No sockets, files, or Termux. */
internal class EmbeddedAsr(private val assets: AssetManager): AsrBackend {
    override val label = "GIGAAM_V4_CTC_INT8_ANDROID"
    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private var recognizer: OfflineRecognizer? = null
    private var readyMs = -1L
    override fun prepare(): Long = synchronized(lock) {
        check(!closed.get())
        if (recognizer == null) {
            val started = SystemClock.elapsedRealtime()
            val next = OfflineRecognizer(assets, OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = RATE, featureDim = 64),
                modelConfig = OfflineModelConfig(
                    nemo = OfflineNemoEncDecCtcModelConfig(model = "gigaam/model.int8.onnx"),
                    tokens = "gigaam/tokens.txt", numThreads = 3, provider = "cpu"),
                decodingMethod = "greedy_search"))
            if (closed.get()) { next.release(); error("ASR closed") }
            recognizer = next
            readyMs = SystemClock.elapsedRealtime() - started
        }
        readyMs
    }
    override fun recognize(pcm: ShortArray): BridgeClient.Result = synchronized(lock) {
        require(pcm.size in 320..25*RATE)
        check(!closed.get())
        val rec = checkNotNull(recognizer)
        val t = SystemClock.elapsedRealtime()
        val wave = FloatArray(pcm.size) { pcm[it] / 32768f }
        val stream = rec.createStream()
        try {
            stream.acceptWaveform(wave, RATE)
            rec.decode(stream)
            check(!closed.get())
            BridgeClient.Result(rec.getResult(stream).text.trim().take(2000), readyMs, SystemClock.elapsedRealtime()-t)
        } finally {
            stream.release()
            wave.fill(0f)
        }
    }
    override fun close() {
        if (!closed.compareAndSet(false,true)) return
        // Native inference is not interruptible. Never block the service/main thread.
        Thread({ synchronized(lock) { recognizer?.release(); recognizer = null } }, "gigaam-release").start()
    }
    override fun failure(error: Throwable) = "NATIVE_ASR=" + error.javaClass.simpleName
}
