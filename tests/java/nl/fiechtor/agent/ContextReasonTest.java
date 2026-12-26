package nl.fiechtor.agent;

public class ContextReasonTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check("matched".equals(ContextReason.bluetooth(true, true, true)), "bluetooth matched");
        check("waiting".equals(ContextReason.bluetooth(true, true, false)), "bluetooth waiting");
        check("off".equals(ContextReason.bluetooth(true, false, false)), "bluetooth off");
        check("off".equals(ContextReason.bluetooth(true, false, true)), "bluetooth off despite match");
        check("nearby devices permission not granted".equals(ContextReason.bluetooth(false, true, true)), "bluetooth permission");
        check("nearby devices permission not granted".equals(ContextReason.bluetooth(false, false, false)), "bluetooth permission off");
        check("matched".equals(ContextReason.wifi(true, true, true)), "wifi matched");
        check("waiting".equals(ContextReason.wifi(true, true, false)), "wifi waiting");
        check("location services off".equals(ContextReason.wifi(true, false, false)), "wifi location off");
        check("location services off".equals(ContextReason.wifi(true, false, true)), "wifi location off despite match");
        check("precise location permission not granted".equals(ContextReason.wifi(false, true, true)), "wifi permission");
        check("precise location permission not granted".equals(ContextReason.wifi(false, false, false)), "wifi permission off");
        check("matched".equals(ContextReason.charging(true)), "charging matched");
        check("waiting".equals(ContextReason.charging(false)), "charging waiting");
        System.out.println("ContextReasonTest: " + checks + " checks passed.");
    }
}
