package nl.fiechtor.agent;

import java.io.*;
import java.util.*;

/** Compact MFCC template for one recorded wake-phrase example. Only quantized features are stored. */
final class WakeTemplate {
    static final int MAX_FRAMES=260, MIN_FRAMES=12, VERSION=1;
    final float[][] features;
    final int sampleCount;
    WakeTemplate(float[][] features,int sampleCount){
        if(features==null||features.length<MIN_FRAMES||features.length>MAX_FRAMES)throw new IllegalArgumentException("Recording length is out of range.");
        this.features=features;this.sampleCount=Math.max(0,sampleCount);
    }
    static WakeTemplate fromPcm(short[] pcm){
        int[] bounds=AudioFeatures.activeBounds(pcm);
        if(bounds==null)throw new IllegalArgumentException("No speech detected. Speak clearly and try again.");
        float[][] features=AudioFeatures.mfcc(pcm);
        if(features.length<MIN_FRAMES)throw new IllegalArgumentException("Recording too short. Speak the full phrase.");
        if(features.length>MAX_FRAMES)throw new IllegalArgumentException("Recording too long. Keep it under 2.5 seconds.");
        return new WakeTemplate(features,bounds[1]-bounds[0]);
    }
    int sizeBytes(){return 14+features.length*AudioFeatures.DIM;}
    String encode(){
        try{
            ByteArrayOutputStream bytes=new ByteArrayOutputStream(sizeBytes());
            DataOutputStream out=new DataOutputStream(bytes);
            out.writeInt(VERSION);out.writeShort(features.length);out.writeByte(AudioFeatures.DIM);out.writeInt(sampleCount);
            float max=0.001f;
            for(float[] frame:features)for(float v:frame)if(Math.abs(v)>max)max=Math.abs(v);
            float scale=max/127f;out.writeFloat(scale);
            for(float[] frame:features)for(float v:frame){
                int q=Math.round(v/scale);if(q>127)q=127;if(q<-127)q=-127;out.writeByte(q);
            }
            out.flush();
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        }catch(IOException e){throw new IllegalStateException(e);}
    }
    static WakeTemplate decode(String text){
        if(text==null||text.isEmpty())throw new IllegalArgumentException("Empty template");
        try{
            DataInputStream in=new DataInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(text)));
            if(in.readInt()!=VERSION)throw new IllegalArgumentException("Unsupported template");
            int frames=in.readUnsignedShort(),dims=in.readUnsignedByte(),samples=in.readInt();
            if(frames<MIN_FRAMES||frames>MAX_FRAMES||dims!=AudioFeatures.DIM||samples<0||samples>AudioFeatures.SAMPLE_RATE*10)throw new IllegalArgumentException("Invalid template header");
            float scale=in.readFloat();
            if(!Float.isFinite(scale)||scale<=0f||scale>100f)throw new IllegalArgumentException("Invalid template scale");
            float[][] features=new float[frames][dims];
            for(int f=0;f<frames;f++)for(int d=0;d<dims;d++)features[f][d]=in.readByte()*scale;
            return new WakeTemplate(features,samples);
        }catch(IOException|IllegalArgumentException e){throw new IllegalArgumentException("Invalid template",e);}
    }
}
