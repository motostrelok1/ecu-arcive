package com.honorassistant.audiolab

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.json.JSONException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Stable diagnostic codes only: never include raw exception text, token, signature or PCM. */
internal enum class BridgeStage { CONNECT, SEND_HELLO, READ_CHALLENGE, VERIFY_SERVER, SEND_REQUEST, READ_HEADER, READ_BODY, PARSE_RESPONSE }
internal enum class BridgeReason {
    TIMEOUT, REFUSED, NO_ROUTE, PERMISSION, EOF, SOCKET, IO, INVALID_RESPONSE,
    TOKEN_MISMATCH, SERVER_NOT_READY, CANCELLED, BUSY, UNEXPECTED
}
internal class BridgeFailure(val stage: BridgeStage, val reason: BridgeReason) :
    Exception("BRIDGE_STAGE=$stage; BRIDGE_REASON=$reason")

internal fun bridgeFailure(stage: BridgeStage, error: Throwable): BridgeFailure {
    if (error is BridgeFailure) return error
    val reason = when (error) {
        is SocketTimeoutException -> BridgeReason.TIMEOUT
        is NoRouteToHostException -> BridgeReason.NO_ROUTE
        is ConnectException -> if (error.message.orEmpty().contains("permission denied", true) ||
            error.message.orEmpty().contains("EACCES", true) ||
            error.message.orEmpty().contains("EPERM", true)) BridgeReason.PERMISSION else BridgeReason.REFUSED
        is SecurityException -> BridgeReason.PERMISSION
        is EOFException -> BridgeReason.EOF
        is SocketException -> if (error.message.orEmpty().contains("permission denied", true) ||
            error.message.orEmpty().contains("EACCES", true) ||
            error.message.orEmpty().contains("EPERM", true)) BridgeReason.PERMISSION else BridgeReason.SOCKET
        is JSONException -> BridgeReason.INVALID_RESPONSE
        is IOException -> BridgeReason.IO
        else -> BridgeReason.UNEXPECTED
    }
    return BridgeFailure(stage, reason)
}

internal fun bridgeFailureReport(error: Throwable): String =
    bridgeFailure(BridgeStage.CONNECT, error).message ?: "BRIDGE_REASON=UNEXPECTED"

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
    fun ping(): Long {
        val ms = request(null).optLong("ready_ms", -1L)
        if (ms < 0L) throw BridgeFailure(BridgeStage.PARSE_RESPONSE, BridgeReason.INVALID_RESPONSE)
        return ms
    }
    data class Result(val text: String, val readyMs: Long, val asrMs: Long)
    fun recognize(pcm: ShortArray): Result {
        require(pcm.size in 1..(25*RATE))
        val obj = request(pcm)
        try {
            return Result(obj.getString("text").take(2000),obj.getLong("ready_ms"),obj.getLong("asr_ms"))
        } catch (error: JSONException) {
            throw bridgeFailure(BridgeStage.PARSE_RESPONSE, error)
        }
    }
    private fun request(pcm: ShortArray?): JSONObject {
        if (cancelled.get()) throw BridgeFailure(BridgeStage.CONNECT, BridgeReason.CANCELLED)
        val socket = try { Socket(Proxy.NO_PROXY) } catch (error: Exception) {
            throw bridgeFailure(BridgeStage.CONNECT, error)
        }
        if (!current.compareAndSet(null,socket)) {
            runCatching { socket.close() }
            throw BridgeFailure(BridgeStage.CONNECT, BridgeReason.BUSY)
        }
        var stage = BridgeStage.CONNECT
        try {
            if (cancelled.get()) throw BridgeFailure(stage, BridgeReason.CANCELLED)
            socket.use {
                it.connect(InetSocketAddress("127.0.0.1",28461),2000)
                it.soTimeout = 8000
                val input = DataInputStream(it.getInputStream())
                val output = DataOutputStream(it.getOutputStream())
                val a = ByteArray(32).also(random::nextBytes)
                stage = BridgeStage.SEND_HELLO
                output.write("HASR1".toByteArray(Charsets.US_ASCII)); output.write(a); output.flush()
                stage = BridgeStage.READ_CHALLENGE
                val b = ByteArray(32); val sig = ByteArray(32)
                input.readFully(b); input.readFully(sig)
                stage = BridgeStage.VERIFY_SERVER
                if (!MessageDigest.isEqual(sig,proof("server-v1",a,b)))
                    throw BridgeFailure(stage, BridgeReason.TOKEN_MISMATCH)
                if (cancelled.get()) throw BridgeFailure(stage, BridgeReason.CANCELLED)
                stage = BridgeStage.SEND_REQUEST
                output.write(proof("client-v1",a,b))
                output.writeInt((pcm?.size ?: 0)*2)
                if (pcm != null) {
                    val raw = ByteBuffer.allocate(pcm.size*2).order(ByteOrder.LITTLE_ENDIAN)
                    pcm.forEach { sample -> raw.putShort(sample) }
                    try { output.write(raw.array()) } finally { raw.array().fill(0) }
                }
                output.flush()
                it.soTimeout = if (pcm == null) 8000 else 70000
                stage = BridgeStage.READ_HEADER
                val size = input.readInt()
                if (size !in 1..8192) throw BridgeFailure(stage, BridgeReason.INVALID_RESPONSE)
                stage = BridgeStage.READ_BODY
                val data = ByteArray(size); input.readFully(data)
                stage = BridgeStage.PARSE_RESPONSE
                val result = JSONObject(String(data, Charsets.UTF_8))
                if (!result.optBoolean("ok")) throw BridgeFailure(stage, BridgeReason.SERVER_NOT_READY)
                return result
            }
        } catch (error: Exception) {
            throw bridgeFailure(stage, error)
        } finally {
            current.compareAndSet(socket,null)
            runCatching { socket.close() }
        }
    }
}
