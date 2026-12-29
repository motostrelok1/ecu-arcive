package com.honorassistant.audiolab;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Local lexical normalization for the current arithmetic/clock replies.
 * It never changes the displayed answer. Unsupported multi-part numeric tokens,
 * dates, version numbers and embedded identifiers are deliberately left intact. */
final class RussianSpeechNormalizer {
    private static final Pattern TOKEN = Pattern.compile(
        "(?<![\\p{L}\\p{N}_./:+\\-−])([+\\-−]?\\d+(?:[.,:/\\-]\\d+)*)(?![\\p{L}\\p{N}_/:+\\-−]|[.,]\\d)");
    private static final Pattern TIME = Pattern.compile("(\\d{1,2}):(\\d{2})");
    private static final Pattern NUMBER = Pattern.compile("([+\\-−]?)(0|[1-9]\\d{0,5})(?:[,.](\\d{1,2}))?");
    private static final String[] SMALL = {"", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять",
        "десять", "одиннадцать", "двенадцать", "тринадцать", "четырнадцать", "пятнадцать", "шестнадцать",
        "семнадцать", "восемнадцать", "девятнадцать"};
    private static final String[] TENS = {"", "", "двадцать", "тридцать", "сорок", "пятьдесят", "шестьдесят",
        "семьдесят", "восемьдесят", "девяносто"};
    private static final String[] HUNDREDS = {"", "сто", "двести", "триста", "четыреста", "пятьсот",
        "шестьсот", "семьсот", "восемьсот", "девятьсот"};

    private RussianSpeechNormalizer() {}

    static String normalize(String text) {
        Matcher m = TOKEN.matcher(text);
        StringBuffer out = new StringBuffer();
        while (m.find()) m.appendReplacement(out, Matcher.quoteReplacement(token(m.group(1))));
        return m.appendTail(out).toString();
    }

    private static String token(String original) {
        Matcher time = TIME.matcher(original);
        if (time.matches()) {
            int h = Integer.parseInt(time.group(1)), min = Integer.parseInt(time.group(2));
            if (h <= 23 && min <= 59) return cardinal(h, false) + " " + form(h, "час", "часа", "часов")
                + " " + cardinal(min, true) + " " + form(min, "минута", "минуты", "минут");
            return original;
        }
        Matcher number = NUMBER.matcher(original);
        if (!number.matches()) return original;
        int n = Integer.parseInt(number.group(2));
        String sign = number.group(1).isEmpty() ? "" : number.group(1).equals("+") ? "плюс " : "минус ";
        String fraction = number.group(3);
        if (fraction == null) return sign + cardinal(n, false);
        int f = Integer.parseInt(fraction);
        String whole = form(n, "целая", "целых", "целых");
        String part = fraction.length() == 1 ? form(f, "десятая", "десятых", "десятых")
            : form(f, "сотая", "сотых", "сотых");
        return sign + cardinal(n, true) + " " + whole + " " + cardinal(f, true) + " " + part;
    }

    private static String form(int n, String one, String few, String many) {
        int last = n % 10, lastTwo = n % 100;
        if (lastTwo >= 11 && lastTwo <= 14) return many;
        return last == 1 ? one : last >= 2 && last <= 4 ? few : many;
    }

    private static String cardinal(int n, boolean feminine) {
        if (n == 0) return "ноль";
        StringBuilder out = new StringBuilder();
        if (n >= 1000) {
            int k = n / 1000;
            appendGroup(out, k, true);
            append(out, form(k, "тысяча", "тысячи", "тысяч"));
        }
        appendGroup(out, n % 1000, feminine);
        return out.toString();
    }

    private static void appendGroup(StringBuilder out, int n, boolean feminine) {
        append(out, HUNDREDS[n / 100]);
        n %= 100;
        if (n >= 20) {
            append(out, TENS[n / 10]);
            n %= 10;
        }
        append(out, feminine && n == 1 ? "одна" : feminine && n == 2 ? "две" : SMALL[n]);
    }

    private static void append(StringBuilder out, String s) {
        if (s.isEmpty()) return;
        if (out.length() > 0) out.append(' ');
        out.append(s);
    }
}
