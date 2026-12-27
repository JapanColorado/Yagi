package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.apache.commons.io.FileUtils;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import dev.russell.yagi.model.feed.Feed;

public class SpeechModelTest {

    private static final String URL = "https://models.example/rev/";
    private static final String ABC_SHA =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private static final String EMPTY_SHA =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File root;
    private final Map<String, String> served = new HashMap<>();
    /** Bytes after which the connection of a file breaks off. */
    private final Map<String, Integer> breaksAfter = new HashMap<>();
    private final List<String> requests = new ArrayList<>();
    private boolean rangesSupported = true;

    private final OkHttpClient http = new OkHttpClient.Builder()
            .addInterceptor(chain -> answer(chain.request())).build();

    @Before
    public void setUp() {
        root = new File(folder.getRoot(), "speech");
        served.put("a.onnx", "abc");
        served.put("b.txt", "abc");
    }

    private Response answer(Request request) {
        String name = request.url().toString().substring(URL.length());
        String range = request.header("Range");
        requests.add(name + (range == null ? "" : " " + range));
        String content = served.get(name);
        int code = content == null ? 404 : 200;
        String body = content == null ? "missing" : content;
        if (content != null && range != null && rangesSupported) {
            code = 206;
            body = body.substring(Integer.parseInt(range.replaceAll("[^0-9]", "")));
        }
        Integer end = breaksAfter.remove(name);
        ResponseBody responseBody = end == null
                ? ResponseBody.create(body, MediaType.get("application/octet-stream"))
                : ResponseBody.create(MediaType.get("application/octet-stream"), -1,
                        new okio.Buffer().writeUtf8(body.substring(0, end)));
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                .message("").body(responseBody).build();
    }

    private void install() throws IOException {
        SpeechModel.install(root, URL, Arrays.asList(
                new SpeechModel.ModelFile("a.onnx", 3, ABC_SHA),
                new SpeechModel.ModelFile("b.txt", 3, ABC_SHA)), http, null, Cancellation.NEVER);
    }

    private String installed(String name) throws IOException {
        File file = new File(new File(root, SpeechModel.NAME), name);
        return file.exists() ? FileUtils.readFileToString(file, "UTF-8") : null;
    }

    @Test
    public void installsEveryFileAndLeavesNothingElse() throws IOException {
        assertFalse(SpeechModel.isInstalled(root));
        List<Float> progress = new ArrayList<>();
        SpeechModel.install(root, URL, Arrays.asList(
                new SpeechModel.ModelFile("a.onnx", 3, ABC_SHA),
                new SpeechModel.ModelFile("b.txt", 3, ABC_SHA)), http, progress::add,
                Cancellation.NEVER);
        assertTrue(SpeechModel.isInstalled(root));
        assertEquals("abc", installed("a.onnx"));
        assertEquals("abc", installed("b.txt"));
        assertEquals(Arrays.asList(0.5f, 1f), progress);
        assertEquals(1, root.list().length);
    }

    @Test
    public void aFileWithOtherContentIsNotInstalled() throws IOException {
        served.put("b.txt", "abd");
        assertThrows(IOException.class, this::install);
        assertFalse(SpeechModel.isInstalled(root));
        // The good file is kept, the other one fetched again in full.
        served.put("b.txt", "abc");
        install();
        assertTrue(SpeechModel.isInstalled(root));
        assertEquals(Arrays.asList("a.onnx", "b.txt", "b.txt"), requests);
    }

    @Test
    public void aFileOfAnotherLengthIsRefusedBeforeItIsWritten() throws IOException {
        served.put("a.onnx", "<html>sign in to this network</html>");
        assertThrows(IOException.class, this::install);
        served.put("a.onnx", "abc");
        install();
        assertEquals(Arrays.asList("a.onnx", "a.onnx", "b.txt"), requests);
        assertEquals("abc", installed("a.onnx"));
    }

