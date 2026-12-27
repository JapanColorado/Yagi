import dev.russell.yagi.core.adskip.SpliceAdDetector;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.Locale;
import java.util.StringJoiner;

/** Reads MP3 paths, one a line, and answers each with the seams the app's detector finds, as JSON. */
public class Seams {

    public static void main(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        for (String path = in.readLine(); path != null; path = in.readLine()) {
            String answer;
            try {
                SpliceAdDetector.Result found = SpliceAdDetector.detect(new File(path), () -> false);
                StringJoiner pieces = new StringJoiner(",", "[", "]");
                for (SpliceAdDetector.Stretch s : found.stretches) {
                    pieces.add(String.format(Locale.ROOT, "[%.3f,%.3f,%.3f]", s.startMs / 1000.0,
                            s.endMs / 1000.0, s.confidence));
                }
                answer = String.format(Locale.ROOT, "{\"mp3\":%b,\"duration\":%.3f,\"pieces\":%s}",
                        found.mp3, found.durationMs / 1000.0, pieces);
            } catch (Exception e) {
                answer = "{\"mp3\":false}";
            }
            System.out.println(answer);
            System.out.flush();
        }
    }
}
