package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.jsoup.parser.Parser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the sponsors the show notes name (a "Sponsors" section, "brought to you by", an offer code,
 * an address such as {@code brand.com/show}) and the places where the transcript talks about them.
 * Names are compared loosely, because a speech recogniser misspells brands. Lines with a time in
 * them are chapter lists and are left out: {@link ChapterAdMatcher} reads those.
 */
final class ReaderNotes {

    /** Mark of a word the notes have nothing to say about. */
    static final int NOTHING = 1;
    /** A word of a sponsor's paragraph, or a sponsor's name standing alone. */
    static final int HINT = 2;
    /** A sponsor's name, address or code among other traces of the same sponsor. */
    static final int SPONSOR = 3;
    /** Between the first and the last of those traces. */
    static final int BETWEEN = 4;

    /** Pieces with ids below this are the vocabulary's most frequent words. */
    private static final int COMMON_BELOW = 2700;
    /** A single word that opens a line is only a name when it is rarer than this. */
    private static final int NAME_FROM = 6000;
    /** Traces of one sponsor this many words apart still belong together. */
    private static final int GAP = 80;
    /** Lines a "Sponsors" heading is good for. */
    private static final int SECTION = 14;
    private static final int MAX_JOINED = 26;
    private static final int MIN_NAME = 4;
    private static final int MAX_NAME = 24;

