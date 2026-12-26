package nl.fiechtor.agent;

/** Pure re-arm state: handoff/context resume, healthy reset and busy-microphone routing. */
final class RearmFlow {
    private final MicrophoneRetryPolicy retry=new MicrophoneRetryPolicy();
    private boolean handoff,contextPaused,resumed;
    void handoffReady(){handoff=true;}
    void contextUnmatched(){contextPaused=true;}
    boolean beginCapture(){resumed=handoff||contextPaused||retry.failures()>0;handoff=false;contextPaused=false;return resumed;}
    boolean resumed(){return resumed;}
    static boolean waitForIdle(boolean resumed,boolean microphoneIdle){return resumed&&!microphoneIdle;}
    void healthy(){retry.reset();}
    boolean failure(){return retry.recordFailure();}
    long delayMs(){return retry.delayMs();}
    int failures(){return retry.failures();}
    void clearRetry(){retry.reset();}
    void reset(){handoff=false;contextPaused=false;resumed=false;retry.reset();}
}
