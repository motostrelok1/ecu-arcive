package com.honorassistant.audiolab

import kotlin.math.roundToInt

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

/** Supertonic 24 kHz -> 16 kHz. Short FIR before interpolation reduces aliasing. */
internal fun speechPcm(samples: FloatArray, sourceRate: Int): ShortArray {
    require(sourceRate == 24000) { "Unexpected model sample rate: $sourceRate" }
    return ShortArray((samples.size.toLong() * RATE / sourceRate).toInt()) { i ->
        val pos = i.toLong() * 3 / 2
        val j = pos.toInt()
        fun filtered(k: Int): Float {
            fun s(n: Int) = samples[n.coerceIn(0, samples.lastIndex)]
            return (s(k-2) + 4*s(k-1) + 6*s(k) + 4*s(k+1) + s(k+2))/16f
        }
        val v = if (i % 2 == 0) filtered(j) else (filtered(j)+filtered(j+1))*.5f
        (v.coerceIn(-1f,1f) * .65f * 32767).roundToInt().toShort()
    }
}
