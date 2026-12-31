package com.honorassistant.audiolab;
import android.content.Context;
import java.io.*;
import java.nio.*;
import java.security.MessageDigest;
import java.util.Locale;

final class ModelSpec {
    static final String ALISA_SHA="481cf6c180d3b5cbebfa6af47b4f9544c631d05b73cecf51fb8363ab7d143f38";
    static final String JARVIS_SHA="21a7976add39ee24ec96c63d96b7aaa18e24d1d9824b963e451da8feb4b78b77";
    static final int MAX=2*1024*1024;
    final String name,sha; final byte[] bytes; final double cutoff; final int window;
    private ModelSpec(String name,String sha,byte[] bytes,double cutoff,int window) {
        this.name=name;this.sha=sha;this.bytes=bytes;this.cutoff=cutoff;this.window=window;
    }
    static byte[] read(InputStream in) throws IOException {
        if(in==null) throw new IOException("File unavailable");
        try(InputStream source=in; ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] b=new byte[8192]; int n;
            while((n=source.read(b))!=-1) { if(out.size()+n>MAX) throw new IOException("Model too large");out.write(b,0,n); }
            return out.toByteArray();
        }
    }
    static String hash(byte[] bytes) throws Exception {
        StringBuilder s=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))s.append(String.format(Locale.ROOT,"%02x",b&255));
        return s.toString();
    }
    static File local(Context c) { return new File(c.getFilesDir(),"alisa.tflite"); }
    static void importAlisa(Context c,InputStream in) throws Exception {
        byte[] b=read(in);
        if(!ALISA_SHA.equals(hash(b))) throw new IOException("Не та версия модели Алиса (SHA256 не совпал)");
        android.util.AtomicFile f=new android.util.AtomicFile(local(c));
        FileOutputStream o=f.startWrite();
        try {o.write(b);f.finishWrite(o);} catch(IOException|RuntimeException e){f.failWrite(o);throw e;}
    }
    static ModelSpec load(Context c,boolean alisa) throws Exception {
        byte[] bytes=alisa?read(new FileInputStream(local(c))):read(c.getAssets().open("generated/hey_jarvis.tflite"));
        String expected=alisa?ALISA_SHA:JARVIS_SHA;
        if(!expected.equals(hash(bytes))) throw new IOException("Model SHA256 mismatch");
        return new ModelSpec(alisa?"Алиса":"Hey Jarvis",expected,bytes,alisa?.9:.97,alisa?10:5);
    }
    ByteBuffer direct() {
        ByteBuffer b=ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder()); b.put(bytes);b.rewind();return b;
    }
}
