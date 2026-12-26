package nl.fiechtor.agent;

import java.util.*;

/** Lightweight template verifier: DTW over MFCC frames, calibrated only from positive enrollment takes. */
final class WakeVerifier {
    static final float DEFAULT_THRESHOLD=1.6f;
    static final class Decision {
        final boolean accepted; final float positiveDistance,negativeDistance,threshold;
        Decision(boolean accepted,float positiveDistance,float negativeDistance,float threshold){
            this.accepted=accepted;this.positiveDistance=positiveDistance;this.negativeDistance=negativeDistance;this.threshold=threshold;
        }
    }
    private WakeVerifier(){}
    static float distance(WakeTemplate a,WakeTemplate b){return distance(a.features,b.features);}
    static float distance(float[][] a,float[][] b){
        if(a==null||b==null||a.length==0||b.length==0)return Float.POSITIVE_INFINITY;
        int n=a.length,m=b.length,dims=a[0].length;
        double[] prev=new double[m+1],cur=new double[m+1];
        Arrays.fill(prev,Double.POSITIVE_INFINITY);prev[0]=0;
        for(int i=1;i<=n;i++){
            cur[0]=Double.POSITIVE_INFINITY;
            for(int j=1;j<=m;j++){
                double cost=0;
                for(int d=0;d<dims;d++){double diff=a[i-1][d]-b[j-1][d];cost+=diff*diff;}
                cost/=dims;
                cur[j]=cost+Math.min(prev[j],Math.min(cur[j-1],prev[j-1]));
            }
            double[] swap=prev;prev=cur;cur=swap;
        }
        return (float)Math.sqrt(prev[m]/Math.max(1,n+m));
    }
    /** Leave-one-out calibration on enrollment examples, bounded to avoid a single outlier opening the gate. */
    static float calibrateThreshold(List<WakeTemplate> positives){
        if(positives==null||positives.size()<2)return DEFAULT_THRESHOLD;
        float maxLoo=0;
        for(int i=0;i<positives.size();i++){
            float min=Float.POSITIVE_INFINITY;
            for(int j=0;j<positives.size();j++)if(i!=j)min=Math.min(min,distance(positives.get(i),positives.get(j)));
            if(min!=Float.POSITIVE_INFINITY)maxLoo=Math.max(maxLoo,min);
        }
        return Math.max(0.8f,Math.min(4.0f,maxLoo*1.4f+0.25f));
    }
    static Decision verify(WakeTemplate candidate,List<WakeTemplate> positives,List<WakeTemplate> negatives,float threshold){
        if(candidate==null)return new Decision(false,Float.NaN,Float.NaN,threshold);
        if(positives==null||positives.isEmpty())return new Decision(true,Float.NaN,Float.NaN,threshold);
        if(threshold<=0f)threshold=DEFAULT_THRESHOLD;
        float minPos=Float.POSITIVE_INFINITY;
        for(WakeTemplate sample:positives)minPos=Math.min(minPos,distance(candidate,sample));
        float minNeg=Float.POSITIVE_INFINITY;
        if(negatives!=null)for(WakeTemplate sample:negatives)minNeg=Math.min(minNeg,distance(candidate,sample));
        boolean accepted=minPos<=threshold;
        if(accepted&&minNeg!=Float.POSITIVE_INFINITY&&minPos>=minNeg)accepted=false;
        return new Decision(accepted,minPos,minNeg,threshold);
    }
}
