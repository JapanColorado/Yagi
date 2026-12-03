package dev.russell.yagi.core.event;

import androidx.annotation.NonNull;

import dev.russell.yagi.core.service.download.DownloadRequest;

/**
 * A download was refused for want of a username and password (HTTP 401). Posted next to the
 * "Authentication required" notification, so that a screen that is waiting for exactly this
 * download can ask for the login right there instead of waiting for ever.
 */
public class DownloadAuthenticationRequiredEvent {

    @NonNull
    public final DownloadRequest request;

    public DownloadAuthenticationRequiredEvent(@NonNull DownloadRequest request) {
        this.request = request;
    }
}
