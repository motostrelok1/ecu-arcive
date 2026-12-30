package com.honorassistant.audiolab;

import java.io.IOException;
import java.util.List;

/** Exact local commands only. Replay is speech of stored text, never re-execution. */
final class DialogRouter {
    static final class Reply {
        final String text; final ConversationStore.Turn turn; final boolean closeSession; final int resumeFrom;
        Reply(String text,ConversationStore.Turn turn,boolean close){this(text,turn,close,0);}
        Reply(String text,ConversationStore.Turn turn,boolean close,int resume){this.text=text;this.turn=turn;closeSession=close;resumeFrom=resume;}
    }
    private final ConversationStore memory;
    DialogRouter(ConversationStore store){memory=store;}
    private static Reply say(String s){return new Reply(s,null,false);}
    private static String argument(String normalized,String prefix){return normalized.equals(prefix)?"":normalized.substring(prefix.length()).trim();}
    private String list(List<ConversationStore.Topic> hits){
        if(hits.isEmpty())return "Не нашла подходящих бесед.";
        StringBuilder b=new StringBuilder();int count=0;
        for(ConversationStore.Topic t:hits){if(count++>=5)break;if(b.length()>0)b.append(". ");b.append(t.title);}
        return "Беседы: "+b+".";
    }
    private ConversationStore.Topic resolve(String name,List<ConversationStore.Topic> hits){
        ConversationStore.Topic exact=null;
        for(ConversationStore.Topic t:hits)if(ConversationStore.normal(t.title).equals(name)){if(exact!=null)return null;exact=t;}
        if(exact!=null)return exact;
        ConversationStore.Topic byTitle=null;
        for(ConversationStore.Topic t:hits)if(ConversationStore.matches(name,t.title)){
            if(byTitle!=null)return null;byTitle=t;
        }
        return byTitle!=null?byTitle:hits.size()==1?hits.get(0):null;
    }
    private Reply replay(ConversationStore.Turn t,boolean resume)throws IOException{
        if(t==null)return say(resume?"Нет сохранённого прерванного ответа.":"Нет сохранённого ответа.");
        int from=resume?t.resumeIndex:0;
        ConversationStore.Turn pending=memory.update(t,ConversationStore.PENDING,from);
        return new Reply(t.answer,pending,false,from);
    }
    Reply route(String raw,String time,String moscow)throws IOException{
        String n=ConversationStore.normal(raw);
        if(n.startsWith("алиса "))n=n.substring(6).trim();
        String clean=raw.replaceFirst("(?iu)^\\s*алиса[ ,.!?]+","").trim();
        if(n.isEmpty()||n.equals("алиса"))return say("Не расслышала вопрос. Повтори, пожалуйста.");
        if(n.matches("стоп|стоп диалог|заверши беседу|закончи беседу|хватит|до свидания"))
            return new Reply("Хорошо, возвращаюсь в режим ожидания.",null,true);
        if(n.matches("повтори|повтори ответ|повтори последний ответ|повтори предыдущий ответ"))return replay(memory.last(false),false);
        if(n.matches("продолжи|продолжи ответ|продолжи прерванный ответ|повтори прерванный ответ"))return replay(memory.last(true),true);
        for(String prefix:List.of("повтори что говорил про","повтори что говорила про","повтори ответ про","продолжи про")){
            if(n.startsWith(prefix+" ")){
                List<ConversationStore.Turn> hits=memory.findAnswers(argument(n,prefix),prefix.startsWith("продолжи"));
                if(hits.size()>1)return say("Нашла несколько ответов. Уточни вопрос или тему.");
                return replay(hits.isEmpty()?null:hits.get(0),prefix.startsWith("продолжи"));
            }
        }
        for(String prefix:List.of("создай беседу про","новая беседа про","новая тема про","начнем новую беседу про","начнем новую тему про","давай новую беседу про","давай новую тему про")){
            if(n.startsWith(prefix+" "))return say("Создана беседа «"+memory.create(argument(n,prefix)).title+"».");
        }
        // Spoken creation without mandatory "про": ASR also inserts a comma.
        for(String prefix:List.of("давай начнем новую беседу","начнем новую беседу","начни новую беседу","начни новую тему","создай новую беседу","создай новую тему","создай беседу","создай тему","новая беседа","новая тема","давай новую беседу","давай новую тему")){
            if(n.startsWith(prefix+" ")){
                String title=argument(n,prefix).replaceFirst("^(?:про |о |под названием )","");
                return say("Создана беседа «"+memory.create(title).title+"».");
            }
        }
        if(n.matches("начни новую беседу|начни новую тему|создай новую беседу|создай новую тему|новая беседа|новая тема|давай новую беседу|давай новую тему|начнем новую беседу|начнем новую тему|давай начнем новую беседу"))
            return say("Создана беседа «"+memory.create("").title+"».");
        if(n.startsWith("переименуй беседу в ")){memory.rename(argument(n,"переименуй беседу в"));return say("Беседа переименована.");}
        if(n.matches("какие у нас беседы|покажи беседы|список бесед"))return say(list(memory.search("")));
        for(String prefix:List.of("найди беседу про","найди беседу","где мы обсуждали")){
            if(n.startsWith(prefix+" "))return say(list(memory.search(argument(n,prefix))));
        }
        if(n.matches("продолжим прошлый разговор|вернись к предыдущей беседе|предыдущая беседа")){
            ConversationStore.Topic prior=memory.previous();
            if(prior==null)return say("Нет предыдущей беседы.");
            memory.switchTo(prior.id);return say("Продолжаем беседу «"+prior.title+"».");
        }
        for(String prefix:List.of("вернись к беседе про","вернись к беседе","продолжим беседу про","переключись на беседу")){
            if(n.startsWith(prefix+" ")){
                String q=argument(n,prefix);List<ConversationStore.Topic> hits=memory.search(q);
                ConversationStore.Topic target=resolve(q,hits);if(target==null)return say(list(hits));
                memory.switchTo(target.id);return say("Продолжаем беседу «"+target.title+"».");
            }
        }
        if(n.matches("напомни о чем была беседа|о чем была беседа|на чем остановились|расскажи коротко о беседе"))
            return say(memory.summary(memory.current()));
        for(String prefix:List.of("расскажи коротко про беседу о","расскажи коротко о беседе про","напомни о беседе про")){
            if(n.startsWith(prefix+" ")){
                String q=argument(n,prefix);List<ConversationStore.Topic> hits=memory.search(q);
                ConversationStore.Topic target=resolve(q,hits);return say(target==null?list(hits):memory.summary(target));
            }
        }
        String answer;
        if(n.matches("а в москве|а сколько времени в москве")){
            ConversationStore.Turn previous=memory.last(false);
            if(previous!=null && ConversationStore.normal(previous.question).matches(".*(?:час|времени|время).*"))
                answer="В Москве сейчас "+moscow+".";
            else answer="Уточни, что именно нужно узнать о Москве.";
        }else answer=n.matches("проверка прерывания|расскажи о голосовом помощнике")
            ?"Сейчас мы проверяем работу голосового помощника. Я умею слушать, распознавать речь и отвечать голосом. Можно перебить мой ответ новым вопросом. Затем попроси повторить прерванный ответ. История сохраняется только на этом телефоне."
            :LocalReply.reply(clean,time,moscow);
        return new Reply(answer,memory.record(clean,answer),false);
    }
}
