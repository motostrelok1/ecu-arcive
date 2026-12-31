package com.honorassistant.audiolab

import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.PI
import kotlin.math.abs

/** Sentence-level synthesis; bound each request to the native engine. */
internal fun speechPhrases(text: String, limit: Int = 120): List<String> {
    require(limit >= 16)
    val result = mutableListOf<String>()
    for (sentence in text.trim().split(Regex("(?<=[.!?…])\\s+|[\\r\\n]+"))) {
        var rest = sentence.trim()
        while (rest.length > limit) {
            val at = rest.lastIndexOf(' ', limit).takeIf { it > 0 } ?: limit
            result.add(rest.substring(0, at).trim())
            rest = rest.substring(at).trim()
        }
        if (rest.isNotBlank()) result.add(rest)
    }
    return result
}

/** Resample at the actual model rate to the 16 kHz AudioTrack.
 * A 48-tap Blackman-windowed low-pass sinc filter avoids aliasing at 44.1/48 kHz.
 * Coefficients are computed once per conversion, not per sample. */
internal fun speechPcm(samples: FloatArray, sourceRate: Int): ShortArray {
    require(sourceRate in 8000..96000) { "Unexpected model sample rate: $sourceRate" }
    if (samples.isEmpty()) return ShortArray(0)
    fun pcm(v: Double): Short = ((if (v.isFinite()) v.coerceIn(-1.0, 1.0) else 0.0)
        * .65 * 32767).roundToInt().toShort()
    if (sourceRate == RATE) return ShortArray(samples.size) { pcm(samples[it].toDouble()) }
    fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
    val phases = minOf(512, RATE / gcd(RATE, sourceRate))
    val taps = 48
    val half = taps / 2
    // Keep the passband below the output Nyquist rate.
    val cutoff = .45 * minOf(1.0, RATE.toDouble() / sourceRate)
    val bank = Array(phases) { phase ->
        val fraction = phase.toDouble() / phases
        val weights = DoubleArray(taps) { t ->
            val x = (t - half + 1) - fraction
            val w = if (abs(x) >= half) 0.0 else .42 + .5*cos(PI*x/half) + .08*cos(2*PI*x/half)
            val sinc = if (abs(x) < 1e-10) 2*cutoff else sin(2*PI*cutoff*x)/(PI*x)
            w*sinc
        }
        val sum = weights.sum()
        for (i in weights.indices) weights[i] /= sum
        weights
    }
    return ShortArray((samples.size.toLong() * RATE / sourceRate).toInt()) { i ->
        val position = i.toLong() * sourceRate
        val center = (position / RATE).toInt()
        val phase = ((position % RATE) * phases / RATE).toInt()
        val weights = bank[phase]
        var value = 0.0
        for (t in weights.indices) {
            val index = (center + t - half + 1).coerceIn(0, samples.lastIndex)
            val sample = samples[index]
            if (sample.isFinite()) value += sample * weights[t]
        }
        pcm(value)
    }
}
