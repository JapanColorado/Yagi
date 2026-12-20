package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import dev.russell.yagi.model.transcript.Transcript;
import dev.russell.yagi.model.transcript.TranscriptSegment;

public class RecognizedSpeechTest {

    private static String result(Object... wordStartEnd) {
        StringBuilder json = new StringBuilder("{\"result\": [");
        for (int i = 0; i < wordStartEnd.length; i += 3) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"conf\": 1.0, \"word\": \"").append(wordStartEnd[i])
                    .append("\", \"start\": ").append(wordStartEnd[i + 1])
                    .append(", \"end\": ").append(wordStartEnd[i + 2]).append('}');
        }
        return json.append("], \"text\": \"\"}").toString();
    }

    @Test
    public void eachResultIsOneCueWithEpisodeTimes() {
        RecognizedSpeech.Piece piece = new RecognizedSpeech.Piece(120_000);
        piece.addResult(result("brought", 1.0, 1.4, "to", 1.4, 1.5, "you", 1.5, 1.8));
        piece.addResult(result("by", 3.0, 3.2));
        Transcript transcript = RecognizedSpeech.join(Collections.singletonList(piece), 3000)
                .toTranscript();
        List<TranscriptSegment> cues = transcript.getSegments();
        assertEquals(2, cues.size());
        assertEquals(121_000, cues.get(0).getStartMs());
        assertEquals(121_800, cues.get(0).getEndMs());
        assertEquals("brought to you", cues.get(0).getText());
        assertEquals("by", cues.get(1).getText());
    }

    @Test
    public void wordsInTheOverlapAreKeptOnceFromTheNearerPiece() {
        // Piece 0 covers 0..123 s, piece 1 starts at 120 s; the cut is at 121.5 s.
        RecognizedSpeech.Piece first = new RecognizedSpeech.Piece(0);
        first.addResult(result("before", 119.0, 119.5, "overlap", 120.5, 121.0,
                "late", 122.0, 122.4));
        RecognizedSpeech.Piece second = new RecognizedSpeech.Piece(120_000);
        second.addResult(result("overlap", 0.5, 1.0, "late", 2.0, 2.4, "after", 5.0, 5.5));
        Transcript transcript = RecognizedSpeech.join(Arrays.asList(second, first), 3000)
                .toTranscript();
        StringBuilder words = new StringBuilder();
        for (TranscriptSegment cue : transcript.getSegments()) {
            words.append(cue.getText()).append(" | ");
        }
        assertEquals("before overlap | late after | ", words.toString());
    }

    @Test
    public void emptyAndBrokenResultsAreIgnored() {
        RecognizedSpeech.Piece piece = new RecognizedSpeech.Piece(0);
        piece.addResult("{\"text\": \"\"}");
        piece.addResult("not json");
        piece.addResult(null);
        assertTrue(RecognizedSpeech.join(Collections.singletonList(piece), 3000).isEmpty());
    }

    @Test
    public void theVttParsesBackIntoTheSameCues() {
        RecognizedSpeech.Piece piece = new RecognizedSpeech.Piece(3_600_000);
        piece.addResult(result("hello", 1.25, 1.5, "there", 1.5, 2.0));
        String vtt = RecognizedSpeech.join(Collections.singletonList(piece), 3000).toVtt();
        assertTrue(vtt, vtt.contains("01:00:01.250 --> 01:00:02.000\nhello there\n"));
    }
}
