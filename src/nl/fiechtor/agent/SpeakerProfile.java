package nl.fiechtor.agent;

import java.io.*;
import java.util.*;

/** Pure speaker-embedding math and compact local profile serialization. */
final class SpeakerProfile {
    static final int MAX_SAMPLES=5,MIN_READY_SAMPLES=3;
    static final String MODEL="wespeaker_en_voxceleb_CAM++";
    static final float DEFAULT_THRESHOLD=0.5f;
    final int dim;
    final float threshold;
    final List<float[]> samples;
    final float[] centroid;
    final long updated;
    SpeakerProfile(int dim,float threshold,List<float[]> samples,long updated){
        if(dim<=0||samples==null||samples.isEmpty())throw new IllegalArgumentException("Empty speaker profile");
        for(float[] sample:samples)if(sample==null||sample.length!=dim)throw new IllegalArgumentException("Speaker embedding dimension mismatch");
        this.dim=dim;this.threshold=Float.isFinite(threshold)&&threshold>0f?threshold:DEFAULT_THRESHOLD;
        this.samples=new ArrayList<>();for(float[] sample:samples)this.samples.add(normalize(sample));
        this.centroid=centroidOf(this.samples);this.updated=updated;
    }
    int count(){return samples.size();}
    boolean ready(){return samples.size()>=MIN_READY_SAMPLES;}
    // Whether two reads of the stored profile are the same voice training.
    static boolean same(SpeakerProfile a,SpeakerProfile b){
        if(a==null||b==null)return a==b;
        if(a.dim!=b.dim||a.threshold!=b.threshold||a.count()!=b.count())return false;
        for(int i=0;i<a.count();i++)if(!Arrays.equals(a.samples.get(i),b.samples.get(i)))return false;
        return true;
    }
    static float[] normalize(float[] value){
        if(value==null)return null;
        double norm=0;for(float x:value)norm+=(double)x*x;norm=Math.sqrt(norm);
        float[] out=new float[value.length];if(norm<=1e-9)return out;
        for(int i=0;i<value.length;i++)out[i]=(float)(value[i]/norm);
        return out;
    }
    static float similarity(float[] a,float[] b){
        if(a==null||b==null||a.length==0||a.length!=b.length)return Float.NaN;
        double dot=0,na=0,nb=0;
        for(int i=0;i<a.length;i++){dot+=(double)a[i]*b[i];na+=(double)a[i]*a[i];nb+=(double)b[i]*b[i];}
        if(na<=1e-12||nb<=1e-12)return Float.NaN;
        return (float)(dot/Math.sqrt(na*nb));
    }
    static float[] centroidOf(List<float[]> samples){
        if(samples==null||samples.isEmpty())return new float[0];
        int dim=samples.get(0).length;float[] sum=new float[dim];
        for(float[] sample:samples){float[] normalized=normalize(sample);for(int i=0;i<dim;i++)sum[i]+=normalized[i];}
        return normalize(sum);
    }
    float similarityTo(float[] embedding){return similarity(embedding,centroid);}
    boolean verify(float[] embedding){float similarity=similarityTo(embedding);return Float.isFinite(similarity)&&similarity>=threshold;}
    static String encode(float[] vector){
        try{
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes);
            out.writeInt(vector.length);for(float value:vector)out.writeFloat(value);out.flush();
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        }catch(IOException e){throw new IllegalStateException(e);}
    }
    static float[] decode(String text){
        if(text==null||text.isEmpty())throw new IllegalArgumentException("Empty embedding");
        try{
            DataInputStream in=new DataInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(text)));
            int dim=in.readInt();if(dim<=0||dim>4096)throw new IllegalArgumentException("Invalid embedding dimension");
            float[] vector=new float[dim];for(int i=0;i<dim;i++){vector[i]=in.readFloat();if(!Float.isFinite(vector[i]))throw new IllegalArgumentException("Invalid embedding value");}
            return vector;
        }catch(IOException|IllegalArgumentException e){throw new IllegalArgumentException("Invalid embedding",e);}
    }
}
