package com.honorassistant.audiolab

import org.junit.Assert.*
import org.junit.Test

class SignalTest {
    @Test fun silenceAndFullScale() {
        assertEquals(-120.0, levels(ShortArray(320), 320).db, .001)
        assertEquals(0.0, levels(shortArrayOf(-32768), 1).db, .001)
        assertEquals(1, levels(shortArrayOf(-32768), 1).clipped)
    }
    @Test fun halfScaleAndPartialRead() {
        val v = levels(shortArrayOf(16384, 32767), 1)
        assertEquals(-6.0206, v.db, .001)
        assertEquals(16384, v.peak)
        assertEquals(0, v.clipped)
    }
    @Test fun deterministicAndBoundedTestSignal() {
        val a = ShortArray(RATE)
        val b = ShortArray(RATE)
        TestSignal().fill(a); TestSignal().fill(b)
        assertArrayEquals(a, b)
        assertTrue(a.any { it != 0.toShort() })
        assertTrue(a.all { kotlin.math.abs(it.toInt()) <= 3932 })
    }
    @Test fun measurementStopsAtExactSampleCount() {
        val m = MeterWindow(3)
        m.add(shortArrayOf(16384, 16384), 2)
        m.add(shortArrayOf(16384, 32767), 2)
        m.add(shortArrayOf(32767), 1)
        assertTrue(m.snapshot().finished)
        assertEquals(3L, m.snapshot().collected)
        assertEquals(-6.0206, m.snapshot().db, .001)
        m.reset()
        assertEquals(0L, m.snapshot().collected)
    }
}
