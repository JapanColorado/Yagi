package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes a transcript word the way a recogniser without punctuation hears it, so that published
 * transcripts ("Example.com/show", "20%") and the phone's own ("example dot com slash show",
 * "twenty percent") read alike to {@link AdReader}. Must stay identical to {@code spoken.py},
 * which prepared the reader's training text.
 */
final class SpokenWords {

    private static final String[] ONES = ("zero one two three four five six seven eight nine ten "
            + "eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen")
            .split(" ");
    private static final String[] TENS =
            "x x twenty thirty forty fifty sixty seventy eighty ninety".split(" ");

    private static final Pattern ADDRESS_DOT = Pattern.compile("(?<=[a-z0-9])\\.(?=(?:com|org|net|"
            + "io|ai|co|fm|app|dev|tv|me|gov|edu|uk|us|tech|xyz|shop|store|health)(?![a-z0-9]))");
    private static final Pattern DOLLARS = Pattern.compile("\\$([0-9][0-9,]*(?:\\.[0-9]+)?)");
    private static final Pattern NUMBER = Pattern.compile("[0-9][0-9,]*(?:\\.[0-9]+)?");
    private static final Pattern NOT_SPOKEN = Pattern.compile("[^a-z0-9' ]+");

    private SpokenWords() {
    }

    /** The spoken words of one written word; none for lone punctuation. */
    @NonNull
    static List<String> of(@NonNull String word) {
        String text = WordPieces.plain(word.replace('\u2019', '\''));
        String dotted = ADDRESS_DOT.matcher(text).replaceAll(" dot ");
        if (!dotted.equals(text)) {
            dotted = dotted.replace("/", " slash ");
        }
        text = DOLLARS.matcher(dotted).replaceAll("$1 dollars ");
        text = text.replace("%", " percent ").replace("&", " and ").replace("@", " at ");
        Matcher number = NUMBER.matcher(text);
        StringBuilder spelled = new StringBuilder();
        int from = 0;
        while (number.find()) {
            spelled.append(text, from, number.start()).append(' ')
                    .append(number(number.group())).append(' ');
            from = number.end();
        }
        spelled.append(text, from, text.length());
        List<String> out = new ArrayList<>(2);
        for (String part : NOT_SPOKEN.matcher(spelled).replaceAll(" ").split(" ")) {
            int start = 0;
            int end = part.length();
            while (start < end && part.charAt(start) == '\'') {
                start++;
            }
            while (end > start && part.charAt(end - 1) == '\'') {
                end--;
            }
            if (end > start) {
                out.add(part.substring(start, end));
            }
        }
        return out;
    }

    private static String number(String written) {
        String digits = written.replace(",", "");
        int point = digits.indexOf('.');
        String whole = point < 0 ? digits : digits.substring(0, point);
        String fraction = point < 0 ? "" : digits.substring(point + 1);
        if (whole.length() > 9) {
            return digits(whole);
        }
        int n = Integer.parseInt(whole);
        String spoken;
        boolean year = whole.length() == 4 && written.indexOf(',') < 0 && fraction.isEmpty()
                && n > 1100 && n < 2100 && n % 1000 >= 10;
        if (year) {
            int rest = n % 100;
            spoken = cardinal(n / 100) + " " + (rest == 0 ? "hundred"
                    : rest < 10 ? "oh " + ONES[rest] : cardinal(rest));
        } else if (whole.length() > 1 && whole.charAt(0) == '0') {
            spoken = digits(whole);
        } else {
            spoken = cardinal(n);
        }
        return fraction.isEmpty() ? spoken : spoken + " point " + digits(fraction);
    }

    private static String digits(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            out.append(i > 0 ? " " : "").append(ONES[text.charAt(i) - '0']);
        }
        return out.toString();
    }

    private static String cardinal(int n) {
        if (n < 20) {
            return ONES[n];
        }
        if (n < 100) {
            return TENS[n / 10] + (n % 10 > 0 ? " " + ONES[n % 10] : "");
        }
        if (n < 1000) {
            return ONES[n / 100] + " hundred" + rest(n % 100);
        }
        if (n < 1_000_000) {
            return cardinal(n / 1000) + " thousand" + rest(n % 1000);
        }
        return cardinal(n / 1_000_000) + " million" + rest(n % 1_000_000);
    }

    private static String rest(int n) {
        return n > 0 ? " " + cardinal(n) : "";
    }
}
