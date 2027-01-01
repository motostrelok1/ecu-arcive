package com.honorassistant.audiolab
import org.junit.Test
import org.junit.Assert.*
import java.nio.file.Files

class ReadyCacheTest {
    @Test fun voiceAndSpeedAreIsolated(){
        val root=Files.createTempDirectory("ready").toFile()
        try{
            val cache=ReadyCache(root)
            val audio=ShortArray(3200){(it-1600).toShort()}
            cache.put(12,1f,"Приём.",audio)
            assertArrayEquals(audio,cache.get(12,1f,"Приём."))
            assertNull(cache.get(11,1f,"Приём."))
            assertNull(cache.get(12,1.2f,"Приём."))
            cache.put(12,1f,"Личный ответ",audio)
            assertEquals(1,root.listFiles()!!.size)
        }finally{root.deleteRecursively()}
    }
}
