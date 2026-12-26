package nl.fiechtor.agent;

/** A missing/unknown signal never counts as a match. No configured conditions means unrestricted. */
final class ContextRules {
    static boolean matches(boolean any, boolean bluetoothEnabled, boolean bluetooth, boolean wifiEnabled, boolean wifi, boolean chargingEnabled, boolean charging) {
        if(!bluetoothEnabled&&!wifiEnabled&&!chargingEnabled)return true;
        if(any)return (bluetoothEnabled&&bluetooth)||(wifiEnabled&&wifi)||(chargingEnabled&&charging);
        return (!bluetoothEnabled||bluetooth)&&(!wifiEnabled||wifi)&&(!chargingEnabled||charging);
    }
}
