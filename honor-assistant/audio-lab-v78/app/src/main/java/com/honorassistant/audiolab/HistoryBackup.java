package com.honorassistant.audiolab;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.util.regex.Pattern;

/** User-selected, offline ZIP. No keys, raw audio or arbitrary paths.
 * Archive contains the atomic source files plus readable JSONL/metadata.
 * Import validates before merging new topic IDs; never replaces saved topics. */
final class HistoryBackup {
    private static final String UUID_PATTERN="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern SOURCE=Pattern.compile("conversations/("+UUID_PATTERN+")/(meta\\.properties|turn-("+UUID_PATTERN+")\\.properties)");
    private static final Pattern READABLE=Pattern.compile("readable/"+UUID_PATTERN+"/(?:history\\.jsonl|metadata\\.json|summary\\.md)");
    private static final long MAX_TOTAL=256L*1024*1024, MAX_ENTRY=16L*1024*1024;
    private static final int MAX_FILES=200_000;
    private static void write(ZipOutputStream z,String name,String text)throws IOException{
        z.putNextEntry(new ZipEntry(name)); z.write(text.getBytes(StandardCharsets.UTF_8));z.closeEntry();
    }
    private static void copy(ZipOutputStream z,String name,Path path)throws IOException{
        z.putNextEntry(new ZipEntry(name));Files.copy(path,z);z.closeEntry();
    }
    private static String quote(String s){
        StringBuilder out=new StringBuilder("\"");
        for(int i=0;i<s.length();i++){
            char c=s.charAt(i);
            switch(c){
                case '"':out.append("\\\"");break;
                case '\\':out.append("\\\\");break;
                case '\n':out.append("\\n");break;
                case '\r':out.append("\\r");break;
                case '\t':out.append("\\t");break;
                default:if(c<32)out.append(String.format(Locale.ROOT,"\\u%04x",(int)c));else out.append(c);
            }
        }
        return out.append('"').toString();
    }
    static int exportTo(Path root,OutputStream output)throws IOException{
        if(!Files.isDirectory(root))throw new IOException("Нет сохранённых бесед");
        ConversationStore store=new ConversationStore(root.toFile());
        int count=0;
        try(ZipOutputStream z=new ZipOutputStream(output)){
            write(z,"format.txt","HonorAssistant conversations 1\n");
            for(var t:store.allTopics()){
                String src="conversations/"+t.id+"/",pretty="readable/"+t.id+"/";
                copy(z,src+"meta.properties",root.resolve(t.id).resolve("meta.properties"));
                write(z,pretty+"metadata.json","{\"id\":"+quote(t.id)+",\"title\":"+quote(t.title)+",\"created_ms\":"+t.created+"}\n");
                write(z,pretty+"summary.md",store.summary(t)+"\n");
                for(var turn:t.turns)
                    copy(z,src+"turn-"+turn.id+".properties",root.resolve(t.id).resolve("turn-"+turn.id+".properties"));
                // Streaming JSONL: no concatenated copy of the whole conversation.
                z.putNextEntry(new ZipEntry(pretty+"history.jsonl"));
                for(var turn:t.turns){
                    String line="{\"id\":"+quote(turn.id)+",\"question\":"+quote(turn.question)+",\"answer\":"+quote(turn.answer)+
                        ",\"timestamp_ms\":"+turn.at+",\"status\":"+quote(turn.status)+",\"resume_index\":"+turn.resumeIndex+"}\n";
                    z.write(line.getBytes(StandardCharsets.UTF_8));
                }
                z.closeEntry();count++;
            }
        }
        return count;
    }
    static final class ImportResult {
        final int added,skipped;
        ImportResult(int a,int s){added=a;skipped=s;}
    }
    private static void delete(Path p)throws IOException{
        if(!Files.exists(p))return;
        try(var walk=Files.walk(p)){for(Path f:walk.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(f);}
    }
    private static Properties properties(Path path)throws IOException{
        Properties p=new Properties();try(InputStream in=Files.newInputStream(path)){p.load(in);}return p;
    }
    private static void validate(Path stage)throws IOException{
        try(var ds=Files.list(stage)){
            for(Path d:ds.toArray(Path[]::new)){
                if(!Files.isDirectory(d)||!Files.isRegularFile(d.resolve("meta.properties")))throw new IOException("Нет метаданных беседы");
                Properties meta=properties(d.resolve("meta.properties"));
                if(meta.getProperty("title","").isBlank()||meta.getProperty("created")==null)throw new IOException("Нет названия/даты");
                try{Long.parseLong(meta.getProperty("created"));}catch(NumberFormatException e){throw new IOException("Дата",e);}
                try(var fs=Files.list(d)){
                    for(Path f:fs.filter(x->!x.getFileName().toString().equals("meta.properties")).toArray(Path[]::new)){
                        Properties p=properties(f);
                        String id=p.getProperty("id","");
                        String q=p.getProperty("question"),a=p.getProperty("answer");
                        if(!f.getFileName().toString().equals("turn-"+id+".properties")||q==null||a==null||
                            q.length()>ConversationStore.MAX_TEXT_CHARS||a.length()>ConversationStore.MAX_TEXT_CHARS||
                            !List.of(ConversationStore.PENDING,ConversationStore.FINISHED,ConversationStore.INTERRUPTED,ConversationStore.FAILED).contains(p.getProperty("status","")))
                            throw new IOException("Неверная реплика");
                        try{Long.parseLong(p.getProperty("at"));if(Integer.parseInt(p.getProperty("resumeIndex"))<0)throw new NumberFormatException();}
                        catch(RuntimeException e){throw new IOException("Неверное время/позиция",e);}
                    }
                }
            }
        }
    }
    static ImportResult importFrom(Path root,InputStream input)throws IOException{
        Files.createDirectories(root.toAbsolutePath().getParent());
        Path stage=Files.createTempDirectory(root.toAbsolutePath().getParent(),".history-import-");
        List<Path> moved=new ArrayList<>();
        Set<String> entries=new HashSet<>(); boolean signature=false;long total=0;
        int added=0,skipped=0;
        try{
            try(ZipInputStream z=new ZipInputStream(input)){
                byte[] buf=new byte[8192];
                for(ZipEntry e;(e=z.getNextEntry())!=null;){
                    String name=e.getName();
                    if(e.isDirectory()||!entries.add(name)||entries.size()>MAX_FILES)throw new IOException("Неверный архив");
                    var m=SOURCE.matcher(name);boolean source=m.matches();
                    if(!source&&!READABLE.matcher(name).matches()&&!name.equals("format.txt"))throw new IOException("Неподдерживаемый путь");
                    Path to=source?stage.resolve(m.group(1)).resolve(m.group(2)):null;
                    if(source)Files.createDirectories(to.getParent());
                    ByteArrayOutputStream sign=name.equals("format.txt")?new ByteArrayOutputStream():null;
                    long size=0;
                    try(OutputStream out=source?Files.newOutputStream(to,StandardOpenOption.CREATE_NEW):sign!=null?sign:OutputStream.nullOutputStream()){
                        for(int n;(n=z.read(buf))!=-1;){
                            size+=n;total+=n;
                            // A readable JSONL can be larger than one source record.
                            if(total>MAX_TOTAL||size>(source?MAX_ENTRY:sign!=null?128:MAX_TOTAL))throw new IOException("Архив слишком большой");
                            out.write(buf,0,n);
                        }
                    }
                    if(sign!=null)signature=sign.toString(StandardCharsets.UTF_8).equals("HonorAssistant conversations 1\n");
                    z.closeEntry();
                }
            }
            if(!signature)throw new IOException("Неизвестный формат архива");
            validate(stage);
            Files.createDirectories(root);
            try(var dirs=Files.list(stage)){
                for(Path d:dirs.sorted().toArray(Path[]::new)){
                    Path target=root.resolve(d.getFileName());
                    if(Files.exists(target)){skipped++;continue;}
                    Files.move(d,target);moved.add(target);added++;
                }
            }
            // Current topic pointer remains local; new histories appear in the list.
            return new ImportResult(added,skipped);
        }catch(IOException|RuntimeException e){
            for(Path d:moved)try{Files.move(d,stage.resolve(d.getFileName()));}catch(IOException rollback){e.addSuppressed(rollback);}
            throw e;
        }finally{delete(stage);}
    }
}
