package nl.fiechtor.agent;

import java.util.*;

/** Pure validation rules for an Agent Lab wake word route's profile, mode and prompt. */
final class AgentLab {
    static final String PREFIX="agentlab:", MODE_VOICE="voice", MODE_TEXT="text";
    static final int MAX_PROMPT=4000;

    private AgentLab(){}

    // Null for anything other than voice/text so a route can reject it or omit it.
    static String normalizeMode(String mode){
        if(mode==null)return null;
        String m=mode.trim().toLowerCase(Locale.ROOT);
        return MODE_VOICE.equals(m)?MODE_VOICE:MODE_TEXT.equals(m)?MODE_TEXT:null;
    }

    // Blank prompts are absent; the message itself is preserved otherwise.
    static String prompt(String prompt){return prompt==null||prompt.trim().isEmpty()?null:prompt;}

    static String validate(String profile,String mode,String prompt){
        if(profile==null||profile.trim().isEmpty())return "Choose an Agent Lab profile.";
        if((PREFIX+profile).length()>512)return "Agent Lab profile name is too long.";
        if(normalizeMode(mode)==null)return "Choose voice or text for Agent Lab.";
        if(prompt!=null&&prompt.length()>MAX_PROMPT)return "Agent Lab prompt is too long.";
        return null;
    }
}
