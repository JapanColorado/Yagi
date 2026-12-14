package dev.russell.yagi.core.appsync;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;

/**
 * A sync cycle that could not talk to the server: no connection, the token refused, or an answer
 * the app could not read. The message is shown in the sync settings as the last error.
 */
public class AppSyncException extends Exception {

    /** No HTTP status: the request never got a response, or the response was the problem. */
    public static final int NO_STATUS = 0;

    private final int httpStatus;

    public AppSyncException(@NonNull String message, int httpStatus, @Nullable Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    /**
     * Whether trying again later may work: a network failure, a timeout or a server error. A
     * refused token or a rejected upload stays wrong until the settings or the app change.
     */
    public boolean isTransient() {
        return httpStatus == NO_STATUS && getCause() instanceof IOException
                || httpStatus == 408 || httpStatus == 429 || httpStatus >= 500;
    }
}
