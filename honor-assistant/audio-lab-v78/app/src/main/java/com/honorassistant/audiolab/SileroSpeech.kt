package com.honorassistant.audiolab

import android.content.Context
import android.media.AudioFormat
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** All calls serialized on the speech worker. Never use Android's default speech output. */
internal class SileroSpeech(private val context: Context) {
    companion object {
        const val PKG="ru.kost.ruvoice"
        val names=listOf("kseniya","baya","xenia","aidar","eugene")
    }
    private var engine:TextToSpeech?=null
    private fun await(latch:CountDownLatch,run:SpeechRun?,seconds:Int){
        val end=System.nanoTime()+seconds*1_000_000_000L
        while(!latch.await(30,TimeUnit.MILLISECONDS)){
            check(run?.cancelled?.get()!=true){"Отменено"}
            check(System.nanoTime()<end){"RuVoice: превышено время ожидания"}
        }
    }
    fun ready(run:SpeechRun?=null):TextToSpeech {
        engine?.let{return it}
        check(runCatching{context.packageManager.getApplicationInfo(PKG,0).enabled}.getOrDefault(false)){
            "Установите полную RuVoice TTS или выберите Supertonic №7"
        }
        val latch=CountDownLatch(1)
        var result=TextToSpeech.ERROR
        val t=TextToSpeech(context,{result=it;latch.countDown()},PKG)
        try {
            await(latch,run,15)
            check(result==TextToSpeech.SUCCESS){"RuVoice не запущен"}
            engine=t
            return t
        }catch(e:Exception){t.shutdown();throw e}
    }
    fun select(run:SpeechRun):TextToSpeech {
        val start=System.nanoTime()
        run.modelCached=engine!=null
        val t=ready(run)
        val requested=names[run.sid-10]
        val voices=t.voices.orEmpty().filter{it.locale.language=="ru" && !it.isNetworkConnectionRequired}
        val voice=voices.firstOrNull{it.name in listOf("$requested-ru","ru-ru-$requested")}
            ?:voices.firstOrNull{it.name.startsWith("$requested-ru-")}
            ?:error("Голос $requested недоступен. Проверьте полную версию RuVoice. "+voices.take(5).map{it.name})
        check(t.setVoice(voice)==TextToSpeech.SUCCESS && t.setSpeechRate(run.speed)==TextToSpeech.SUCCESS){"Не выбран голос RuVoice"}
        run.loadMs=(System.nanoTime()-start)/1_000_000
        run.modelSpeakers=voices.size
        return t
    }
    fun generate(t:TextToSpeech,run:SpeechRun,phrase:String):ShortArray {
        val id=java.util.UUID.randomUUID().toString()
        val latch=CountDownLatch(1)
        val bytes=ByteArrayOutputStream()
        var rate=0
        var failure:String?=null
        val listener=object:UtteranceProgressListener(){
            override fun onStart(u:String){}
            override fun onDone(u:String){if(u==id)latch.countDown()}
            override fun onError(u:String){if(u==id){failure="RuVoice: ошибка синтеза";latch.countDown()}}
            override fun onStop(u:String,interrupted:Boolean){onError(u)}
            override fun onBeginSynthesis(u:String,sampleRateInHz:Int,audioFormat:Int,channelCount:Int){
                if(u!=id)return
                if(audioFormat!=AudioFormat.ENCODING_PCM_16BIT||channelCount!=1||sampleRateInHz !in 8000..96000)onError(u)
                else rate=sampleRateInHz
            }
            override fun onAudioAvailable(u:String,audio:ByteArray){
                if(u!=id||run.cancelled.get()||audio.isEmpty())return
                if(bytes.size()+audio.size>30*96000*2){onError(u);return}
                run.firstCallback.compareAndSet(-1L,run.now())
                bytes.write(audio)
            }
        }
        check(t.setOnUtteranceProgressListener(listener)==TextToSpeech.SUCCESS)
        // Android opens the file synchronously and passes a duplicate descriptor to the service.
        val tmp=File.createTempFile("ruvoice-", ".wav",context.cacheDir)
        try {
            check(t.synthesizeToFile(phrase,Bundle(),tmp,id)==TextToSpeech.SUCCESS){"RuVoice отклонил запрос"}
            tmp.delete()
            await(latch,run,45)
            failure?.let{error(it)}
            check(rate>0 && bytes.size()>0 && bytes.size()%2==0){"RuVoice не вернул PCM"}
            run.audioRate=rate;run.modelRate=rate
            val src=ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return speechPcm(FloatArray(src.remaining()){src.get()/32768f},rate)
        }catch(e:Exception){t.stop();throw e}finally{tmp.delete()}
    }
    fun close(){engine?.shutdown();engine=null}
}
