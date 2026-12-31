package com.honorassistant.audiolab;

import java.util.*;

final class ReadyReplies {
    static final List<String> ALL = List.of(
        "Да, слушаю.", "На связи.", "Приём.", "Слушаю вас.",
        "Я здесь.", "Говорите.", "Да, я здесь.", "Внимательно слушаю.",
        "Я на связи.", "Слышу вас.", "Да, говорите.", "Чем помочь?");
    private final ArrayList<String> bag = new ArrayList<>();
    private String previous;
    String next() {
        if (bag.isEmpty()) {
            bag.addAll(ALL);
            Collections.shuffle(bag);
            if (bag.get(0).equals(previous)) Collections.swap(bag,0,1);
        }
        return previous = bag.remove(0);
    }
}
