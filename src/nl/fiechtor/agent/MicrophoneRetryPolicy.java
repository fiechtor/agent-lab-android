package nl.fiechtor.agent;

/** Bounded backoff for microphone failures while re-arming. */
final class MicrophoneRetryPolicy {
    static final int MAX_FAILURES=5;
    static final long HEALTHY_AFTER_MS=3000;
    private static final long BASE_DELAY_MS=2000,MAX_DELAY_MS=30000;
    private final int maxFailures; private final long baseDelayMs,maxDelayMs;
    private int failures;
    MicrophoneRetryPolicy(){this(MAX_FAILURES,BASE_DELAY_MS,MAX_DELAY_MS);}
    MicrophoneRetryPolicy(int maxFailures,long baseDelayMs,long maxDelayMs){this.maxFailures=Math.max(1,maxFailures);this.baseDelayMs=Math.max(1,baseDelayMs);this.maxDelayMs=Math.max(this.baseDelayMs,maxDelayMs);}
    int failures(){return failures;}
    boolean recordFailure(){if(failures<Integer.MAX_VALUE)failures++;return failures<maxFailures;}
    long delayMs(){long delay=baseDelayMs;for(int i=1;i<failures&&delay<maxDelayMs;i++)delay=delay>maxDelayMs/2?maxDelayMs:delay*2;return Math.min(delay,maxDelayMs);}
    void reset(){failures=0;}
    static boolean healthy(long elapsedMs,long readFrames){return readFrames>0&&elapsedMs>=HEALTHY_AFTER_MS;}
}