    private static final String W = "[\\p{L}\\p{N}_]";
    private static final String NW = "[^\\p{L}\\p{N}_]";
    private static final String NAME_WORD = "[A-Z0-9][\\p{L}\\p{N}_.&'+-]*";
    private static final Pattern TIME = Pattern.compile(
            "(?<![0-9:.$])(?:([0-9]{1,2}):)?([0-9]{1,3}):([0-9]{2})(?:\\.[0-9]+)?(?![0-9:])");
    private static final Pattern URL = Pattern.compile("(?:https?://)?(?:www\\.)?"
            + "((?:[a-z0-9-]+\\.)+(?:com|io|ai|co|org|net|fm|app|dev|us|uk|tv|health|xyz|so|me|bio"
            + "|studio|shop|store|gg|tech|au|ca|swiss|money))\\b(?:/([A-Za-z0-9_\\-/?=.]+))?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HEADING = Pattern.compile("^" + NW + "*(?:(?:episode|today.?s|our"
            + "|this episode.?s|show|featured|special|exclusive|season|podcast|thanks? to"
            + "|thank you to|a |big )" + NW + "*){0,5}(?:sponsors?|sponsored(?: links?)?(?: by)?"
            + "|partners?|(?:listener )?offers?|(?:promo|discount) codes?|deals|ads?"
            + "|advertisers?)\\b[^.!?]{0,25}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern OTHER_HEADING = Pattern.compile(
            "^" + NW + "*[A-Z][\\p{L}\\p{N}_' /&]{2,40}:?" + NW + "*$");
    private static final Pattern CUE = Pattern.compile("\\bsponsor(?:s|ed|ing)?\\b"
            + "|(?:brought|presented|supported) to you by"
            + "|(?:brought|presented|supported|powered) by|thanks to (?:our|the team|[A-Z])"
            + "|\\b(?:promo|offer|discount|coupon|bonus) code|\\buse (?:the |my |our )?code"
            + "|\\bcode:? [A-Z0-9]{3,}|[0-9] ?% ?off|\\$[0-9]+ off|free trial|free shipping"
            + "|special offer|exclusive offer");
    private static final Pattern SOCIAL = Pattern.compile("\\b(?:instagram|twitter|facebook"
            + "|linkedin|tiktok|youtube|subscribe|newsletter|merch|patreon|follow (?:us|me)"
            + "|email)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern NAME_AFTER = Pattern.compile("(?:brought to you by|presented by"
            + "|supported by|sponsored by|sponsors?:?|sponsor today is"
            + "|thanks to(?: our sponsors?:?)?|thank you to|partner,?|powered by) +"
            + "((?:the |our |our friends at )?(?:" + NAME_WORD + "(?: (?=[A-Z0-9]))?){1,4})");
    private static final Pattern NAME_BEFORE = Pattern.compile("((?:" + NAME_WORD + " ?){1,4})"
            + "(?:team )?(?:for sponsoring|" + NW + "+the sponsor of|" + NW + "+sponsor of)");
    private static final Pattern NAME_FIRST = Pattern.compile("^" + NW + "*((?:" + NAME_WORD
            + "[ ]?){1,4}?) ?(?::|\u2014|\u2013| - | is | are | has | makes | gives | helps |$)");
    private static final Pattern CODE = Pattern.compile("\\bcode:?" + NW + "+([A-Za-z0-9]{3,16})\\b");
    private static final Pattern PLAIN_WORD = Pattern.compile("[A-Za-z][A-Za-z']{3,}");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private static final Set<String> STOP = set("sponsor sponsors sponsored episode podcast show "
            + "today visit checkout check learn more free code promo offer listeners support about "
            + "this that with from your their will have when what https http www com org links link "
            + "website instagram twitter facebook youtube apple spotify patreon tiktok linkedin "
            + "email privacy policy choices adchoices megaphone simplecast acast omny omnystudio");
    private static final Set<String> FILLER = set("the our this that today todays use code get go "
            + "visit check out learn more thanks thank you big special free your for with and a an "
            + "sponsor sponsors sponsored episode podcast show link links new listeners exclusive "
            + "offer com http https www save off find follow join start try");
    private static final Set<String> NOT_NAMES = set("timestamps chapters disclaimer transcripts "
            + "transcript website errata credits resources references bonus");
    private static final Set<String> NOT_IN_HOST = set("www co com get try go my shop join your "
            + "info");
    /** Hosts and platforms every podcast links to. */
    private static final Set<String> PLATFORMS = set("megaphone simplecast acast omnystudio libsyn "
            + "buzzsprout podtrac art19 spotify apple youtube twitter facebook instagram patreon "
            + "tiktok linkedin linktr bit podcasts google amazon substack discord threads bsky "
            + "reddit wikipedia github nytimes youtu amzn geni redcircle supportingcast "
            + "podcastchoices pod transistor x wikimedia");

    private static final Pattern LINE_END = Pattern.compile(
            "<\\s*(?:br|/p|/li|/div|/h[0-9]|/tr)\\s*/?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");

    /** What the notes say about one sponsor. */
    static final class Sponsor {
        final Set<String> names = new HashSet<>();
        final Set<String> codes = new HashSet<>();
        /** The uncommon words of its paragraph. */
        final Set<String> blurb = new HashSet<>();
    }

    private static final class Trace {
        final int from;
        final int to;
        /** 'n' name, 'u' address, 'c' code, 'b' word of the blurb. */
        final char kind;
        final String word;

        Trace(int from, int to, char kind, String word) {
            this.from = from;
            this.to = to;
            this.kind = kind;
            this.word = word;
        }
    }

    private final WordPieces vocabulary;
    final List<Sponsor> sponsors = new ArrayList<>();

    /**
     * @param notes the show notes as plain text, one paragraph or list item per line
     * @param show  the podcast's name, so that it is not taken for a sponsor
     */
    ReaderNotes(@Nullable String notes, @Nullable String show, @NonNull WordPieces vocabulary) {
        this.vocabulary = vocabulary;
        if (notes == null) {
            return;
        }
        String own = squash(show == null ? "" : show);
        int section = 0;
        for (String line : notes.split("\n")) {
            if (line.trim().isEmpty()) {
                continue;
            }
            if (TIME.matcher(line).find()) {
                section = 0;
                continue;
            }
            boolean address = URL.matcher(line).find();
            if (line.length() < 80 && !address && HEADING.matcher(line).find()) {
                section = SECTION;
                continue;
            }
            if (section > 0 && !address && OTHER_HEADING.matcher(line).find()
                    && (line.trim().endsWith(":") || isUpper(line))) {
                section = 0;
            }
            section = Math.max(0, section - 1);
            read(line, section > 0, own);
        }
    }

    /** Show notes as they are in a feed as plain text that keeps its line breaks. */
    @NonNull
    static String plain(@NonNull String html) {
        String text = TAG.matcher(LINE_END.matcher(html).replaceAll("\n")).replaceAll("");
        // Twice, because many feeds escape their notes twice.
        text = Parser.unescapeEntities(Parser.unescapeEntities(text, false), false);
        return text.replace('\u00a0', ' ').replace("\u200b", "");
    }

    private void read(String line, boolean section, String own) {
        boolean cue = CUE.matcher(line).find();
        Set<String> names = new HashSet<>();
        boolean promo = false;
        Matcher url = URL.matcher(line);
        while (url.find()) {
            String name = hostName(url.group(1).toLowerCase(Locale.ROOT));
            if (name == null || url.start() > 0 && line.charAt(url.start() - 1) == '@'
                    || name.length() < MIN_NAME || own.contains(name) || name.contains(own)) {
                continue;
            }
            String path = url.group(2) == null ? "" : url.group(2);
            path = squash(path.split("/", 2)[0].split("\\?", 2)[0]);
            boolean mine = path.length() >= 3 && (own.contains(path)
                    || path.length() >= 5 && own.contains(path.substring(0, 5)));
            promo |= mine;
            if (cue || section || mine) {
                names.add(name);
            }
        }
        if (!cue && !section && !promo
                || names.isEmpty() && !cue && SOCIAL.matcher(line).find()) {
            return;
        }
        String text = URL.matcher(line).replaceAll(" ");
        names(NAME_AFTER, text, false, names);
        names(NAME_BEFORE, text, false, names);
        if (section || promo) {
            names(NAME_FIRST, text, true, names);
        }
        Set<String> codes = new HashSet<>();
        Matcher code = CODE.matcher(line);
        while (code.find()) {
            codes.add(code.group(1).toLowerCase(Locale.ROOT));
        }
        List<String> kept = new ArrayList<>();
        for (String name : names) {
            if (!own.contains(name) && !(own.length() >= 5 && name.contains(own))) {
                kept.add(name);
            }
        }
        Sponsor sponsor = null;
        if (kept.isEmpty()) {
            if (sponsors.isEmpty() || !section && codes.isEmpty()) {
                return;
            }
            sponsor = sponsors.get(sponsors.size() - 1);
        } else {
            for (Sponsor known : sponsors) {
                if (!Collections.disjoint(known.names, kept)) {
                    sponsor = known;
                    break;
                }
            }
            if (sponsor == null) {
                sponsor = new Sponsor();
                sponsors.add(sponsor);
            }
            sponsor.names.addAll(kept);
        }
        sponsor.codes.addAll(codes);
        Matcher word = PLAIN_WORD.matcher(text);
        while (word.find()) {
            String plain = strip(word.group().toLowerCase(Locale.ROOT));
            if (!STOP.contains(plain) && rank(plain) >= COMMON_BELOW) {
                sponsor.blurb.add(plain);
            }
        }
    }

    /** The part of an address that names its owner, or null for a platform. */
    @Nullable
    private static String hostName(String host) {
        String[] parts = host.split("\\.");
        String name = null;
        for (int i = 0; i < parts.length - 1; i++) {
            if (PLATFORMS.contains(parts[i])) {
                return null;
            }
            if (!NOT_IN_HOST.contains(parts[i])) {
                name = parts[i];
            }
        }
        return name == null ? null : squash(name);
    }

    private void names(Pattern pattern, String text, boolean first, Set<String> out) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            String written = matcher.group(1).trim();
            String name = squeeze(written);
            if (first && written.indexOf(' ') < 0
                    && (rank(written.toLowerCase(Locale.ROOT)) < NAME_FROM
                    || NOT_NAMES.contains(name))) {
                continue;
            }
            if (name.length() >= MIN_NAME && name.length() <= MAX_NAME && !FILLER.contains(name)
                    && !name.matches("[0-9]+")) {
                out.add(name);
            }
        }
    }

    private int rank(String word) {
        int id = vocabulary.id(word);
        return id < 0 ? Integer.MAX_VALUE : id;
    }

    /** One mark per word: {@link #NOTHING}, {@link #HINT}, {@link #SPONSOR}, {@link #BETWEEN}. */
    @NonNull
    int[] marks(@NonNull String[] words) {
        int n = words.length;
        int[] marks = new int[n];
        Arrays.fill(marks, NOTHING);
        String[] plain = new String[n];
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < n; i++) {
            plain[i] = squash(words[i]);
            Integer count = counts.get(plain[i]);
            counts.put(plain[i], count == null ? 1 : count + 1);
        }
        for (Sponsor sponsor : sponsors) {
            List<Trace> traces = traces(sponsor, plain, counts);
            int from = 0;
            int reached = 0;
            for (int i = 0; i < traces.size(); i++) {
                if (i > from && traces.get(i).from - reached > GAP) {
                    mark(traces.subList(from, i), marks);
                    from = i;
                    reached = 0;
                }
                reached = Math.max(reached, traces.get(i).to);
            }
            if (!traces.isEmpty()) {
                mark(traces.subList(from, traces.size()), marks);
            }
        }
        return marks;
    }

