package dev.russell.yagi.core.appsync;

import androidx.annotation.NonNull;

/** A change that cannot be applied; the message goes back to Claude as the failure reason. */
public class ChangeFailure extends Exception {
    public ChangeFailure(@NonNull String message) {
        super(message);
    }

    public ChangeFailure(@NonNull String message, @NonNull Throwable cause) {
        super(message, cause);
    }
}
