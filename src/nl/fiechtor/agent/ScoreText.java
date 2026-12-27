package nl.fiechtor.agent;

import java.util.Locale;

/** Formats engine scores and thresholds for diagnostics without implying unavailable engine scores exist. */
final class ScoreText {
    static final String KEYWORD_UNAVAILABLE="keyword score unavailable";
    private ScoreText(){}

    private static String format(float value){return String.format(Locale.US,"%.2f",value);}

    static String decision(WakeVerifier.Decision decision){
        if(Float.isNaN(decision.positiveDistance))return decision.accepted?"Accepted":"Rejected";
        String threshold=format(decision.threshold);
        String distances=format(decision.positiveDistance)
            +(Float.isNaN(decision.negativeDistance)?"":" / neg "+format(decision.negativeDistance));
        String meaning=" (lower distance is better)";
        if(decision.accepted)return "Accepted · distance "+distances+" ≤ threshold "+threshold+meaning;
        if(!Float.isNaN(decision.negativeDistance)&&decision.positiveDistance>=decision.negativeDistance)
            return "Rejected · negative template closer ("+distances+") · threshold "+threshold+meaning;
        return "Rejected · distance "+distances+" > threshold "+threshold+meaning;
    }

    static String match(boolean test,boolean templateFallback,float threshold,boolean personalized){
        String prefix=test?"Test match · no app launched":"Wake phrase detected";
        if(templateFallback)return prefix+" · template fallback · no keyword stage";
        return prefix+" · "+KEYWORD_UNAVAILABLE+" · keyword trigger threshold "+format(threshold)+(personalized?" (per-route personalized)":"");
    }

    static String templateFallback(float distance,float threshold){
        return "Template fallback accepted · distance "+format(distance)+" ≤ threshold "+format(threshold)+" (lower distance is better)";
    }

    static String speaker(boolean accepted,String reason,float similarity,float threshold,int speechMs){
        String similarityText=Float.isNaN(similarity)?"unavailable":format(similarity);
        return (accepted?"Owner verified":"Rejected · "+reason)+" · speech "+speechMs+" ms · similarity "+similarityText+" / threshold "+format(threshold)+" (higher similarity is better)";
    }
}