    private static List<Trace> traces(Sponsor sponsor, String[] words, Map<String, Integer> counts) {
        List<Trace> out = new ArrayList<>();
        for (int i = 0; i < words.length; i++) {
            if (words[i].isEmpty()) {
                continue;
            }
            StringBuilder joined = new StringBuilder();
            for (int k = i; k < Math.min(i + 4, words.length); k++) {
                joined.append(words[k]);
                if (joined.length() > MAX_JOINED) {
                    break;
                }
                if (joined.length() >= MIN_NAME && isName(joined.toString(), sponsor.names)) {
                    boolean address = k + 1 < words.length && words[k + 1].equals("dot");
                    out.add(new Trace(i, k, address ? 'u' : 'n', ""));
                    break;
                }
            }
            if (sponsor.codes.contains(words[i])) {
                for (int k = Math.max(0, i - 3); k < i; k++) {
                    if (words[k].equals("code")) {
                        out.add(new Trace(i, i, 'c', ""));
                        break;
                    }
                }
            }
            if (sponsor.blurb.contains(words[i]) && counts.get(words[i]) <= 6) {
                out.add(new Trace(i, i, 'b', words[i]));
            }
        }
        return out;
    }

    private static void mark(List<Trace> traces, int[] marks) {
        int names = 0;
        int addresses = 0;
        int codes = 0;
        Set<String> blurb = new HashSet<>();
        for (Trace trace : traces) {
            switch (trace.kind) {
                case 'n':
                    names++;
                    break;
                case 'u':
                    addresses++;
                    break;
                case 'c':
                    codes++;
                    break;
                default:
                    blurb.add(trace.word);
                    break;
            }
        }
        int score = 2 * Math.min(names, 3) + 3 * Math.min(addresses, 2) + 2 * Math.min(codes, 1)
                + Math.min(blurb.size(), 6);
        boolean strong = names + addresses + codes > 0 && score >= 4;
        int first = 0;
        while (names + addresses > 0 && first + 1 < traces.size() && traces.get(first).kind == 'b'
                && traces.get(first + 1).from - traces.get(first).to > 45) {
            first++;
        }
        List<Trace> kept = traces.subList(first, traces.size());
        for (Trace trace : kept) {
            for (int i = trace.from; i <= trace.to; i++) {
                raise(marks, i, strong && trace.kind != 'b' ? SPONSOR : HINT);
            }
        }
        if (strong) {
            int last = 0;
            for (Trace trace : kept) {
                last = Math.max(last, trace.to);
            }
            for (int i = kept.get(0).from; i <= last; i++) {
                if (marks[i] != SPONSOR) {
                    marks[i] = BETWEEN;
                }
            }
        }
    }

