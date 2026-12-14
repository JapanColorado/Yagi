package dev.russell.yagi.event;

/**
 * Posted after the set of playlists changed (one was made, renamed or deleted), another became the
 * active one, or the episodes of a playlist that is not active changed. Changes to the active
 * playlist's episodes are posted as {@link QueueEvent}s, as before; a switch of the active
 * playlist posts a {@link QueueEvent#setQueue} with its episodes as well as this.
 */
public class PlaylistsChangedEvent {
}
