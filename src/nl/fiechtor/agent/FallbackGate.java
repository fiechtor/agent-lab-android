package nl.fiechtor.agent;

/** Energy gate for the template fallback. A speaker rejection blocks fallback for the rest of that utterance only. */
final class FallbackGate {
    private final TemplateGate energy=new TemplateGate();
    private boolean blocked;
    void speakerRejected(){if(energy.active())blocked=true;}
    boolean accept(float[] frame){
        boolean ended=energy.accept(frame);
        boolean allowed=!blocked;
        if(!energy.active())blocked=false;
        return ended&&allowed;
    }
    void reset(){energy.reset();blocked=false;}
}
