package com.honorassistant.audiolab;

import org.junit.Test;
import static org.junit.Assert.*;

public class RussianSpeechNormalizerTest {
    @Test public void numbers() {
        check("Ответ: 81.", "Ответ: восемьдесят один.");
        check("Ответ: 56.", "Ответ: пятьдесят шесть.");
        check("Ответ: -2.", "Ответ: минус два.");
        check("0, +12, 111, 1000, 2001.", "ноль, плюс двенадцать, сто одиннадцать, одна тысяча, две тысячи один.");
        check("998001", "девятьсот девяносто восемь тысяч один");
        check("11000 и 21000", "одиннадцать тысяч и двадцать одна тысяча");
    }
    @Test public void fractions() {
        check("Ответ: 2,50.", "Ответ: две целых пятьдесят сотых.");
        check("-1,01", "минус одна целая одна сотая");
        check("0,04", "ноль целых четыре сотых");
        check("21.1", "двадцать одна целая одна десятая");
    }
    @Test public void times() {
        check("Сейчас 12:35.", "Сейчас двенадцать часов тридцать пять минут.");
        check("В Москве сейчас 21:01.", "В Москве сейчас двадцать один час одна минута.");
        check("02:22", "два часа двадцать две минуты");
        check("00:00", "ноль часов ноль минут");
        check("11:11", "одиннадцать часов одиннадцать минут");
    }
    @Test public void protectsUnsupportedAndDoesNotDoubleNormalize() {
        String original = "Honor50 v0.6.2 192.168.0.110 29.12.2026 2026-12-29 24:01 0007 1234567 81abc";
        check(original, original);
        check("Ответ: восемьдесят один.", "Ответ: восемьдесят один.");
    }
    @Test public void preservesDisplayedAnswer() {
        String answer = LocalReply.reply("Сколько будет 9 умножить на 9?", "12:10", "19:10");
        assertEquals("Ответ: 81.", answer);
        assertEquals("Ответ: восемьдесят один.", RussianSpeechNormalizer.normalize(answer));
        assertEquals("Ответ: 81.", answer);
    }
    private static void check(String input, String expected) {
        assertEquals(input, expected, RussianSpeechNormalizer.normalize(input));
    }
}
