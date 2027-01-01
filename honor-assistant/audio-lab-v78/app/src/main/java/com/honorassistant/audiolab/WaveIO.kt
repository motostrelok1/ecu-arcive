package com.honorassistant.audiolab

import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The build fixture and exported captures use canonical 44-byte mono PCM16 WAV. */
internal object WaveIO {
    fun write(out: OutputStream, pcm: ShortArray) {
        val bytes = pcm.size * 2
        val b = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + bytes)
        b.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
        b.putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray(Charsets.US_ASCII)).putInt(bytes)
        pcm.forEach { b.putShort(it) }
        out.write(b.array())
    }
    fun readFixture(input: InputStream, maxPeak:Int=6000, maxSeconds:Int=31): ShortArray {
        // Bound decoded fixture size to 31 seconds before allocating.
        val header = ByteArray(44)
        readExactly(input, header)
        val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(offset: Int, value: String) =
            String(header, offset, 4, Charsets.US_ASCII) == value
        require(tag(0, "RIFF") && tag(8, "WAVE") && tag(12, "fmt ") && tag(36, "data"))
        require(b.getInt(16) == 16 && b.getShort(20).toInt() == 1 &&
            b.getShort(22).toInt() == 1 && b.getInt(24) == RATE &&
            b.getInt(28) == RATE * 2 && b.getShort(32).toInt() == 2 &&
            b.getShort(34).toInt() == 16)
        val bytes = b.getInt(40)
        require(bytes in 2..(maxSeconds * RATE * 2) && bytes % 2 == 0 && b.getInt(4) == 36 + bytes)
        val data = ByteArray(bytes)
        readExactly(input, data)
        val samples = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val clip = ShortArray(bytes / 2)
        samples.get(clip)
        require(clip.all { kotlin.math.abs(it.toInt()) <= maxPeak } && clip.any { it != 0.toShort() })
        return clip
    }
    private fun readExactly(input: InputStream, data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            val n = input.read(data, offset, data.size - offset)
            require(n > 0) { "Неполный WAV" }
            offset += n
        }
    }
}

internal enum class PlaybackKind { OFF, NOISE, VOICE, TTS, CUE }
internal data class SampleInfo(val collected: Int, val target: Int, val db: Double,
    val mode: PlaybackKind, val volume: String) {
    val finished get() = collected == target
}
internal class PcmCapture(val mode: PlaybackKind, val volume: String, private val target: Int = RATE * 10) {
    private val samples = ShortArray(target)
    private var count = 0
    private var total = 0.0
    @Synchronized fun add(pcm: ShortArray, n: Int) {
        val take = minOf(n, target - count)
        if (take <= 0) return
        pcm.copyInto(samples, count, 0, take)
        for (i in 0 until take) {
            val v = pcm[i].toDouble()
            total += v * v
        }
        count += take
    }
    @Synchronized fun snapshot() = SampleInfo(count, target, dbfs(total, count.toLong()), mode, volume)
    @Synchronized fun completed(): ShortArray? = if (count == target) samples.copyOf() else null
}
internal class FixturePlayer(private val samples: ShortArray) {
    private var position = 0
    init { require(samples.isNotEmpty()) }
    fun fill(out: ShortArray) {
        for (i in out.indices) {
            out[i] = samples[position]
            position = (position + 1) % samples.size
        }
    }
}
