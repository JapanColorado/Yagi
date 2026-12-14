package dev.russell.yagi.event;

/**
 * Posted when a Claude sync cycle starts or ends, so that the sync settings can show the last
 * sync time and the last error.
 */
public class AppSyncEvent {
    private final boolean running;

    public AppSyncEvent(boolean running) {
        this.running = running;
    }

    /** True when a cycle has just started, false when one has just finished (either way). */
    public boolean isRunning() {
        return running;
    }
}
