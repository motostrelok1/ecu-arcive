package com.honorassistant.audiolab

import org.junit.Assert.*
import org.junit.Test

class WaitNoticeTest {
    @Test fun readyAnswerBypassesNotice() {
        val clip=NoticeClip(0,ShortArray(400){120})
        val run=SpeechRun(7,1f,listOf("Ответ."),notice=WaitNotice(clip,0))
        run.queue.add(ShortArray(320){200})
        val frame=ShortArray(320)
        assertEquals(320,run.fill(frame))
        assertEquals(0,run.noticeSamples)
        assertTrue(frame.all { it==200.toShort() })
    }
    @Test fun cachedNoticeDoesNotAdvanceAnswerOrFirstWrite() {
        val clip=NoticeClip(1,ShortArray(400){120})
        val run=SpeechRun(7,1f,emptyList(),notice=WaitNotice(clip,0),deferred=true)
        val frame=ShortArray(320)
        run.beginTrack(0)
        assertEquals(0,run.fill(frame))
        assertEquals(320,run.noticeSamples)
        run.written(320,320)
        run.installPlan(listOf("Ответ."),2)
        run.queue.add(ShortArray(320){200})
        run.done=true
        assertEquals(240,run.fill(frame))
        assertEquals(80,run.noticeSamples)
        assertEquals(120.toShort(),frame[79])
        assertEquals(200.toShort(),frame[80])
        run.written(320,640)
        assertEquals(2,run.confirmedPhrases)
        assertEquals(-1L,run.firstWrite.get())
        assertEquals(80,run.fill(frame))
        assertEquals(0,run.noticeSamples)
        assertTrue(run.exhausted())
    }
    @Test fun cancelledNoticeCannotContinue() {
        val run=SpeechRun(7,1f,emptyList(),notice=WaitNotice(NoticeClip(0,ShortArray(400){100}),0),deferred=true)
        val frame=ShortArray(320)
        run.fill(frame)
        run.cancel()
        assertEquals(0,run.fill(frame))
        assertEquals(0,run.noticeSamples)
        assertTrue(frame.all { it==0.toShort() })
    }
}
