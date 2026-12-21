package dev.russell.yagi.core.adskip;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import org.apache.commons.io.FileUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import dev.russell.yagi.model.transcript.Transcript;
import dev.russell.yagi.model.transcript.TranscriptSegment;
import dev.russell.yagi.parser.feed.transcript.TranscriptParser;

/**
 * The transcripts made on the phone ({@link OnDeviceTranscriber}), one WebVTT file per episode in
 * the app's no-backup storage. They are kept so that a later reading (after an API key was added,
 * or the episode was analysed again) does not have to listen to the whole episode again.
 */
public final class GeneratedTranscripts {

    private static final String TAG = "GeneratedTranscripts";
    private static final String MIME = "text/vtt";

    private GeneratedTranscripts() {
    }

    @NonNull
    private static File dir(@NonNull Context context) {
        return new File(context.getNoBackupFilesDir(), "transcripts");
    }

    @NonNull
    private static File file(@NonNull Context context, long feedItemId) {
        return new File(dir(context), feedItemId + ".vtt");
    }

    public static boolean exists(@NonNull Context context, long feedItemId) {
        return file(context, feedItemId).isFile();
    }

    /** The stored transcript's lines, or null when there is none (or it cannot be read). */
    @WorkerThread
    @Nullable
    public static List<TranscriptLine> load(@NonNull Context context, long feedItemId) {
        File file = file(context, feedItemId);
        if (!file.isFile()) {
            return null;
        }
        try {
            String text = FileUtils.readFileToString(file, StandardCharsets.UTF_8);
            List<TranscriptLine> lines = TranscriptLines.of(TranscriptParser.parse(text, MIME));
            return lines.isEmpty() ? null : lines;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not read the transcript made for episode " + feedItemId + ": " + e);
            return null;
        }
    }

    /**
     * The stored transcript for reading, or null when there is none (or it cannot be read). The
     * recogniser writes in lower case; each line gets a capital first letter here.
     */
    @WorkerThread
    @Nullable
    public static Transcript loadForDisplay(@NonNull Context context, long feedItemId) {
        File file = file(context, feedItemId);
        if (!file.isFile()) {
            return null;
        }
        try {
            String text = FileUtils.readFileToString(file, StandardCharsets.UTF_8);
            List<TranscriptSegment> lines = new ArrayList<>();
            for (TranscriptSegment line : TranscriptParser.parse(text, MIME).getSegments()) {
                lines.add(new TranscriptSegment(line.getStartMs(), line.getEndMs(),
                        line.getSpeaker(), capitalized(line.getText())));
            }
            return lines.isEmpty() ? null : new Transcript(lines);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not read the transcript made for episode " + feedItemId + ": " + e);
            return null;
        }
    }

    @NonNull
    static String capitalized(@NonNull String text) {
        if (text.isEmpty() || !Character.isLowerCase(text.charAt(0))) {
            return text;
        }
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    @WorkerThread
    public static void save(@NonNull Context context, long feedItemId, @NonNull String vtt) {
        File dir = dir(context);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w(TAG, "Cannot create " + dir);
            return;
        }
        File part = new File(dir, feedItemId + ".vtt.part");
        try (OutputStream out = new FileOutputStream(part)) {
            out.write(vtt.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "Could not keep the transcript made for episode " + feedItemId + ": " + e);
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            return;
        }
        if (!part.renameTo(file(context, feedItemId))) {
            Log.w(TAG, "Could not keep the transcript made for episode " + feedItemId);
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
    }

    /**
     * Forgets every transcript. For a database import: the files are named by episode id, and
     * the ids of the imported database belong to other episodes.
     */
    public static void deleteAll(@NonNull Context context) {
        FileUtils.deleteQuietly(dir(context));
    }

    /** Forgets the transcripts of episodes that were removed. */
    @WorkerThread
    public static void delete(@NonNull Context context, @NonNull Collection<Long> feedItemIds) {
        for (long id : feedItemIds) {
            //noinspection ResultOfMethodCallIgnored
            file(context, id).delete();
        }
    }
}
