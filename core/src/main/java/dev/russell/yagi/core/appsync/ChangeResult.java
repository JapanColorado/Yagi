package dev.russell.yagi.core.appsync;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** What the app did with one change: {@code applied} or {@code failed}, with a message for Claude. */
public final class ChangeResult {

    public static final String APPLIED = "applied";
    public static final String FAILED = "failed";

    /** The server keeps at most this many characters of a message. */
    static final int MAX_MESSAGE = 1000;

    private final long id;
    @NonNull
    private final String status;
    @Nullable
    private final String message;

    private ChangeResult(long id, @NonNull String status, @Nullable String message) {
        this.id = id;
        this.status = status;
        this.message = message == null || message.length() <= MAX_MESSAGE
                ? message : message.substring(0, MAX_MESSAGE - 3) + "...";
    }

    @NonNull
    public static ChangeResult applied(long id) {
        return new ChangeResult(id, APPLIED, null);
    }

    /** Applied, with a note such as "already subscribed" when nothing had to change. */
    @NonNull
    public static ChangeResult applied(long id, @Nullable String note) {
        return new ChangeResult(id, APPLIED, note);
    }

    @NonNull
    public static ChangeResult failed(long id, @NonNull String message) {
        return new ChangeResult(id, FAILED, message);
    }

    public long getId() {
        return id;
    }

    @NonNull
    public String getStatus() {
        return status;
    }

    public boolean isApplied() {
        return APPLIED.equals(status);
    }

    @Nullable
    public String getMessage() {
        return message;
    }

    @NonNull
    JsonObject toJson() {
        JsonObject out = new JsonObject();
        out.addProperty("id", id);
        out.addProperty("status", status);
        if (message != null) {
            out.addProperty("message", message);
        }
        return out;
    }

    @Nullable
    static ChangeResult fromJson(@NonNull JsonObject json) {
        JsonElement id = json.get("id");
        JsonElement status = json.get("status");
        if (id == null || !id.isJsonPrimitive() || status == null || !status.isJsonPrimitive()) {
            return null;
        }
        JsonElement message = json.get("message");
        String statusText = status.getAsString();
        if (!APPLIED.equals(statusText) && !FAILED.equals(statusText)) {
            return null;
        }
        try {
            return new ChangeResult(id.getAsLong(), statusText,
                    message == null || message.isJsonNull() ? null : message.getAsString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @NonNull
    @Override
    public String toString() {
        return id + " " + status + (message == null ? "" : ": " + message);
    }
}
