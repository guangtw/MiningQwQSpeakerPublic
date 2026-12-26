package com.example.screen.console;

public final class ConfirmActionGuard {
    private String armed;
    private long until;

    public boolean pending(String key, long now) {
        return key.equals(armed) && now < until;
    }

    public boolean confirm(String key, long now) {
        if (pending(key, now)) {
            reset();
            return true;
        }
        armed = key;
        until = now + 3000;
        return false;
    }

    public void reset() { armed = null; }
}
