package dev.russell.yagi.model.feed;

/**
 * One listening session of an episode: playback went from {@code fromMs} to {@code toMs} in the
 * episode between the wall-clock times {@code startedAt} and {@code endedAt}, playing for
 * {@code playedMs} of that time. The player reports fragments (every pause and every seek ends
 * one); a fragment that follows the episode's last session within {@link #CONTINUE_WITHIN_MS}
 * continues it ({@link #continuedBy}), unless that session was finished: playing a finished
 * episode again is a relisten.
 */
public class Listen {

    /** Unfinished sessions that played less than this are left out when listens are read. */
    public static final long MIN_PLAYED_MS = 30_000;
    /** A fragment that starts within this long after the last session ended continues it. */
    public static final long CONTINUE_WITHIN_MS = 10 * 60_000;

    private long id;
    private final long feedItemId;
    private final long startedAt;
    private long endedAt;
    private final long fromMs;
    private long toMs;
    private long playedMs;
    private boolean completed;

    public Listen(long id, long feedItemId, long startedAt, long endedAt, long fromMs, long toMs,
                  long playedMs, boolean completed) {
        this.id = id;
        this.feedItemId = feedItemId;
        this.startedAt = startedAt;
        this.endedAt = endedAt;
        this.fromMs = fromMs;
        this.toMs = toMs;
        this.playedMs = playedMs;
        this.completed = completed;
    }

    /** Whether a fragment of {@code nextFeedItemId} that began at {@code nextStartedAt} continues this session. */
    public boolean continuedBy(long nextFeedItemId, long nextStartedAt) {
        return !completed && nextFeedItemId == feedItemId
                && nextStartedAt >= endedAt - 1000 && nextStartedAt - endedAt <= CONTINUE_WITHIN_MS;
    }

    /** Adds the fragment that continued this session. */
    public void extend(long fragmentEndedAt, long fragmentToMs, long fragmentPlayedMs, boolean fragmentCompleted) {
        endedAt = Math.max(endedAt, fragmentEndedAt);
        toMs = fragmentToMs;
        playedMs += Math.max(0, fragmentPlayedMs);
        completed = completed || fragmentCompleted;
    }

    /** Whether the session counts as a listen: finished, or played for at least {@link #MIN_PLAYED_MS}. */
    public boolean isWorthKeeping() {
        return completed || playedMs >= MIN_PLAYED_MS;
    }

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public long getFeedItemId() {
        return feedItemId;
    }

    public long getStartedAt() {
        return startedAt;
    }

    public long getEndedAt() {
        return endedAt;
    }

    public long getFromMs() {
        return fromMs;
    }

    public long getToMs() {
        return toMs;
    }

    public long getPlayedMs() {
        return playedMs;
    }

    public boolean isCompleted() {
        return completed;
    }
}