    @Test
    public void aBrokenDownloadGoesOnWhereItStopped() throws IOException {
        breaksAfter.put("a.onnx", 2);
        assertThrows(IOException.class, this::install);
        assertFalse(SpeechModel.isInstalled(root));
        install();
        assertEquals(Arrays.asList("a.onnx", "a.onnx bytes=2-", "b.txt"), requests);
        assertEquals("abc", installed("a.onnx"));
    }

    @Test
    public void aBrokenDownloadStartsOverWhenTheServerKnowsNoRanges() throws IOException {
        rangesSupported = false;
        breaksAfter.put("a.onnx", 2);
        assertThrows(IOException.class, this::install);
        install();
        assertEquals("abc", installed("a.onnx"));
    }

    @Test
    public void aMissingFileOrACancelledRunInstallsNothing() {
        served.remove("b.txt");
        assertThrows(IOException.class, this::install);
        assertThrows(IOException.class, () -> SpeechModel.install(root, URL,
                SpeechModel.FILES, http, null, () -> true));
        assertFalse(SpeechModel.isInstalled(root));
    }

    @Test
    public void onlyModelsOfEarlierVersionsAreOld() throws IOException {
        assertTrue(SpeechModel.oldModels(root).isEmpty());
        File vosk = new File(root, "vosk-model-small-en-us-0.15");
        FileUtils.writeStringToFile(new File(vosk, "am/final.mdl"), "old", "UTF-8");
        FileUtils.writeStringToFile(new File(vosk, ".installed"), "", "UTF-8");
        assertFalse(SpeechModel.isInstalled(root));
        breaksAfter.put("b.txt", 1);
        assertThrows(IOException.class, this::install);
        assertEquals(Arrays.asList(vosk), SpeechModel.oldModels(root));
        SpeechModel.deleteOldModels(root);
        assertFalse(vosk.exists());
        // The new model's unfinished download is not taken for an old model ...
        install();
        assertEquals("b.txt bytes=1-", requests.get(requests.size() - 1));
        // ... and neither is the model.
        SpeechModel.deleteOldModels(root);
        assertTrue(SpeechModel.isInstalled(root));
        assertEquals("abc", installed("b.txt"));
    }

    @Test
    public void aModelWithAMissingOrShortFileIsNotOpened() throws IOException {
        File dir = folder.newFolder("model");
        assertThrows(IOException.class, () -> SpeechModel.requireComplete(dir));
        assertNull(installed("a.onnx"));
    }

    @Test
    public void theModelIsFetchedFromOnePinnedRevision() {
        assertTrue(SpeechModel.URL.matches(
                "https://huggingface\\.co/k2-fsa/[^/]+/resolve/[0-9a-f]{40}/"));
        for (SpeechModel.ModelFile file : SpeechModel.FILES) {
            assertTrue(file.name, file.sha256.matches("[0-9a-f]{64}") && file.size > 0);
        }
    }

    @Test
    public void sha256OfAFile() throws IOException {
        assertEquals(EMPTY_SHA, SpeechModel.sha256(folder.newFile()));
    }

    private static Feed feedIn(String language) {
        Feed feed = new Feed();
        feed.setLanguage(language);
        return feed;
    }

    @Test
    public void understandsEnglishAndFeedsThatNameNoLanguage() {
        assertTrue(SpeechModel.understands(feedIn("en")));
        assertTrue(SpeechModel.understands(feedIn("en-us")));
        assertTrue(SpeechModel.understands(feedIn(" EN-GB ")));
        assertTrue(SpeechModel.understands(feedIn(null)));
        assertTrue(SpeechModel.understands(feedIn("")));
        assertTrue(SpeechModel.understands(null));
    }

    @Test
    public void doesNotUnderstandOtherLanguages() {
        assertFalse(SpeechModel.understands(feedIn("ja")));
        assertFalse(SpeechModel.understands(feedIn("de-DE")));
    }
}
