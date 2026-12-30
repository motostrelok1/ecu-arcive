package com.honorassistant.mwwlab;
import java.nio.*;
import org.tensorflow.lite.*;

final class Detector implements AutoCloseable {
    private final ByteBuffer model,input,output;
    private final Interpreter interpreter;
    private final NativeFrontend frontend;
    private final Gate gate; double current;
    private final int stride;
    private final float inScale,outScale;
    private final int inZero,outZero;
    private final boolean unsigned;
    private final float[] features=new float[40];
    private int count;
    long inferences;
    double peakProbability,peakWindow,average;
    Detector(ModelSpec spec) {
        model=spec.direct();
        Interpreter i=new Interpreter(model,new Interpreter.Options().setNumThreads(1));
        NativeFrontend f=null;
        try {
            i.allocateTensors();
            if(i.getInputTensorCount()!=1||i.getOutputTensorCount()!=1)throw new IllegalArgumentException("Expected single input/output");
            Tensor ti=i.getInputTensor(0),to=i.getOutputTensor(0);
            int[] shape=ti.shape(),os=to.shape();
            if(shape.length!=3||shape[0]!=1||shape[1]<1||shape[1]>20||shape[2]!=40||ti.dataType()!=DataType.INT8||
               os.length!=2||os[0]!=1||os[1]!=1||(to.dataType()!=DataType.UINT8&&to.dataType()!=DataType.INT8))
                throw new IllegalArgumentException("Unexpected model tensor shape/type");
            stride=shape[1];unsigned=to.dataType()==DataType.UINT8;
            inScale=ti.quantizationParams().getScale(); inZero=ti.quantizationParams().getZeroPoint();
            outScale=to.quantizationParams().getScale();outZero=to.quantizationParams().getZeroPoint();
            if(!(inScale>0&&outScale>0)) throw new IllegalArgumentException("Invalid tensor scales");
            input=ByteBuffer.allocateDirect(stride*40).order(ByteOrder.nativeOrder());
            output=ByteBuffer.allocateDirect(1).order(ByteOrder.nativeOrder());
            gate=new Gate(spec.cutoff,spec.window);
            f=new NativeFrontend();
            interpreter=i;frontend=f;
        } catch(RuntimeException|Error e){if(f!=null)f.close();i.close();throw e;}
    }
    boolean feed(short[] data,int offset,long audioMs){
        if(frontend.feed(data,offset,features)==0)return false;
        for(float v:features) {
            int q=(int)Math.rint(v/inScale+inZero);
            input.put((byte)Math.max(-128,Math.min(127,q)));
        }
        if(++count!=stride)return false;
        count=0;
        input.rewind();output.rewind();
        interpreter.run(input,output);input.clear();
        int raw=unsigned?output.get(0)&255:output.get(0);
        double p=(raw-outZero)*(double)outScale;
        current=p;inferences++;peakProbability=Math.max(peakProbability,p);
        boolean hit=gate.update(p,audioMs);average=gate.average;peakWindow=gate.peak;
        return hit;
    }
    @Override public void close(){try{frontend.close();}finally{interpreter.close();}}
}
