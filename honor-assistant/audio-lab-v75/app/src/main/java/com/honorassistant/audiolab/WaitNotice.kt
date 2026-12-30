package com.honorassistant.audiolab

import android.content.res.AssetManager

internal data class NoticeClip(val id:Int,val pcm:ShortArray)
internal class WaitNotice(val clip:NoticeClip,val deadlineNs:Long) {
    private val gate=WaitNoticeGate(deadlineNs)
    // Render thread only. Once started, play the entire short phrase; no repeated filler.
    private var cursor=0
    @Volatile var suppressed=false
    fun available(nowNs:Long,answerReady:Boolean,stopped:Boolean)=
        !stopped && (cursor in 1 until clip.pcm.size ||
            (!suppressed && gate.eligible(nowNs,answerReady,stopped)))
    fun fill(out:ShortArray,nowNs:Long,answerReady:Boolean,stopped:Boolean):Int {
        if(stopped || cursor>=clip.pcm.size)return 0
        if(cursor==0 && (suppressed || !gate.start(nowNs,answerReady,stopped)))return 0
        val n=minOf(out.size,clip.pcm.size-cursor)
        clip.pcm.copyInto(out,0,cursor,cursor+n)
        cursor+=n
        return n
    }
    fun inProgress()=cursor in 1 until clip.pcm.size
}

internal object WaitNoticeCatalog {
    fun load(assets:AssetManager,sid:Int):List<NoticeClip> {
        require(sid in 0..9)
        return assets.open("wait-notice-catalog.tsv").bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { line ->
                val id=line.substringBefore('\t').toInt()
                require(id in 0..2)
                val pcm=assets.open("wait-notices/$sid/$id.wav").use {
                    WaveIO.readFixture(it,maxPeak=21299,maxSeconds=4)
                }
                NoticeClip(id,pcm)
            }.toList().also { require(it.map { clip -> clip.id } == listOf(0,1,2)) }
        }
    }
}
