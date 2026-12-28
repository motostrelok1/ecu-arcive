package com.honorassistant.audiolab

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

internal const val RATE = 16000
internal const val FRAME = 320 // 20 ms

internal fun dbfs(sumSquares: Double, count: Long): Double {
    if (count <= 0L || sumSquares <= 0.0) return -120.0
    return (20.0 * log10(sqrt(sumSquares / count) / 32768.0)).coerceIn(-120.0, 0.0)
}

internal data class Levels(val db: Double, val peak: Int, val clipped: Int, val sumSquares: Double)
internal fun levels(pcm: ShortArray, n: Int): Levels {
    var sum = 0.0
    var peak = 0
    var clipped = 0
    for (i in 0 until n) {
        val v = pcm[i].toInt()
        val a = abs(v)
        if (a > peak) peak = a
        if (a >= 32760) clipped++
        sum += v.toDouble() * v
    }
    return Levels(dbfs(sum, n.toLong()), peak, clipped, sum)
}

/** Deterministic, non-musical, amplitude-modulated filtered noise; not speech.
 *  Max digital amplitude is 12%, independent from system playback volume. */
internal class TestSignal {
    private val rng = Random(7331)
    private var slow = 0.0
    private var fast = 0.0
    private var position = 0L
    fun fill(out: ShortArray) {
        for (i in out.indices) {
            val n = rng.nextDouble(-1.0, 1.0)
            slow += .035 * (n - slow)
            fast += .55 * (n - fast)
            val t = position.toDouble() / RATE
            val envelope = (.60 + .23 * sin(2 * Math.PI * 2.4 * t) +
                .12 * sin(2 * Math.PI * 4.1 * t)).coerceIn(.1, .95)
            val ramp = (position / 320.0).coerceAtMost(1.0)
            val sample = ((fast - slow) * envelope * ramp * .12).coerceIn(-.12, .12)
            out[i] = (sample * 32767).toInt().toShort()
            position++
        }
    }
}

internal data class Measurement(val collected: Long, val target: Long, val db: Double) {
    val finished get() = collected >= target
}
internal class MeterWindow(private val target: Long = RATE * 10L) {
    private var count = 0L
    private var total = 0.0
    @Synchronized fun reset() { count = 0; total = 0.0 }
    @Synchronized fun add(pcm: ShortArray, n: Int) {
        val take = minOf(n.toLong(), target - count).coerceAtLeast(0L).toInt()
        if (take == 0) return
        for (i in 0 until take) {
            val v = pcm[i].toDouble()
            total += v * v
        }
        count += take
    }
    @Synchronized fun snapshot() = Measurement(count, target, dbfs(total, count))
}
