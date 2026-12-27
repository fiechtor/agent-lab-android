package nl.fiechtor.agent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** 32ms frames; preserve 960ms of onset history and 1280ms of trailing silence.
 * Frames are in-memory only, bounded, and never shared beyond the recognizer. */
final class SpeechGate {
    static final int FRAME=512, PRE_ROLL=30, HANGOVER=40;
    private final ArrayDeque<float[]> history=new ArrayDeque<>();
    private boolean open;
    private int silence;
    static final class Result {
        final List<float[]> frames;
        final boolean reset;
        Result(List<float[]> frames,boolean reset){this.frames=frames;this.reset=reset;}
    }
    Result accept(float[] frame,boolean speech){
        if(frame.length!=FRAME)throw new IllegalArgumentException("Expected 512 samples");
        List<float[]> frames=new ArrayList<>();
        if(!open){
            if(!speech){if(history.size()==PRE_ROLL)history.removeFirst();history.addLast(frame.clone());return new Result(frames,false);}
            frames.addAll(history);history.clear();open=true;silence=0;
        }
        frames.add(frame);
        if(speech)silence=0;else silence++;
        boolean reset=silence>=HANGOVER;
        if(reset){open=false;silence=0;}
        return new Result(frames,reset);
    }
}
