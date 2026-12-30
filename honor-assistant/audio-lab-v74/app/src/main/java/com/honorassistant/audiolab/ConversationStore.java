package com.honorassistant.audiolab;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

/** Private, atomic local folder history. All identifiers are generated UUIDs;
 * human titles are never paths. Atomic replacement of individual metadata/turn files.
 * No audio or credentials are stored. */
final class ConversationStore {
    static final int MAX_TEXT_CHARS=1_000_000; // reject pathological input explicitly; never silently truncate
    static final String PENDING="queued", FINISHED="finished", INTERRUPTED="interrupted", FAILED="failed";
    static final class Turn {
        final String conversation,id,question,answer,status;
        final long at; final int resumeIndex;
        Turn(String c,String i,String q,String a,String s,long time,int resume){
            conversation=c;id=i;question=q;answer=a;status=s;at=time;resumeIndex=Math.max(0,resume);
        }
        Turn status(String s,int resume){return new Turn(conversation,id,question,answer,s,at,resume);}
    }
    static final class Topic {
        final String id; String title; final long created; final List<Turn> turns=new ArrayList<>();
        Topic(String i,String t,long c){id=i;title=t;created=c;}
    }
    private final Path root;
    private final LinkedHashMap<String,Topic> topics=new LinkedHashMap<>();
    private String active,previous;
    ConversationStore(File dir) throws IOException {
        root=dir.toPath();Files.createDirectories(root);
        try(var dirs=Files.list(root)){
            for(Path path:dirs.filter(Files::isDirectory).sorted().collect(Collectors.toList())){
                String id=path.getFileName().toString();
                if(!safeId(id)||!Files.isRegularFile(path.resolve("meta.properties")))continue;
                Properties meta=read(path.resolve("meta.properties"));
                Topic topic=new Topic(id,meta.getProperty("title","Беседа"),parse(meta.getProperty("created")));
                try(var files=Files.list(path)){
                    for(Path file:files.filter(f->f.getFileName().toString().startsWith("turn-")&&f.getFileName().toString().endsWith(".properties")).collect(Collectors.toList())){
                        Properties p=read(file);String tid=p.getProperty("id","");
                        if(!safeId(tid)||!file.getFileName().toString().equals("turn-"+tid+".properties"))continue;
                        Turn t=new Turn(id,tid,p.getProperty("question",""),p.getProperty("answer",""),p.getProperty("status",FAILED),parse(p.getProperty("at")),(int)parse(p.getProperty("resumeIndex")));
                        // A process killed while speech was queued cannot prove completion.
                        if(PENDING.equals(t.status)){t=t.status(INTERRUPTED,t.resumeIndex);writeTurn(t);}
                        topic.turns.add(t);
                    }
                }
                topic.turns.sort(Comparator.comparingLong((Turn t)->t.at).thenComparing(t->t.id));topics.put(id,topic);
            }
        }
        if(Files.isRegularFile(root.resolve("active.properties"))){
            Properties pointer=read(root.resolve("active.properties"));
            active=pointer.getProperty("id","");
            previous=pointer.getProperty("previous","");
        }
        if(!topics.containsKey(active)){
            if(topics.isEmpty())create("Основная беседа");
            else switchTo(topics.values().iterator().next().id);
        }
    }
    private static boolean safeId(String id){try{return UUID.fromString(id).toString().equals(id);}catch(Exception e){return false;}}
    private static long parse(String s){try{return Long.parseLong(s);}catch(Exception e){return 0;}}
    private static Properties read(Path p)throws IOException{Properties x=new Properties();try(InputStream in=Files.newInputStream(p)){x.load(in);}return x;}
    private static void atomic(Path p,Properties props)throws IOException{
        Path temp=Files.createTempFile(p.getParent(),".write-",".tmp");
        try{
            try(FileOutputStream out=new FileOutputStream(temp.toFile())){props.store(out,null);out.getFD().sync();}
            try{Files.move(temp,p,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException e){Files.move(temp,p,StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(temp);}
    }
    private void meta(Topic t)throws IOException{Properties p=new Properties();p.setProperty("title",t.title);p.setProperty("created",Long.toString(t.created));atomic(root.resolve(t.id).resolve("meta.properties"),p);}
    private void writeTurn(Turn t)throws IOException{
        Properties p=new Properties();p.setProperty("id",t.id);p.setProperty("question",t.question);p.setProperty("answer",t.answer);p.setProperty("status",t.status);p.setProperty("at",Long.toString(t.at));p.setProperty("resumeIndex",Integer.toString(t.resumeIndex));atomic(root.resolve(t.conversation).resolve("turn-"+t.id+".properties"),p);
    }
    private static String trim(String s,int max){s=s==null?"":s.strip();return s.length()>max?s.substring(0,max):s;}
    static String normal(String s){return (s==null?"":s.toLowerCase(new Locale("ru")).replace('ё','е')).replaceAll("[^\\p{L}\\p{N}]+"," ").trim();}
    synchronized Topic current(){return topics.get(active);}
    synchronized Topic create(String title)throws IOException{
        String name=title==null?"":title.strip();if(name.length()>200)throw new IOException("Слишком длинное название");if(name.isEmpty())name="Новая беседа "+(topics.size()+1);
        Topic t=new Topic(UUID.randomUUID().toString(),name,System.currentTimeMillis());
        Files.createDirectory(root.resolve(t.id));meta(t);topics.put(t.id,t);switchTo(t.id);return t;
    }
    synchronized void switchTo(String id)throws IOException{
        if(!topics.containsKey(id))throw new IOException("Неизвестная беседа");
        String prior=Objects.equals(id,active)?previous:active;
        Properties p=new Properties();p.setProperty("id",id);
        if(topics.containsKey(prior))p.setProperty("previous",prior);
        atomic(root.resolve("active.properties"),p);active=id;previous=prior;
    }
    synchronized Topic previous(){return topics.get(previous);}
    synchronized void rename(String name)throws IOException{
        Topic t=current();String n=name==null?"":name.strip();if(n.length()>200)throw new IOException("Слишком длинное название");if(n.isEmpty())throw new IOException("Пустое название");String old=t.title;t.title=n;
        try{meta(t);}catch(IOException e){t.title=old;throw e;}
    }
    synchronized Turn record(String question,String answer)throws IOException{
        Topic t=current();
        if(question==null || answer==null || question.length()>MAX_TEXT_CHARS || answer.length()>MAX_TEXT_CHARS)
            throw new IOException("Слишком длинная запись");
        Turn item=new Turn(t.id,UUID.randomUUID().toString(),question,answer,PENDING,System.currentTimeMillis(),0);
        writeTurn(item);t.turns.add(item);return item;
    }
    synchronized Turn update(Turn t,String status)throws IOException{
        return update(t,status,t.resumeIndex);
    }
    synchronized Turn update(Turn t,String status,int resumeIndex)throws IOException{
        if(!List.of(PENDING,FINISHED,INTERRUPTED,FAILED).contains(status))throw new IllegalArgumentException("status");
        Topic topic=topics.get(t.conversation);if(topic==null)throw new IOException("Нет беседы");
        for(int i=0;i<topic.turns.size();i++)if(topic.turns.get(i).id.equals(t.id)){
            Turn updated=topic.turns.get(i).status(status,resumeIndex);writeTurn(updated);topic.turns.set(i,updated);return updated;
        }
        throw new IOException("Нет реплики");
    }
    synchronized Turn last(boolean interrupted){
        List<Turn> turns=current().turns;
        for(int i=turns.size()-1;i>=0;i--){Turn t=turns.get(i);if(!t.answer.isBlank()&&(!interrupted||INTERRUPTED.equals(t.status)))return t;}
        return null;
    }
    // Lightweight lexical matching, not a semantic model. Preserve numeric words
    // and use a small set of domain aliases + conservative Russian endings.
    private static String stem(String w) {
        if(w.startsWith("умнож")||w.equals("произведение"))return "умнож";
        if(w.startsWith("сложен")||w.startsWith("сложит")||w.equals("плюс")||w.equals("сумма"))return "слож";
        if(w.startsWith("вычит")||w.startsWith("вычест")||w.equals("минус")||w.equals("разность"))return "вычит";
        if(w.startsWith("раздел")||w.startsWith("делен")||w.startsWith("делит")||w.equals("частное"))return "делен";
        if(w.length()<5)return w;
        for(String suffix:List.of("иями","ями","ами","ого","ему","ому","ыми","ими","иях","ие","ия","ей","ов","ах","ях","ом","ем","ой","ый","ая","ую","ое","ее","ам","ям","а","я","у","ю","ы","и","е","о"))
            if(w.endsWith(suffix)&&w.length()-suffix.length()>=4)return w.substring(0,w.length()-suffix.length());
        return w;
    }
    private static List<String> tokens(String text) {
        String normalized=normal(RussianSpeechNormalizer.normalize(text==null?"":text));
        if(normalized.isEmpty())return List.of();
        List<String> out=new ArrayList<>();
        for(String word:normalized.split(" "))if(!word.isEmpty())out.add(stem(word));
        return out;
    }
    static boolean matches(String query,String hay) {
        List<String> q=tokens(query),h=tokens(hay);
        for(String w:q) {
            if(h.contains(w))continue;
            // Prefix fallback for inflected long words, not bare short fragments.
            if(w.length()<4 || h.stream().noneMatch(v->v.length()>=4 &&
                (v.startsWith(w)||w.startsWith(v)) && Math.abs(v.length()-w.length())<=3))return false;
        }
        return true;
    }
    synchronized List<Topic> search(String query){
        ArrayList<Topic> matches=new ArrayList<>();for(Topic t:topics.values()){
            boolean hit=matches(query,t.title);
            if(!hit)for(Turn turn:t.turns)if(matches(query,turn.question+" "+turn.answer)){hit=true;break;}
            if(hit)matches.add(t);
        }
        matches.sort(Comparator.comparingLong((Topic t)->t.turns.isEmpty()?t.created:t.turns.get(t.turns.size()-1).at).reversed());
        return matches;
    }
    synchronized List<Turn> findAnswers(String query){return findAnswers(query,false);}
    synchronized List<Turn> findAnswers(String query,boolean interrupted){
        ArrayList<Turn> local=new ArrayList<>(), other=new ArrayList<>();
        for(Topic topic:topics.values())for(Turn t:topic.turns)
            if(!t.answer.isBlank()&&(!interrupted||INTERRUPTED.equals(t.status))&&matches(query,t.question+" "+t.answer))
                (topic.id.equals(active)?local:other).add(t);
        List<Turn> out=local.isEmpty()?other:local;
        out.sort(Comparator.comparingLong((Turn t)->t.at).reversed());
        return out;
    }
    private static String sentence(String text, int max) {
        String stripped=text.strip().replaceFirst("(?iu)^ответ\\s*:\\s*","").replaceAll("[.!?…]+$","");
        if(stripped.length()>max) {
            int end=stripped.lastIndexOf(' ',max);
            stripped=stripped.substring(0,end>0?end:max)+"…";
        }
        return stripped;
    }
    synchronized String summary(Topic topic){
        if(topic.turns.isEmpty())return "В беседе «"+topic.title+"» пока нет вопросов.";
        StringBuilder s=new StringBuilder("В беседе «").append(topic.title).append("» сохранено вопросов: ").append(topic.turns.size()).append(". ");
        int i=Math.max(0,topic.turns.size()-3);
        s.append(i>0?"Последние обсуждения: ":"Мы обсуждали следующее: ");
        for(;i<topic.turns.size();i++){
            Turn t=topic.turns.get(i);
            String q=sentence(t.question,180).replaceFirst("(?iu)^(?:сколько будет|посчитай)\\s+",""),a=sentence(t.answer,200);
            if(!q.isBlank())s.append(q).append(" — ");
            s.append(a.isBlank()?"ответ не сохранился":a).append(". ");
        }
        return s.toString().strip();
    }
    synchronized List<Topic> allTopics(){return new ArrayList<>(topics.values());}
}
