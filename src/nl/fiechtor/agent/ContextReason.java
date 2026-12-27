package nl.fiechtor.agent;

/** User-visible match/shortfall labels; no device identifiers or Android dependencies. */
final class ContextReason {
    static String bluetooth(boolean allowed,boolean enabled,boolean matched){
        if(!allowed)return "nearby devices permission not granted";
        if(!enabled)return "off";
        return matched?"matched":"waiting";
    }
    static String wifi(boolean allowed,boolean locationEnabled,boolean matched){
        if(!allowed)return "precise location permission not granted";
        if(!locationEnabled)return "location services off";
        return matched?"matched":"waiting";
    }
    static String charging(boolean matched){return matched?"matched":"waiting";}
}
