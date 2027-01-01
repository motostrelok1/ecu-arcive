package com.honorassistant.audiolab

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Worker-only. Only fixed prompts may enter this bounded PCM cache. */
internal class ReadyCache(private val root:File) {
    fun get(sid:Int, speed:Float, phrase:String):ShortArray? {
        val file=path(sid,speed,phrase) ?: return null
        return runCatching {
            val size=file.length()
            if(size !in 3200L..160000L || size%2L!=0L) return null
            val buf=ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            ShortArray(buf.remaining()).also { buf.get(it) }
        }.getOrNull()
    }
    fun put(sid:Int,speed:Float,phrase:String,pcm:ShortArray) {
        val file=path(sid,speed,phrase) ?: return
        if(pcm.size !in 1600..80000)return
        runCatching {
            root.mkdirs()
            val tmp=File.createTempFile("ready", ".tmp", root)
            try {
                val buf=ByteBuffer.allocate(pcm.size*2).order(ByteOrder.LITTLE_ENDIAN)
                buf.asShortBuffer().put(pcm)
                tmp.writeBytes(buf.array())
                tmp.renameTo(file)
            } finally { tmp.delete() }
        }
    }
    private fun path(sid:Int,speed:Float,phrase:String):File? {
        val i=ReadyReplies.ALL.indexOf(phrase)
        if(i<0 || sid !in 10..14)return null
        return File(root,"v1-$sid-${speed.toBits()}-$i.pcm")
    }
}
