package nl.fiechtor.agent;

/** Monotonic-time policy. Unknown microphone state is never considered idle. */
final class RearmPolicy {
    private final long graceMs;
    private long idleSince=-1;
    RearmPolicy(int graceSeconds){graceMs=1000L*clamp(graceSeconds);}
    static int clamp(int seconds){return Math.max(3,Math.min(60,seconds));}
    boolean ready(long now,boolean known,boolean busy,boolean contextMatches){
        if(!known||busy||!contextMatches){idleSince=-1;return false;}
        if(idleSince<0)idleSince=now;
        return now-idleSince>=graceMs;
    }
}
