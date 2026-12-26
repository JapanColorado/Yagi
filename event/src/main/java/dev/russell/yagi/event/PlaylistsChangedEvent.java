package dev.russell.yagi.event;

/**
 * Posted after the set of playlists changed (one was made, renamed or deleted), another became the
 * current one, or the episodes of a playlist changed. Changes to the queue's episodes are posted as
 * {@link QueueEvent}s instead.
 */
public class PlaylistsChangedEvent {
}
