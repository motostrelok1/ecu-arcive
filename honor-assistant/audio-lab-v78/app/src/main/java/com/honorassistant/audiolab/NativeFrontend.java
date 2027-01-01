package com.honorassistant.audiolab;

final class NativeFrontend implements AutoCloseable {
    static { System.loadLibrary("mwwfrontend"); }
    private long handle = create();
    NativeFrontend() { if (handle == 0) throw new IllegalStateException("MicroFrontend init failed"); }
    int feed(short[] pcm,int offset,float[] features) {
        if (handle == 0) throw new IllegalStateException("Frontend closed");
        int n=process(handle,pcm,offset,features);
        if(n<0) throw new IllegalStateException("Frontend input failed");
        return n;
    }
    @Override public void close() { if(handle!=0) { destroy(handle); handle=0; } }
    private static native long create();
    private static native int process(long handle,short[] pcm,int offset,float[] features);
    private static native void destroy(long handle);
}
