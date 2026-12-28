package com.honorassistant.audiolab

import org.junit.Assert.*
import org.junit.Test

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
}
