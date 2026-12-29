package com.honorassistant.audiolab;
import org.junit.Test;
import static org.junit.Assert.*;
public class LocalReplyTest {
    @Test public void mathDigitsAndWords() {
        assertEquals("Ответ: 56.", LocalReply.reply(" Сколько будет 7 умножить на 8? ", "12:10", "19:10"));
        assertEquals("Ответ: 56.", LocalReply.reply("сколько будет семь умножить на восемь", "12:10", "19:10"));
        assertEquals("Ответ: 81.",LocalReply.reply("Сколько будет 9×9?", "12:10", "19:10"));
        assertEquals("Ответ: -2.", LocalReply.reply("посчитай 3 минус 5", "12:10", "19:10"));
    }
    @Test public void timeOnlyLocal() {
        assertEquals("Сейчас 12:10.", LocalReply.reply("Который сейчас час?", "12:10", "19:10"));
        assertEquals("Сейчас 12:10.", LocalReply.reply("Сколько сейчас времени?", "12:10", "19:10"));
    }
    @Test public void clockVariantsAndWeather() {
        assertEquals("Сейчас 12:10.", LocalReply.reply("Подскажи, какое время?", "12:10", "19:10"));
        assertEquals("Сейчас 12:10.", LocalReply.reply("Который час?", "12:10", "19:10"));
        assertEquals("Сейчас 12:10.", LocalReply.reply("Сколько времени сейчас?", "12:10", "19:10"));
        assertEquals("В Москве сейчас 19:10.", LocalReply.reply("Сколько сейчас времени в Москве?", "12:10", "19:10"));
        assertEquals("В Москве сейчас 19:10.", LocalReply.reply("Текущее время по московскому времени", "12:10", "19:10"));
        assertEquals("Модуль погоды пока не подключён.", LocalReply.reply("Какая завтра погода в Москве?", "12:10", "19:10"));
        assertEquals("Эту команду я пока не умею выполнять.", LocalReply.reply("Сколько времени в Томске?", "12:10", "19:10"));
    }
    @Test public void rejectsUnknownAndPartial() {
        assertEquals("Эту команду я пока не умею выполнять.", LocalReply.reply("Сколько будет на 8?", "12:10", "19:10"));
        assertEquals("Эту команду я пока не умею выполнять.", LocalReply.reply("Напомни завтра позвонить Андрею.", "12:10", "19:10"));
        assertEquals("Не расслышала вопрос. Повтори, пожалуйста.", LocalReply.reply("", "12:10", "19:10"));
    }
    @Test public void divideSafe() {
        assertEquals("На ноль делить нельзя.", LocalReply.reply("посчитай 7 разделить на 0", "12:10", "19:10"));
        assertEquals("Ответ: 2,50.", LocalReply.reply("посчитай пять разделить на два", "12:10", "19:10"));
    }
}
