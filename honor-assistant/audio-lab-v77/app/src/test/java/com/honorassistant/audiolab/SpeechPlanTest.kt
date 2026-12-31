package com.honorassistant.audiolab

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class SpeechPlanTest {
    @Test fun splitSentences() {
        assertEquals(listOf("Первая фраза.", "Вторая фраза?"), speechPhrases("Первая фраза. Вторая фраза?"))
    }
    @Test fun limitLength() {
        val text = List(40) { "слово" }.joinToString(" ")
        val parts = speechPhrases(text, 32)
        assertTrue(parts.all { it.length <= 32 })
        assertEquals(text, parts.joinToString(" "))
    }
    @Test fun resample() {
        assertEquals(16000, speechPcm(FloatArray(24000) { .5f }, 24000).size)
        assertTrue(speechPcm(FloatArray(24000) { 1f }, 24000).all { it in 1..22000 })
        assertTrue(speechPcm(FloatArray(24000), 24000).all { it == 0.toShort() })
    }
    @Test fun actualModelRates() {
        for (rate in listOf(16000, 22050, 24000, 44100, 48000, 96000)) {
            val out = speechPcm(FloatArray(rate) { .5f }, rate)
            assertEquals("duration at $rate", 16000, out.size)
            assertTrue("DC at $rate", out.all { it.toInt() in 10640..10660 })
        }
        assertEquals(0, speechPcm(floatArrayOf(), 44100).size)
    }
    @Test fun antiAlias44100() {
        fun rms(frequency: Int): Double {
            val source = FloatArray(44100) { sin(2*PI*frequency*it/44100).toFloat() }
            val output = speechPcm(source, 44100).drop(128).dropLast(128)
            return sqrt(output.map { it.toDouble()*it }.average())
        }
        assertTrue("1 kHz passband", rms(1000) > 14000.0)
        assertTrue("12 kHz alias rejection", rms(12000) < rms(1000)*.03)
    }
}
