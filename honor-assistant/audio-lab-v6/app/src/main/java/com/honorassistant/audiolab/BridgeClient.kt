package com.honorassistant.audiolab

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Fixed loopback endpoint. Verify the bridge before transmitting any post-wake PCM. */
internal class BridgeClient(token: String) {
    init { require(token.matches(Regex("[0-9a-fA-F]{64}"))) { "Нужен токен из Termux" } }
    private val key = token.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val current = AtomicReference<Socket?>(null)
    private val cancelled = AtomicBoolean(false)
    private val random = SecureRandom()
    private fun proof(role: String, a: ByteArray, b: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key,"HmacSHA256")) }.run {
            update(role.toByteArray(Charsets.US_ASCII)); update(a); doFinal(b)
        }
    fun close() {
        cancelled.set(true)
        runCatching { current.getAndSet(null)?.close() }
        key.fill(0)
    }
    fun ping(): Long = request(null).getLong("ready_ms")
    data class Result(val text: String, val readyMs: Long, val asrMs: Long)
    fun recognize(pcm: ShortArray): Result {
        require(pcm.size in 1..(25*RATE))
        val obj = request(pcm)
        return Result(obj.getString("text").take(2000),obj.getLong("ready_ms"),obj.getLong("asr_ms"))
    }
    private fun request(pcm: ShortArray?): JSONObject {
        check(!cancelled.get()) { "Сессия остановлена" }
        val socket = Socket()
        check(current.compareAndSet(null,socket)) { "ASR уже занят" }
        try {
            check(!cancelled.get())
            socket.use {
                it.connect(InetSocketAddress("127.0.0.1",28461),2000)
                it.soTimeout = 8000
                val input = DataInputStream(it.getInputStream())
                val output = DataOutputStream(it.getOutputStream())
                val a = ByteArray(32).also(random::nextBytes)
                output.write("HASR1".toByteArray(Charsets.US_ASCII)); output.write(a); output.flush()
                val b = ByteArray(32); val sig = ByteArray(32)
                input.readFully(b); input.readFully(sig)
                check(MessageDigest.isEqual(sig,proof("server-v1",a,b))) { "Неверный токен ASR" }
                check(!cancelled.get())
                output.write(proof("client-v1",a,b))
                output.writeInt((pcm?.size ?: 0)*2)
                if (pcm != null) {
                    val raw = ByteBuffer.allocate(pcm.size*2).order(ByteOrder.LITTLE_ENDIAN)
                    pcm.forEach { sample -> raw.putShort(sample) }
                    try { output.write(raw.array()) } finally { raw.array().fill(0) }
                }
                output.flush()
                it.soTimeout = 70000
                val size = input.readInt()
                check(size in 1..8192) { "Некорректный ответ ASR" }
                val data = ByteArray(size); input.readFully(data)
                val result = JSONObject(String(data, Charsets.UTF_8))
                check(result.optBoolean("ok")) { "GigaAM не готов или ошибка распознавания" }
                return result
            }
        } finally {
            current.compareAndSet(socket,null)
            runCatching { socket.close() }
        }
    }
}
