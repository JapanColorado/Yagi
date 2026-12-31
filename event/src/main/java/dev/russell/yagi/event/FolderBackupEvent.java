package dev.russell.yagi.event;

/**
 * Posted when an automatic backup starts or ends, so that the backup settings can show the time
 * of the last backup and the last error.
 */
public class FolderBackupEvent {
    private final boolean running;

    public FolderBackupEvent(boolean running) {
        this.running = running;
    }

    /** True when a backup has just started, false when one has just finished (either way). */
    public boolean isRunning() {
        return running;
    }
}
