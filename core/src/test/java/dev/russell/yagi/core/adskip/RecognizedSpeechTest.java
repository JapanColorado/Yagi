package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import dev.russell.yagi.model.transcript.Transcript;
import dev.russell.yagi.model.transcript.TranscriptSegment;
import dev.russell.yagi.parser.feed.transcript.TranscriptParser;

public class RecognizedSpeechTest {

    private static final int RATE = SpeechPieces.RATE;

    /** A piece from alternating tokens and times in seconds. */
    private static RecognizedSpeech.Piece piece(double startSec, Object... tokenTime) {
        String[] tokens = new String[tokenTime.length / 2];
        float[] times = new float[tokens.length];
        for (int i = 0; i < tokens.length; i++) {
            tokens[i] = (String) tokenTime[2 * i];
            times[i] = ((Number) tokenTime[2 * i + 1]).floatValue();
        }
        return RecognizedSpeech.Piece.of((long) (startSec * RATE), tokens, times);
    }

    private static RecognizedSpeech speech(RecognizedSpeech.Piece... pieces) {
        return RecognizedSpeech.join(Arrays.asList(pieces));
    }

    private static String describe(RecognizedSpeech speech) {
        StringBuilder out = new StringBuilder();
        for (RecognizedSpeech.Word word : speech.words) {
            out.append(word.text).append(' ').append(word.startMs).append('-').append(word.endMs)
                    .append("; ");
        }
        return out.toString();
    }

    private static String cuesOf(RecognizedSpeech speech) {
        StringBuilder out = new StringBuilder();
        for (TranscriptSegment cue : speech.toTranscript().getSegments()) {
            out.append(cue.getText()).append(" | ");
        }
        return out.toString();
    }

    @Test
    public void tokensBecomeLowerCaseWordsWithEpisodeTimes() {
        assertEquals("brought 121000-121440; to 121480-121600; you're 121640-121880; ",
                describe(speech(piece(120, " BR", 1.0, "OUGHT", 1.32, " TO", 1.48,
                        " YOU", 1.64, "'", 1.72, "RE", 1.76))));
    }

    @Test
    public void bothSpellingsOfTheWordStartAreUnderstood() {
        assertEquals("dot 0-120; com 200-360; ", describe(speech(
                piece(0, "\u2581DOT", 0.0, "\u2581", 0.2, "COM", 0.24))));
    }

    @Test
    public void aPieceMayStartInsideAWord() {
        assertEquals("ing 0-120; now 400-520; ",
                describe(speech(piece(0, "ING", 0.0, " NOW", 0.4))));
    }

    @Test
    public void marksThatAreNotWordsAreLeftOut() {
        assertEquals("a 0-120; b 400-520; ", describe(speech(
                piece(0, " A", 0.0, "<unk>", 0.2, " ", 0.3, " B", 0.4))));
    }

    @Test
    public void piecesAreJoinedInOrderHoweverTheyArrive() {
        RecognizedSpeech speech = speech(piece(26.5, " LATER", 0.5), piece(0, " FIRST", 1));
        assertEquals("first 1000-1120; later 27000-27120; ", describe(speech));
    }

    @Test
    public void aPauseEndsACueAndAPieceDoesNot() {
        assertEquals("one two | three | ", cuesOf(speech(
                piece(0, " ONE", 1.0), piece(1.5, " TWO", 0.0, " THREE", 1.4))));
    }

    @Test
    public void aLongCueEndsAtTheNextSmallPause() {
        Object[] tokens = new Object[60];
        for (int i = 0; i < 30; i++) {
            tokens[2 * i] = " W" + i;
            // A word every 0.4 s (0.28 s apart), and 0.4 s apart before words 10 and 20.
            tokens[2 * i + 1] = 0.4 * i + 0.12 * (i / 10);
        }
        List<TranscriptSegment> cues = speech(piece(0, tokens)).toTranscript().getSegments();
        assertEquals(2, cues.size());
        assertTrue(cues.get(1).getText().startsWith("w20 "));
    }

    @Test
    public void speechWithoutPausesIsStillCut() {
        Object[] tokens = new Object[400];
        for (int i = 0; i < 200; i++) {
            tokens[2 * i] = " W";
            tokens[2 * i + 1] = 0.2 * i;
        }
        for (TranscriptSegment cue : speech(piece(0, tokens)).toTranscript().getSegments()) {
            assertTrue(cue.getEndMs() - cue.getStartMs() <= RecognizedSpeech.MAX_CUE_MS);
        }
    }

    @Test
    public void nothingHeardIsEmpty() {
        assertTrue(RecognizedSpeech.join(Collections.emptyList()).isEmpty());
        assertTrue(speech(piece(0), RecognizedSpeech.Piece.of(5, null, null)).isEmpty());
    }

    @Test
    public void theVttParsesBackIntoTheSameCues() {
        RecognizedSpeech speech = speech(piece(3600, " HELLO", 1.24, " THERE", 1.52, " BYE", 9));
        String vtt = speech.toVtt();
        assertTrue(vtt, vtt.contains("01:00:01.240 --> 01:00:01.640\nhello there\n"));
        Transcript parsed = TranscriptParser.parse(vtt, "text/vtt");
        assertEquals(2, parsed.getSegments().size());
        assertEquals("bye", parsed.getSegments().get(1).getText());
        assertEquals(3_609_000, parsed.getSegments().get(1).getStartMs());
    }
}
