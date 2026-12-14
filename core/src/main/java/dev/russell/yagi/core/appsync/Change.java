package dev.russell.yagi.core.appsync;

import androidx.annotation.NonNull;

import com.google.gson.JsonObject;

/** One change Claude queued for the app ({@code GET /v1/yagi/changes}). */
public final class Change {

    private final long id;
    @NonNull
    private final String type;
    @NonNull
    private final JsonObject args;

    public Change(long id, @NonNull String type, @NonNull JsonObject args) {
        this.id = id;
        this.type = type;
        this.args = args;
    }

    public long getId() {
        return id;
    }

    @NonNull
    public String getType() {
        return type;
    }

    @NonNull
    public JsonObject getArgs() {
        return args;
    }
}
