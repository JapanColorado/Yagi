package dev.russell.yagi.core.adskip;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.BufferedOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.transcript.Transcript;
import dev.russell.yagi.parser.feed.transcript.TranscriptParser;

/**
 * The ad-detection bench: runs the app's own detectors over the bench episodes and writes what each
 * method found to DATA/out/<id>.json, for score.py to compare with the labels.
 *
 * <pre>
 *   java Bench extract [ids]   decode every episode with ffmpeg into DATA/frames/<id>.bin
 *   java Bench run [ids]       detect; -Dclaude=true calls the API for replies not cached yet
 * </pre>
 * Knobs: -Dmodel=claude-haiku-5-5 -Deffort=medium -Dthreads=8 -Ddata=~/.cache/yagi-adbench
 */
public final class Bench {

    static final String DATA = System.getProperty("data",
            System.getProperty("user.home") + "/.cache/yagi-adbench");
    static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    static final AtomicLong IN_TOKENS = new AtomicLong();
    static final AtomicLong OUT_TOKENS = new AtomicLong();

    public static void main(String[] args) throws Exception {
        String cmd = args[0];
        Set<String> only = new HashSet<>();
        for (int i = 1; i < args.length; i++) {
            only.add(args[i]);
        }
        JsonArray manifest = JsonParser.parseString(read(new File(DATA, "manifest.json")))
                .getAsJsonArray();
        List<JsonObject> eps = new ArrayList<>();
        for (JsonElement e : manifest) {
            JsonObject ep = e.getAsJsonObject();
            if (only.isEmpty() || only.contains(ep.get("id").getAsString())
                    || only.contains(ep.get("show").getAsString())) {
                eps.add(ep);
            }
        }
        int threads = Integer.getInteger("threads", 8);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        for (JsonObject ep : eps) {
            futures.add(pool.submit(() -> {
                String id = ep.get("id").getAsString();
                try {
                    if (cmd.equals("extract")) {
                        extract(ep);
                    } else {
                        run(ep);
                    }
                } catch (Exception ex) {
                    System.err.println(id + ": " + ex);
                    ex.printStackTrace();
                }
                return null;
            }));
        }
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();
        if (IN_TOKENS.get() > 0) {
            System.err.println("Claude tokens: in " + IN_TOKENS.get() + " out " + OUT_TOKENS.get());
        }
    }

    // ---- features ----

    static File framesFile(String id) {
        return new File(DATA, "frames/" + id + ".bin");
    }

    static void extract(JsonObject ep) throws Exception {
        String id = ep.get("id").getAsString();
        File out = framesFile(id);
        if (out.exists()) {
            return;
        }
        out.getParentFile().mkdirs();
        Process p = new ProcessBuilder("ffmpeg", "-v", "error", "-i", ep.get("audio").getAsString(),
                "-ac", "1", "-ar", "16000", "-f", "f32le", "-")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        AudioFeatureExtractor extractor = new AudioFeatureExtractor();
        try (InputStream in = new BufferedInputStream(p.getInputStream(), 1 << 16)) {
            byte[] buf = new byte[4 * 16000];
            float[] samples = new float[16000];
            int carry = 0;
            while (true) {
                int n = in.read(buf, carry, buf.length - carry);
                if (n < 0) {
                    break;
                }
                int total = carry + n;
                int count = total / 4;
                ByteBuffer.wrap(buf, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                        .get(samples, 0, count);
                extractor.accept(samples, 0, count);
                carry = total - count * 4;
                System.arraycopy(buf, count * 4, buf, 0, carry);
            }
        }
        p.waitFor();
        List<FeatureFrame> frames = extractor.finish();
        File tmp = new File(out.getPath() + ".part");
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            for (FeatureFrame f : frames) {
                o.writeLong(f.startMs);
                o.writeLong(f.centerMs);
                o.writeFloat(f.rmsDb);
                o.writeFloat(f.crest);
                o.writeFloat(f.centroidHz);
                o.writeFloat(f.flatness);
                o.writeFloat(f.rolloffHz);
                o.writeFloat(f.zcr);
                o.writeFloat(f.flux);
                o.writeFloat(f.lowBandRatio);
                o.writeFloat(f.floorDb);
                o.writeFloat(f.floorFlatness);
                for (float b : f.bands) {
                    o.writeFloat(b);
                }
            }
        }
        tmp.renameTo(out);
        System.err.println("frames " + id + " " + frames.size());
    }

