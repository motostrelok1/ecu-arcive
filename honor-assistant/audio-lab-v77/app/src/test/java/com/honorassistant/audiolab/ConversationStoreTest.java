package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

public class ConversationStoreTest {
    @Test public void survivesRestartAndSeparatesTopics() throws Exception {
        Path dir=Files.createTempDirectory("honor-memory");
        try {
            ConversationStore s=new ConversationStore(dir.toFile());
            var first=s.create("Ремонт");
            var saved=s.record("Какой цвет стен?", "Белый цвет.");
            s.update(saved,ConversationStore.INTERRUPTED,2);
            var second=s.create("Машина");
            s.update(s.record("Какой мотор?", "Дизель."),ConversationStore.FINISHED);
            ConversationStore restarted=new ConversationStore(dir.toFile());
            assertEquals(second.id,restarted.current().id);
            assertEquals("Дизель.",restarted.last(false).answer);
            assertEquals(1,restarted.search("стен").size());
            assertEquals(first.id,restarted.search("стен").get(0).id);
            restarted.switchTo(first.id);
            assertEquals("Белый цвет.",restarted.last(true).answer);
            assertEquals(2,restarted.last(true).resumeIndex);
            assertEquals(2,new DialogRouter(restarted).route("Продолжи прерванный ответ","10:00","12:00").resumeFrom);
            assertTrue(restarted.summary(restarted.current()).contains("Какой цвет стен"));
            assertTrue(Files.isDirectory(dir.resolve(first.id)));
            assertTrue(Files.isDirectory(dir.resolve(second.id)));
        }finally{try(var all=Files.walk(dir)){for(Path f:all.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(f);}}
    }
    @Test public void interruptedRecoveryAndReplayDoesNotAddTurn() throws Exception {
        Path dir=Files.createTempDirectory("honor-replay");
        try {
            ConversationStore s=new ConversationStore(dir.toFile());
            s.record("Сколько будет 9 умножить на 9?","Ответ: 81.");
            s=new ConversationStore(dir.toFile());
            assertEquals(ConversationStore.INTERRUPTED,s.last(true).status);
            var replay=new DialogRouter(s).route("Продолжи прерванный ответ","10:00","12:00");
            assertEquals("Ответ: 81.",replay.text);
            assertEquals(1,s.current().turns.size());
            s.update(replay.turn,ConversationStore.FINISHED);
            assertNull(s.last(true));
            assertTrue(new DialogRouter(s).route("Стоп диалог","10:00","12:00").closeSession);
        }finally{try(var all=Files.walk(dir)){for(Path f:all.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(f);}}
    }
    @Test public void voiceTopicCommandsAndAmbiguity() throws Exception {
        Path dir=Files.createTempDirectory("honor-voice");
        try {
            var s=new ConversationStore(dir.toFile());var r=new DialogRouter(s);
            r.route("Создай беседу про ремонт","10:00","12:00");
            String id=s.current().id;
            r.route("Сколько будет 9 умножить на 9?","10:00","12:00");
            r.route("Давай новую тему","10:00","12:00");
            assertFalse(s.current().id.equals(id));
            assertTrue(r.route("Найди беседу про ремонт","10:00","12:00").text.contains("ремонт"));
            r.route("Вернись к беседе про ремонт","10:00","12:00");
            assertEquals(id,s.current().id);
            assertTrue(r.route("Напомни о чем была беседа","10:00","12:00").text.contains("81"));
            assertEquals("Ответ: 81.",r.route("Повтори последний ответ","10:00","12:00").text);
            assertTrue(r.route("Переименуй беседу в ремонт кухни","10:00","12:00").text.contains("переименована"));
            assertEquals("ремонт кухни",s.current().title);
            s.create("../unsafe");assertTrue(s.current().id.matches("[a-f0-9-]{36}"));
        }finally{try(var all=Files.walk(dir)){for(Path f:all.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(f);}}
    }
}
