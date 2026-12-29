package com.honorassistant.audiolab

import org.junit.Assert.*
import org.junit.Test

class SpeechRunProgressTest {
    @Test fun resumeTracksOnlyConservativelyPlayedBoundaries() {
        val run=SpeechRun(7,1f,listOf("Первая.","Вторая."),2)
        run.queue.add(ShortArray(320){100})
        run.queue.add(ShortArray(320){200})
        run.beginTrack(100)
        val frame=ShortArray(320)
        assertEquals(320,run.fill(frame))
        run.written(320,420)
        assertEquals(2,run.confirmedPhrases)
        assertEquals(320,run.fill(frame))
        run.written(320,740)
        repeat(3){run.fill(frame);run.written(320,740+(it+1)*320)}
        assertEquals(3,run.confirmedPhrases)
        run.fill(frame);run.written(320,2020)
        assertEquals(4,run.confirmedPhrases)
    }
    @Test fun acknowledgementDoesNotAdvanceSavedAnswer() {
        val run=SpeechRun(7,1f,listOf("Поняла.","Ответ."),2,1)
        run.queue.add(ShortArray(320){100})
        run.queue.add(ShortArray(320){200})
        run.beginTrack(0);val frame=ShortArray(320)
        run.fill(frame);run.written(320,320)
        run.fill(frame);run.written(320,640)
        repeat(3){run.fill(frame);run.written(320,640+(it+1)*320)}
        assertEquals(2,run.confirmedPhrases)
        run.fill(frame);run.written(320,1920)
        assertEquals(3,run.confirmedPhrases)
    }
}