    static List<FeatureFrame> loadFrames(String id) throws IOException {
        List<FeatureFrame> frames = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new FileInputStream(framesFile(id)), 1 << 16))) {
            while (true) {
                long start;
                try {
                    start = in.readLong();
                } catch (EOFException e) {
                    break;
                }
                long center = in.readLong();
                float[] v = new float[10];
                for (int i = 0; i < v.length; i++) {
                    v[i] = in.readFloat();
                }
                float[] bands = new float[FeatureFrame.BAND_COUNT];
                for (int i = 0; i < bands.length; i++) {
                    bands[i] = in.readFloat();
                }
                frames.add(new FeatureFrame(start, center, v[0], v[1], v[2], v[3], v[4], v[5], v[6],
                        v[7], v[8], v[9], bands));
            }
        }
        return frames;
    }

    // ---- detection ----

    static void run(JsonObject ep) throws Exception {
        String id = ep.get("id").getAsString();
        long durationMs = (long) (ep.get("duration").getAsDouble() * 1000);
        String podcast = str(ep, "podcast");
        String title = str(ep, "title");
        Map<String, List<AdSegment>> out = new LinkedHashMap<>();
        Map<String, Object> info = new LinkedHashMap<>();

        List<AdSegment> audio = new ArrayList<>();
        if (framesFile(id).exists()) {
            audio = new AdDetector().detect(loadFrames(id), durationMs, 1);
        }
        out.put("audio", audio);

        Map<String, List<TranscriptLine>> sources = new LinkedHashMap<>();
        String base = ep.get("audio").getAsString().replaceAll("\\.mp3$", "");
        // What the phone hears; "vosk" is the recogniser the app used before, for older data.
        for (String recognizer : new String[]{"phone", "vosk"}) {
            File vtt = new File(base + "." + recognizer + ".vtt");
            if (vtt.exists()) {
                sources.put(recognizer, linesOf(read(vtt), "text/vtt"));
            }
        }
        if (ep.has("transcript_file") && !ep.get("transcript_file").isJsonNull()) {
            List<TranscriptLine> pub = linesOf(read(new File(ep.get("transcript_file").getAsString())),
                    str(ep, "transcript_mime"));
            boolean fits = !pub.isEmpty() && TranscriptLines.fitsEpisode(pub, durationMs);
            info.put("pub_lines", pub.size());
            info.put("pub_fits", fits);
            if (!pub.isEmpty()) {
                info.put("pub_end_s", pub.get(pub.size() - 1).getEndMs() / 1000);
            }
            if (fits) {
                sources.put("pub", pub);
            }
        }
        String host = hostOf(str(ep, "link"));
        for (Map.Entry<String, List<TranscriptLine>> source : sources.entrySet()) {
            String name = source.getKey();
            List<TranscriptLine> lines = source.getValue();
            long[] span = TranscriptLines.span(lines);
            List<AdSegment> heur = new TranscriptAdHeuristic().detect(lines,
                    TranscriptAdHeuristic.selfNames(podcast, host), 1);
            out.put(name + "_heur", heur);
            AdTalk talk = AdTalk.of(lines);
            out.put("audio+" + name + "_heur", combine(audio,
                    new TranscriptReading(TranscriptReading.METHOD_OFFLINE, heur, span, talk)));
            List<AdSegment> claude = claude(lines, podcast, title, ep);
            if (claude != null) {
                out.put(name + "_claude", claude);
                out.put("audio+" + name + "_claude", combine(audio,
                        new TranscriptReading(TranscriptReading.METHOD_CLAUDE, claude, span, talk)));
            }
        }

        JsonObject json = new JsonObject();
        JsonObject methods = new JsonObject();
        for (Map.Entry<String, List<AdSegment>> m : out.entrySet()) {
            JsonArray arr = new JsonArray();
            for (AdSegment s : m.getValue()) {
                JsonObject o = new JsonObject();
                o.addProperty("start", s.getStartMs() / 1000.0);
                o.addProperty("end", s.getEndMs() / 1000.0);
                o.addProperty("source", s.getSource().name());
                o.addProperty("conf", Math.round(s.getConfidence() * 1000) / 1000.0);
                arr.add(o);
            }
            methods.add(m.getKey(), arr);
        }
        json.add("methods", methods);
        json.add("info", GSON.toJsonTree(info));
        File f = new File(DATA, "out/" + suffix() + "/" + id + ".json");
        f.getParentFile().mkdirs();
        Files.writeString(f.toPath(), GSON.toJson(json));
        System.err.println("ran " + id);
    }

    /** Output folder per configuration, so variants can be scored side by side. */
    static String suffix() {
        return System.getProperty("tag", "base");
    }

    static List<AdSegment> combine(List<AdSegment> audio, TranscriptReading reading) {
        TranscriptAdFusion.Config c = reading.fusionConfig();
        String prefix = TranscriptReading.METHOD_CLAUDE.equals(reading.getMethod()) ? "c." : "h.";
        c = new TranscriptAdFusion.Config(
                Float.parseFloat(System.getProperty(prefix + "unsup", "" + c.unsupportedFactor)),
                Float.parseFloat(System.getProperty(prefix + "quiet", "" + c.quietFactor)),
                c.supportWeight, c.keepOverhangMs);
        List<AdSegment> all = new ArrayList<>(TranscriptAdFusion.fuse(audio, reading.getSegments(),
                reading.getSpan(), reading.getAdTalk(), c));
        return AdSegmentMerger.merge(all);
    }

    static List<TranscriptLine> linesOf(String text, String mime) {
        Transcript t = TranscriptParser.parse(text, mime);
        return TranscriptLines.of(t);
    }

    // ---- Claude ----

    static List<AdSegment> claude(List<TranscriptLine> lines, String podcast, String title,
                                  JsonObject ep) throws Exception {
        String model = System.getProperty("model", ClaudeAdPrompt.MODEL);
        String effort = System.getProperty("effort", ClaudeAdClient.DEFAULT_EFFORT);
        List<AdSegment> out = new ArrayList<>();
        for (List<TranscriptLine> chunk : ClaudeAdPrompt.chunks(lines)) {
            String notes = Boolean.parseBoolean(System.getProperty("notes", "true")) ? org.jsoup.Jsoup.parse(
                    str(ep, "description") == null ? "" : str(ep, "description")).text() : null;
            String body = ClaudeAdPrompt.requestBody(chunk, podcast, title, notes, effort);
            JsonObject b = JsonParser.parseString(body).getAsJsonObject();
            b.addProperty("model", model);
            String system = System.getProperty("system");
            if (system != null) {
                b.addProperty("system", read(new File(system)));
            }
            body = b.toString();
            // -Dreads=N asks N times (the answers vary) and keeps every ad any answer found.
            int reads = Integer.getInteger("reads", ClaudeAdClient.READS);
            for (int r = 1; r <= reads; r++) {
                String response = cachedPost(body, r == 1 ? "" : "#" + r);
                if (response == null) {
                    return null;
                }
                try {
                    out.addAll(ClaudeAdPrompt.toSegments(ClaudeAdPrompt.parseResponse(response),
                            chunk, 1));
                } catch (ClaudeException e) {
                    System.err.println(ep.get("id").getAsString() + ": " + e.getMessage());
                    return null;
                }
            }
        }
        return out;
    }

    static String cachedPost(String body, String salt) throws Exception {
        File cache = new File(DATA, "claude/" + sha(body + salt) + ".json");
        if (cache.exists()) {
            return read(cache);
        }
        if (!Boolean.getBoolean("claude")) {
            return null;
        }
        String key = System.getenv("ANTHROPIC_API_KEY");
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
        for (int attempt = 1; attempt <= 4; attempt++) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(ClaudeAdClient.MESSAGES_URL))
                    .timeout(Duration.ofSeconds(300))
                    .header("x-api-key", key)
                    .header("anthropic-version", ClaudeAdClient.API_VERSION)
                    .header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200) {
                long[] usage = ClaudeAdPrompt.usage(res.body());
                IN_TOKENS.addAndGet(usage[0]);
                OUT_TOKENS.addAndGet(usage[1]);
                cache.getParentFile().mkdirs();
                Files.writeString(cache.toPath(), res.body());
                return res.body();
            }
            System.err.println("HTTP " + res.statusCode() + " " + res.body().substring(0,
                    Math.min(300, res.body().length())));
            if (!ClaudeAdClient.isRetryable(res.statusCode())) {
                return null;
            }
            Thread.sleep(5000L * attempt);
        }
        return null;
    }

    // ---- utilities ----

    static String sha(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            sb.append(String.format("%02x", d[i]));
        }
        return sb.toString();
    }

    static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : null;
    }

    static String hostOf(String link) {
        if (link == null) {
            return null;
        }
        try {
            return URI.create(link.trim()).getHost();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
