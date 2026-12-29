package com.honorassistant.audiolab;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A deliberately small stateless local allowlist, no network or device mutations. */
final class LocalReply {
    private static final String N = "(\\d{1,3}|ноль|один|одна|два|две|три|четыре|пять|шесть|семь|восемь|девять|десять)";
    private static final Pattern CALC = Pattern.compile("^(?:сколько будет |посчитай )?" + N +
        " (умножить на|плюс|минус|разделить на|делить на) " + N + "$");
    static String reply(String text, String time) {
        String s = text == null ? "" : text.trim().toLowerCase(new Locale("ru")).replace('ё','е')
            .replaceAll("[.!?,…]+$", "").trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) return "Не расслышала вопрос. Повтори, пожалуйста.";
        if (s.matches("(?:который (?:сейчас )?час|сколько (?:сейчас )?времени|какое сейчас время)"))
            return "Сейчас " + time + ".";
        Matcher m = CALC.matcher(s);
        if (!m.matches()) return "Эту команду я пока не умею выполнять.";
        int a = number(m.group(1)), b = number(m.group(3));
        switch (m.group(2)) {
            case "умножить на": return "Ответ: " + (a*b) + ".";
            case "плюс": return "Ответ: " + (a+b) + ".";
            case "минус": return "Ответ: " + (a-b) + ".";
            default:
                if (b == 0) return "На ноль делить нельзя.";
                if (a % b == 0) return "Ответ: " + (a/b) + ".";
                return "Ответ: " + String.format(Locale.US, "%.2f", (double)a/b).replace('.',',') + ".";
        }
    }
    private static int number(String s) {
        switch (s) {
            case "ноль": return 0;
            case "один": case "одна": return 1;
            case "два": case "две": return 2;
            case "три": return 3;
            case "четыре": return 4;
            case "пять": return 5;
            case "шесть": return 6;
            case "семь": return 7;
            case "восемь": return 8;
            case "девять": return 9;
            case "десять": return 10;
            default: return Integer.parseInt(s);
        }
    }
}
