package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The uncased WordPiece vocabulary of BERT: a word becomes the ids of its longest known pieces.
 * Splitting is ASCII-minded (letters and digits stay together, every other character stands
 * alone), which is what the reader was trained with. Not thread-safe (it caches words).
 */
final class WordPieces {

    static final int UNKNOWN = 100;

    private final Map<String, Integer> ids = new HashMap<>(45_000);
    private final Map<String, int[]> cache = new HashMap<>();

    /** Reads a {@code vocab.txt}, one piece per line; does not close the stream. */
    WordPieces(@NonNull InputStream vocabulary) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(vocabulary, Charset.forName("UTF-8")));
        String line = reader.readLine();
        while (line != null) {
            ids.put(line, ids.size());
            line = reader.readLine();
        }
    }

    /** The id of a whole piece, or {@code -1}; frequent words have small ids. */
    int id(@NonNull String piece) {
        Integer id = ids.get(piece);
        return id == null ? -1 : id;
    }

    /** The pieces of one word as it stands in a transcript, punctuation included. */
    @NonNull
    int[] encode(@NonNull String word) {
        int[] known = cache.get(word);
        if (known != null) {
            return known;
        }
        String text = plain(word);
        int[] out = new int[text.length()];
        int n = 0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            int end = i + 1;
            if (isAlphanumeric(c)) {
                while (end < text.length() && isAlphanumeric(text.charAt(end))) {
                    end++;
                }
            }
            n = pieces(text.substring(i, end), out, n);
            i = end;
        }
        int[] result = java.util.Arrays.copyOf(out, n);
        cache.put(word, result);
        return result;
    }

    /** Longest match first; a run with a part that is not in the vocabulary is one unknown. */
    private int pieces(String run, int[] out, int n) {
        int at = n;
        int from = 0;
        while (from < run.length()) {
            int to = run.length();
            int id = -1;
            while (to > from) {
                id = id(from > 0 ? "##" + run.substring(from, to) : run.substring(0, to));
                if (id >= 0) {
                    break;
                }
                to--;
            }
            if (id < 0) {
                out[n] = UNKNOWN;
                return n + 1;
            }
            out[at++] = id;
            from = to;
        }
        return at;
    }

    /** Lower case without accents. */
    @NonNull
    static String plain(@NonNull String word) {
        String text = word.toLowerCase(Locale.ROOT);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 127) {
                String split = Normalizer.normalize(text, Normalizer.Form.NFD);
                StringBuilder kept = new StringBuilder(split.length());
                for (int k = 0; k < split.length(); k++) {
                    if (Character.getType(split.charAt(k)) != Character.NON_SPACING_MARK) {
                        kept.append(split.charAt(k));
                    }
                }
                return kept.toString();
            }
        }
        return text;
    }

    static boolean isAlphanumeric(char c) {
        return c >= 'a' && c <= 'z' || c >= '0' && c <= '9';
    }
}
