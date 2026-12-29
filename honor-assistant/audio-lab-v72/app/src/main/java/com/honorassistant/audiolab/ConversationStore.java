package com.honorassistant.audiolab;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

/** Private, bounded local folder history. All identifiers are generated UUIDs;
 * human titles are never paths. Atomic replacement of individual metadata/turn files.
 * No audio or credentials are stored. */
final class ConversationStore {
    static final int MAX_CONVERSATIONS=100, MAX_TURNS=500;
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
            for(Path path:dirs.filter(Files::isDirectory).sorted().limit(MAX_CONVERSATIONS).collect(Collectors.toList())){
                String id=path.getFileName().toString();
                if(!safeId(id)||!Files.isRegularFile(path.resolve("meta.properties")))continue;
                Properties meta=read(path.resolve("meta.properties"));
                Topic topic=new Topic(id,meta.getProperty("title","Беседа"),parse(meta.getProperty("created")));
                try(var files=Files.list(path)){
                    for(Path file:files.filter(f->f.getFileName().toString().startsWith("turn-")&&f.getFileName().toString().endsWith(".properties")).limit(MAX_TURNS).collect(Collectors.toList())){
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
        if(topics.size()>=MAX_CONVERSATIONS)throw new IOException("Лимит бесед");
        String name=trim(title,80);if(name.isEmpty())name="Новая беседа "+(topics.size()+1);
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
        Topic t=current();String n=trim(name,80);if(n.isEmpty())throw new IOException("Пустое название");String old=t.title;t.title=n;
        try{meta(t);}catch(IOException e){t.title=old;throw e;}
    }
    synchronized Turn record(String question,String answer)throws IOException{
        Topic t=current();if(t.turns.size()>=MAX_TURNS)throw new IOException("Лимит реплик");
        Turn item=new Turn(t.id,UUID.randomUUID().toString(),trim(question,2000),trim(answer,1000),PENDING,System.currentTimeMillis(),0);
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
    private static boolean matches(String query,String hay){
        String q=normal(query),h=normal(hay);if(q.isEmpty())return true;
        for(String w:q.split(" "))if(!h.contains(w))return false;return true;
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
    synchronized List<Turn> findAnswers(String query){
        ArrayList<Turn> out=new ArrayList<>();for(Turn t:current().turns)if(matches(query,t.question+" "+t.answer))out.add(t);Collections.reverse(out);return out;
    }
    synchronized String summary(Topic topic){
        if(topic.turns.isEmpty())return "В беседе «"+topic.title+"» пока нет вопросов.";
        StringBuilder s=new StringBuilder("Беседа «").append(topic.title).append("». Всего вопросов: ").append(topic.turns.size()).append(". Последние обсуждения. ");
        int i=Math.max(0,topic.turns.size()-3);
        for(;i<topic.turns.size();i++){Turn t=topic.turns.get(i);s.append("Вопрос: ").append(trim(t.question,140)).append(". Ответ: ").append(trim(t.answer,130)).append(". ");}
        return trim(s.toString(),950);
    }
}
