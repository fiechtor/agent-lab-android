package nl.fiechtor.agent;

/** Local, bounded PCM analysis: energy-based endpointing and compact log-mel MFCCs.
 * No audio samples are retained by this class; inputs are caller-owned arrays. */
final class AudioFeatures {
    static final int SAMPLE_RATE=16000, DIM=12, WINDOW=400, HOP=160, FFT=512, MEL=26;
    private static final int ENERGY=320;
    static final float SPEECH_FLOOR=0.002f;
    private static final double[] HANN=new double[WINDOW];
    private static final double[][] MEL_WEIGHTS=new double[MEL][FFT/2+1];
    private static final double[][] DCT=new double[DIM][MEL];
    static {
        for(int n=0;n<WINDOW;n++)HANN[n]=0.5-0.5*Math.cos(2*Math.PI*n/(WINDOW-1));
        double minMel=2595.0*Math.log10(1.0+80.0/700.0),maxMel=2595.0*Math.log10(1.0+7600.0/700.0);
        double[] edges=new double[MEL+2];
        for(int m=0;m<edges.length;m++)edges[m]=700.0*(Math.pow(10.0,(minMel+(maxMel-minMel)*m/(edges.length-1))/2595.0)-1.0);
        for(int m=0;m<MEL;m++){
            double lo=edges[m],mid=edges[m+1],hi=edges[m+2];
            for(int k=0;k<=FFT/2;k++){
                double hz=k*(double)SAMPLE_RATE/FFT;
                double w=hz<=lo||hz>=hi?0.0:(hz<=mid?(hz-lo)/(mid-lo):(hi-hz)/(hi-mid));
                MEL_WEIGHTS[m][k]=w;
            }
        }
        for(int k=0;k<DIM;k++)for(int m=0;m<MEL;m++)DCT[k][m]=Math.sqrt(2.0/MEL)*Math.cos(Math.PI*(k+1)*(m+0.5)/MEL);
    }
    private AudioFeatures(){}
    /** Rough dB level in the range SpeechRecognizer reports (-2 quiet to 10 close speech) for a 0..1 RMS chunk. */
    static float recognitionLevel(float rms) {
        if (rms <= 0.00001f) return -2f;
        double db = 20.0 * Math.log10(rms);
        return (float) Math.max(-2.0, Math.min(10.0, (db + 50.0) * 0.3 - 2.0));
    }
    /** Returns {start,end} including 80 ms padding, or null when there is no usable speech. */
    static int[] activeBounds(short[] pcm){
        if(pcm==null||pcm.length<ENERGY)return null;
        float peak=0;int frames=(pcm.length+ENERGY-1)/ENERGY;float[] rms=new float[frames];
        for(int f=0;f<frames;f++){
            int off=f*ENERGY,n=Math.min(ENERGY,pcm.length-off);double sum=0;
            for(int i=0;i<n;i++){double x=pcm[off+i]/32768.0;sum+=x*x;}
            rms[f]=(float)Math.sqrt(sum/Math.max(1,n));if(rms[f]>peak)peak=rms[f];
        }
        if(peak<SPEECH_FLOOR)return null;
        float threshold=SPEECH_FLOOR;
        int first=-1,last=-1;
        for(int f=0;f<frames;f++)if(rms[f]>=threshold){if(first<0)first=f;last=f;}
        if(first<0)return null;
        int start=Math.max(0,first*ENERGY-1280),end=Math.min(pcm.length,(last+1)*ENERGY+1280);
        if(end-start<1600)return null;
        return new int[]{start,end};
    }
    /** Active speech in ms: the sum of the active 20 ms frames, not the span between them. */
    static int activeDurationMs(short[] pcm){
        if(activeBounds(pcm)==null)return 0;
        int active=0;
        for(int off=0;off<pcm.length;off+=ENERGY){
            int n=Math.min(ENERGY,pcm.length-off);double sum=0;
            for(int i=0;i<n;i++){double x=pcm[off+i]/32768.0;sum+=x*x;}
            if(Math.sqrt(sum/n)>=SPEECH_FLOOR)active+=n;
        }
        return active*1000/SAMPLE_RATE;
    }
    /** 12 mean-normalized MFCCs at 10 ms hop for the active part of a 16 kHz mono clip. */
    static float[][] mfcc(short[] pcm){
        int[] bounds=activeBounds(pcm);
        if(bounds==null)return new float[0][DIM];
        int start=bounds[0],end=bounds[1],len=end-start;
        if(len<WINDOW)return new float[0][DIM];
        int frames=1+(len-WINDOW)/HOP;
        float[][] out=new float[frames][DIM];
        double[] x=new double[WINDOW],re=new double[FFT],im=new double[FFT],power=new double[FFT/2+1],logMel=new double[MEL];
        for(int f=0;f<frames;f++){
            int off=start+f*HOP;
            double prev=off>start?pcm[off-1]/32768.0:0.0;
            for(int n=0;n<WINDOW;n++){
                double cur=pcm[off+n]/32768.0;
                x[n]=(cur-0.97*prev)*HANN[n];
                prev=cur;
            }
            for(int n=0;n<FFT;n++){re[n]=n<WINDOW?x[n]:0.0;im[n]=0.0;}
            fft(re,im);
            for(int k=0;k<=FFT/2;k++)power[k]=re[k]*re[k]+im[k]*im[k];
            for(int m=0;m<MEL;m++){
                double sum=0;
                for(int k=0;k<=FFT/2;k++)if(MEL_WEIGHTS[m][k]!=0.0)sum+=MEL_WEIGHTS[m][k]*power[k];
                logMel[m]=Math.log(Math.max(sum,1e-10));
            }
            for(int k=0;k<DIM;k++){
                double sum=0;
                for(int m=0;m<MEL;m++)sum+=DCT[k][m]*logMel[m];
                out[f][k]=(float)sum;
            }
        }
        for(int k=0;k<DIM;k++){
            double mean=0;
            for(int f=0;f<frames;f++)mean+=out[f][k];
            mean/=frames;
            for(int f=0;f<frames;f++)out[f][k]-=(float)mean;
        }
        return out;
    }
    private static void fft(double[] re,double[] im){
        int n=re.length;
        for(int i=1,j=0;i<n;i++){
            int bit=n>>1;
            for(;j>=bit;bit>>=1)j-=bit;
            j+=bit;
            if(i<j){double t=re[i];re[i]=re[j];re[j]=t;t=im[i];im[i]=im[j];im[j]=t;}
        }
        for(int len=2;len<=n;len<<=1){
            double angle=-2*Math.PI/len;
            for(int i=0;i<n;i+=len){
                for(int k=0;k<len/2;k++){
                    double c=Math.cos(angle*k),s=Math.sin(angle*k);
                    int u=i+k,v=u+len/2;
                    double tr=re[v]*c-im[v]*s,ti=re[v]*s+im[v]*c;
                    re[v]=re[u]-tr;im[v]=im[u]-ti;re[u]+=tr;im[u]+=ti;
                }
            }
        }
    }
}
