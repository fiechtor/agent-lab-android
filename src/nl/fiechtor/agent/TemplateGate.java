package nl.fiechtor.agent;

/** Streaming energy gate for utterance-level template matching. 512-sample (32 ms) frames. */
final class TemplateGate {
    static final int ONSET_FRAMES=3,MIN_SPEECH_FRAMES=5,HANGOVER_FRAMES=22;
    private double noise=0.004;
    private boolean active;
    private int speech,silence;
    boolean accept(float[] frame){
        if(frame==null||frame.length==0)return false;
        double sum=0;
        for(float v:frame)sum+=(double)v*v;
        return acceptRms((float)Math.sqrt(sum/frame.length));
    }
    boolean acceptRms(float rms){
        float threshold=(float)Math.max(0.008,noise*3.5);
        if(!active){
            if(rms>=threshold){
                speech++;
                if(speech>=ONSET_FRAMES){active=true;silence=0;}
                return false;
            }
            speech=0;
            noise=0.99*noise+0.01*Math.min(rms,0.05);
            return false;
        }
        if(rms>=threshold*0.6){silence=0;speech++;}
        else{
            silence++;
            if(silence>=HANGOVER_FRAMES){
                boolean ended=speech>=MIN_SPEECH_FRAMES;
                active=false;speech=0;silence=0;
                return ended;
            }
        }
        return false;
    }
    boolean active(){return active;}
    void reset(){active=false;speech=0;silence=0;}
}