    private static void raise(int[] marks, int word, int mark) {
        marks[word] = Math.max(marks[word], mark);
    }

    private static boolean isName(String heard, Set<String> names) {
        for (String name : names) {
            int allowed = allowedEdits(name.length());
            if (name.charAt(0) == heard.charAt(0) && edits(name, heard, allowed) <= allowed) {
                return true;
            }
        }
        return false;
    }

    private static int allowedEdits(int length) {
        return length < 6 ? 0 : length < 8 ? 1 : length < 12 ? 2 : 3;
    }

    /** Edit distance, or {@code limit + 1} when it is above {@code limit}. */
    static int edits(@NonNull String a, @NonNull String b, int limit) {
        if (Math.abs(a.length() - b.length()) > limit) {
            return limit + 1;
        }
        int[] above = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            above[j] = j;
        }
        for (int i = 0; i < a.length(); i++) {
            int[] row = new int[b.length() + 1];
            row[0] = i + 1;
            int least = row[0];
            for (int j = 0; j < b.length(); j++) {
                row[j + 1] = Math.min(Math.min(above[j + 1], row[j]) + 1,
                        above[j] + (a.charAt(i) == b.charAt(j) ? 0 : 1));
                least = Math.min(least, row[j + 1]);
            }
            if (least > limit) {
                return limit + 1;
            }
            above = row;
        }
        return above[b.length()];
    }

    /** Lower-case letters and digits only. */
    private static String squash(String text) {
        StringBuilder out = new StringBuilder(text.length());
        String lower = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9') {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** A name as one word, filler at both ends dropped. */
    private static String squeeze(String name) {
        String[] words = SPACES.split(name.trim());
        int from = 0;
        int to = words.length;
        while (from < to && FILLER.contains(squash(words[from]))) {
            from++;
        }
        while (to > from && FILLER.contains(squash(words[to - 1]))) {
            to--;
        }
        StringBuilder out = new StringBuilder();
        for (int i = from; i < to; i++) {
            out.append(squash(words[i]));
        }
        return out.toString();
    }

    private static boolean isUpper(String line) {
        return line.equals(line.toUpperCase(Locale.ROOT))
                && !line.equals(line.toLowerCase(Locale.ROOT));
    }

    private static String strip(String word) {
        int end = word.length();
        while (end > 0 && word.charAt(end - 1) == '\'') {
            end--;
        }
        return word.substring(0, end);
    }

    private static Set<String> set(String words) {
        return new HashSet<>(Arrays.asList(words.split(" ")));
    }
}
