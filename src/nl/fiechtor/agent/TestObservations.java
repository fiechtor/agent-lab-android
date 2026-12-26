package nl.fiechtor.agent;

import java.util.List;
import java.util.Locale;

/** Pure validation and counting rules for test-mode false/missed trigger observations. */
final class TestObservations {
    static final String KIND_MATCH="match",KIND_MISSED="missed";
    static final String CORRECT="correct",FALSE_TRIGGER="false_trigger";
    static final String MISSED_DETAIL="Missed trigger · phrase said, no detection";
    static final String ERROR_NOT_TEST_MATCH="Only logged test matches can be marked.";
    static final String ERROR_INVALID="Invalid observation.";
    static final String ERROR_MISSING="Event is no longer in the log.";

    static final class Event {
        final String id,kind,observation;
        final boolean testMatch;
        Event(String id,String kind,boolean testMatch,String observation){
            this.id=id;this.kind=kind;this.testMatch=testMatch;this.observation=observation;
        }
    }

    static final class Summary {
        final int correct,falseTriggers,missed;
        Summary(int correct,int falseTriggers,int missed){
            this.correct=correct;this.falseTriggers=falseTriggers;this.missed=missed;
        }
    }

    private TestObservations(){}

    static String normalizeResult(String result){
        if(result==null)return null;
        String normalized=result.trim().toLowerCase(Locale.ROOT).replace('-','_');
        if(CORRECT.equals(normalized))return CORRECT;
        if(FALSE_TRIGGER.equals(normalized)||"false".equals(normalized))return FALSE_TRIGGER;
        return null;
    }

    static String label(String observation){
        String normalized=normalizeResult(observation);
        return CORRECT.equals(normalized)?"Correct":FALSE_TRIGGER.equals(normalized)?"False trigger":"";
    }

    static boolean isTestMatch(Event event){return event!=null&&KIND_MATCH.equals(event.kind)&&event.testMatch;}

    static String markError(Event event,String result){
        if(!isTestMatch(event))return ERROR_NOT_TEST_MATCH;
        if(normalizeResult(result)==null)return ERROR_INVALID;
        return null;
    }

    static Summary summarize(List<Event> events){
        int correct=0,falseTriggers=0,missed=0;
        if(events!=null)for(Event event:events){
            if(event==null)continue;
            if(KIND_MISSED.equals(event.kind)){missed++;continue;}
            if(!isTestMatch(event))continue;
            String normalized=normalizeResult(event.observation);
            if(CORRECT.equals(normalized))correct++;
            else if(FALSE_TRIGGER.equals(normalized))falseTriggers++;
        }
        return new Summary(correct,falseTriggers,missed);
    }
}
