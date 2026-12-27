package nl.fiechtor.agent;

// Pure start-command ordering rule: show the foreground notification before every branch.
final class WakeLifecycle {
    enum Action { STOP, ALREADY_RUNNING, DISABLED, START }

    static final class Plan {
        final boolean foregroundFirst;
        final Action action;

        Plan(boolean foregroundFirst, Action action) {
            this.foregroundFirst = foregroundFirst;
            this.action = action;
        }
    }

    private WakeLifecycle() {}

    static Plan plan(boolean stopAction, boolean running, boolean enabled) {
        Action action;
        if (stopAction) action = Action.STOP;
        else if (running) action = Action.ALREADY_RUNNING;
        else if (!enabled) action = Action.DISABLED;
        else action = Action.START;
        return new Plan(true, action);
    }
}
