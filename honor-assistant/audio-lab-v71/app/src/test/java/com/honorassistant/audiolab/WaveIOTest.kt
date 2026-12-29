package com.honorassistant.audiolab

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class WaveIOTest {
    @Test fun roundTripAndHeader() {
        val samples = shortArrayOf(1, -2, 5900, -5900)
        val out = ByteArrayOutputStream()
        WaveIO.write(out, samples)
        val wav = out.toByteArray()
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(52, wav.size)
        assertEquals(44, header.getInt(4))
        assertEquals(RATE, header.getInt(24))
        assertEquals(8, header.getInt(40))
        assertArrayEquals(samples, WaveIO.readFixture(ByteArrayInputStream(wav)))
    }
    @Test fun exportPreservesFullScale() {
        val out = ByteArrayOutputStream()
        WaveIO.write(out, shortArrayOf(-32768, 32767))
        val wav = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(-32768, wav.getShort(44).toInt())
        assertEquals(32767, wav.getShort(46).toInt())
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsTruncatedFixture() {
        WaveIO.readFixture(ByteArrayInputStream(ByteArray(3)))
    }
    @Test fun exactlyTenSecondsAndNoPartialExport() {
        val c = PcmCapture(PlaybackKind.VOICE, "5/10", 3)
        c.add(shortArrayOf(1, 2), 2)
        assertNull(c.completed())
        c.add(shortArrayOf(3, 4), 2)
        c.add(shortArrayOf(5), 1)
        assertEquals(3, c.snapshot().collected)
        assertTrue(c.snapshot().finished)
        assertEquals(PlaybackKind.VOICE, c.snapshot().mode)
        assertArrayEquals(shortArrayOf(1, 2, 3), c.completed())
        c.completed()!![0] = 99
        assertArrayEquals(shortArrayOf(1, 2, 3), c.completed())
    }
    @Test fun loopsFixtureAtBoundary() {
        val output = ShortArray(5)
        FixturePlayer(shortArrayOf(1, 2, 3)).fill(output)
        assertArrayEquals(shortArrayOf(1,2,3,1,2), output)
    }
}
