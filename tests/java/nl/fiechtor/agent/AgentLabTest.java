package nl.fiechtor.agent;

import java.util.*;

public class AgentLabTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(AgentLab.validate("Work", "voice", null) == null, "valid route rejected");
        check(AgentLab.validate("", "voice", null) != null, "blank profile accepted");
        check(AgentLab.validate("Work", "loud", null) != null, "invalid mode accepted");
        check("  do it\nnow  ".equals(AgentLab.prompt("  do it\nnow  ")), "prompt must be preserved");
        check(AgentLab.prompt("   ") == null, "blank prompt should be absent");
        char[] longPrompt = new char[AgentLab.MAX_PROMPT + 1];
        Arrays.fill(longPrompt, 'x');
        check(AgentLab.validate("Work", "text", new String(longPrompt)) != null, "long prompt accepted");
        System.out.println("AgentLabTest: " + checks + " checks passed.");
    }
}
