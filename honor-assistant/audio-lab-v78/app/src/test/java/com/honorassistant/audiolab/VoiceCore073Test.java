package com.honorassistant.audiolab;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.*;
import java.util.Comparator;
import java.io.*;
import java.util.zip.*;

public class VoiceCore073Test {
    private static void cleanup(Path root)throws Exception{
        try(var files=Files.walk(root)){for(Path f:files.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(f);}
    }
    @Test public void detachedMarkerSurvivesBackgroundSpeech() {
        assertTrue(EndWordGate.partialCandidate("сколько времени приём потом новости"));
        assertEquals(1,EndWordGate.index("время приём новости",
            new String[]{"время","приём","новости"},new double[]{.9,.97,.9},
            new double[]{0,.9,1.9},new double[]{.5,1.4,2.3}));
        assertEquals(-1,EndWordGate.index("время приём лекарств",
            new String[]{"время","приём","лекарств"},new double[]{.9,.97,.9},
            new double[]{0,.9,1.45},new double[]{.5,1.4,2.0}));
        assertFalse(EndWordGate.partialCandidate("радиоприемник"));
    }
    @Test public void terminalAsrFallbackIsBounded() {
        assertEquals("Сколько времени?",EndWordGate.stripTerminalMarker("Сколько времени? Приём."));
        assertEquals("Сколько будет 7 плюс 5",EndWordGate.stripTerminalMarker("Сколько будет 7 плюс 5 прием"));
        assertEquals("Запиши меня на приём.",EndWordGate.stripTerminalMarker("Запиши меня на приём."));
        assertEquals("Когда следующий приём?",EndWordGate.stripTerminalMarker("Когда следующий приём?"));
        assertEquals("Приём лекарств",EndWordGate.stripTerminalMarker("Приём лекарств"));
        assertEquals("приём",EndWordGate.stripTerminalMarker("приём"));
    }
    @Test public void naturalTopicAndSearchAcrossTopics()throws Exception{
        Path p=Files.createTempDirectory("honor073");
        try{
            ConversationStore store=new ConversationStore(p.toFile());
            DialogRouter router=new DialogRouter(store);
            router.route("Начни новую беседу Математика","10:00","12:00");
            String math=store.current().id;
            store.update(router.route("Сколько будет 9 умножить на 9?","10:00","12:00").turn,ConversationStore.FINISHED);
            router.route("Сколько будет 5 плюс 5?","10:00","12:00");
            assertEquals("Ответ: 81.",router.route("Повтори ответ про умножение","10:00","12:00").text);
            assertEquals("Ответ: 81.",router.route("Повтори ответ про девять умножить","10:00","12:00").text);
            router.route("Начни новую беседу, Работа","10:00","12:00");
            assertEquals("Ответ: 81.",router.route("Повтори ответ про умножение","10:00","12:00").text);
            router.route("Вернись к беседе про математику","10:00","12:00");
            assertEquals(math,store.current().id);
            String summary=router.route("Напомни о чём была беседа","10:00","12:00").text;
            assertTrue(summary.contains("81"));
            assertTrue(summary.contains("10"));
            assertFalse(summary.contains("Ответ: Ответ:"));
            assertFalse(summary.contains(".."));
            assertEquals("Сейчас 10:00.",router.route("Сколько время","10:00","12:00").text);
        }finally{cleanup(p);}
    }
    @Test public void allTextSurvivesRestartAndArchive()throws Exception{
        Path p=Files.createTempDirectory("honor073backup");
        try{
            Path from=p.resolve("source"),to=p.resolve("restore");
            ConversationStore s=new ConversationStore(from.toFile());
            var topic=s.create("Мой разговор");
            String q="Длинный вопрос\n".repeat(200),a="Полный ответ \"с кавычками\"\n".repeat(150);
            var turn=s.update(s.record(q,a),ConversationStore.INTERRUPTED,7);
            ConversationStore restored=new ConversationStore(from.toFile());
            assertEquals(q,restored.last(true).question);
            assertEquals(a,restored.last(true).answer);
            ByteArrayOutputStream zip=new ByteArrayOutputStream();
            assertEquals(2,HistoryBackup.exportTo(from,zip));
            byte[] bytes=zip.toByteArray();
            assertEquals(2,HistoryBackup.importFrom(to,new ByteArrayInputStream(bytes)).added);
            restored=new ConversationStore(to.toFile());restored.switchTo(topic.id);
            assertEquals(q,restored.last(true).question);
            assertEquals(a,restored.last(true).answer);
            assertEquals(7,restored.last(true).resumeIndex);
            assertEquals(turn.id,restored.last(true).id);
            assertEquals(2,HistoryBackup.importFrom(to,new ByteArrayInputStream(bytes)).skipped);
            restored=new ConversationStore(to.toFile());restored.switchTo(topic.id);
            assertEquals(1,restored.current().turns.size());
        }finally{cleanup(p);}
    }
    @Test public void maliciousArchiveDoesNotEscapeOrReplace()throws Exception{
        Path p=Files.createTempDirectory("honor073bad");
        try{
            Path root=p.resolve("history");
            ConversationStore s=new ConversationStore(root.toFile());s.record("keep","kept");
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(ZipOutputStream z=new ZipOutputStream(bytes)){
                z.putNextEntry(new ZipEntry("../oops.txt"));z.write(1);z.closeEntry();
            }
            boolean rejected=false;
            try{HistoryBackup.importFrom(root,new ByteArrayInputStream(bytes.toByteArray()));}catch(IOException e){rejected=true;}
            assertTrue(rejected);assertFalse(Files.exists(p.resolve("oops.txt")));
            assertEquals("kept",new ConversationStore(root.toFile()).last(false).answer);
        }finally{cleanup(p);}
    }
}
