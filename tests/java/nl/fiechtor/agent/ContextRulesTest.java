package nl.fiechtor.agent;

public class ContextRulesTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        for (int enabled = 0; enabled < 8; enabled++) for (int actual = 0; actual < 8; actual++) for (boolean any : new boolean[]{false, true}) {
            boolean expected = enabled == 0 || (any ? (enabled & actual) != 0 : (enabled & actual) == enabled);
            boolean got = ContextRules.matches(any, (enabled & 1) != 0, (actual & 1) != 0, (enabled & 2) != 0, (actual & 2) != 0, (enabled & 4) != 0, (actual & 4) != 0);
            check(expected == got, "enabled=" + enabled + " actual=" + actual + " any=" + any);
        }
        System.out.println("ContextRulesTest: " + checks + " checks passed.");
    }
}
