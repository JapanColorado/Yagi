"""Finds the sponsors named in the show notes, and where the transcript talks about them.

ReaderNotes.java does the same in the app; any change here has to be made there too.
"""

import collections
import re

from feeds import TIME

TLD = (
    "com|io|ai|co|org|net|fm|app|dev|us|uk|tv|health|xyz|so|me|bio|studio|shop|store|gg|tech|"
    "money|au|ca|swiss"
)
URL = re.compile(
    r"(?:https?://)?(?:www\.)?((?:[a-z0-9-]+\.)+(?:" + TLD + r"))\b(?:/([A-Za-z0-9_\-/?=.]+))?",
    re.I,
)
SECTION = re.compile(
    r"^\W*(?:(?:episode|today.?s|our|this episode.?s|show|featured|special|exclusive|season|"
    r"podcast|thanks? to|thank you to|a |big )\W*){0,5}(?:sponsors?|sponsored(?: links?)?(?: by)?|"
    r"partners?|(?:listener )?offers?|(?:promo|discount) codes?|deals|ads?|advertisers?)\b"
    r"[^.!?]{0,25}$",
    re.I,
)
NEXT_SECTION = re.compile(r"^\W*[A-Z][\w' /&]{2,40}:?\W*$")
CUE = re.compile(
    r"\bsponsor(?:s|ed|ing)?\b|(?:brought|presented|supported) to you by|"
    r"(?:brought|presented|supported|powered) by|thanks to (?:our|the team|[A-Z])|"
    r"\b(?:promo|offer|discount|coupon|bonus) code|\buse (?:the |my |our )?code|"
    r"\bcode:? [A-Z0-9]{3,}|\d ?% ?off|\$\d+ off|free trial|free shipping|special offer|"
    r"exclusive offer"
)
SOCIAL = re.compile(
    r"\b(?:instagram|twitter|facebook|linkedin|tiktok|youtube|subscribe|newsletter|merch|patreon|"
    r"follow (?:us|me)|email)\b",
    re.I,
)
NAMED_AFTER = re.compile(
    r"(?:brought to you by|presented by|supported by|sponsored by|sponsors?:?|sponsor today is|"
    r"thanks to(?: our sponsors?:?)?|thank you to|partner,?|powered by) +"
    r"((?:the |our |our friends at )?(?:[A-Z0-9][\w.&'+-]*(?: (?=[A-Z0-9]))?){1,4})"
)
NAMED_BEFORE = re.compile(
    r"((?:[A-Z0-9][\w.&'+-]* ?){1,4})(?:team )?"
    r"(?:for sponsoring|\W+the sponsor of|\W+sponsor of)"
)
NAMED_FIRST = re.compile(
    r"^\W*((?:[A-Z0-9][\w.&'+-]*[ ]?){1,4}?) ?"
    r"(?::|\u2014|\u2013| - | is | are | has | makes | gives | helps |$)"
)
CODE = re.compile(r"\bcode:?\W+([A-Za-z0-9]{3,16})\b")
NOT_A_SPONSOR = set(
    "megaphone simplecast acast omnystudio libsyn buzzsprout podtrac art19 spotify apple youtube "
    "twitter facebook instagram patreon tiktok linkedin linktr bit podcasts google amazon substack "
    "discord threads bsky reddit wikipedia github nytimes youtu amzn geni redcircle "
    "supportingcast podcastchoices pod transistor x wikimedia".split()
)
HEADINGS = set(
    "timestamps chapters disclaimer transcripts transcript website errata credits resources "
    "references bonus".split()
)
SUBDOMAINS = set("www co com get try go my shop join your info".split())
FILLER = set(
    "the our this that today todays use code get go visit check out learn more thanks thank you "
    "big special free your for with and a an sponsor sponsors sponsored episode podcast show link "
    "links new listeners exclusive offer com http https www save off find follow join start "
    "try".split()
)
EVERYDAY = set(
    "sponsor sponsors sponsored episode podcast show today visit checkout check learn more free "
    "code promo offer listeners support about this that with from your their will have when what "
    "https http www com org links link website instagram twitter facebook youtube apple spotify "
    "patreon tiktok linkedin email privacy policy choices adchoices megaphone simplecast acast "
    "omny omnystudio".split()
)
GAP = 80  # words between two traces of the same read
JOIN = 4  # words a recogniser may split a name into

Sponsor = collections.namedtuple("Sponsor", "names codes blurb")
Cluster = collections.namedtuple("Cluster", "start end score exact")


def squash(text):
    return re.sub(r"[^a-z0-9]", "", text.lower())


def name_of(text):
    words = text.split()
    while words and squash(words[0]) in FILLER:
        words = words[1:]
    while words and squash(words[-1]) in FILLER:
        words = words[:-1]
    return squash("".join(words))


class NoteReader:
    def __init__(self, pieces):
        # the vocabulary is ordered by how often a word is used
        self.rank = pieces.ids

    def blurb(self, line):
        words = (w.lower().strip("'") for w in re.findall(r"[A-Za-z][A-Za-z']{3,}", line))
        return {w for w in words if w not in EVERYDAY and self.rank.get(w, 99999) >= 2700}

    def sponsors(self, notes, show):
        own, out, section = squash(show), [], 0
        for line in notes.split("\n"):
            if not line.strip():
                continue
            if TIME.search(line):
                section = 0
                continue
            has_url = URL.search(line)
            if len(line) < 80 and SECTION.search(line) and not has_url:
                section = 14
                continue
            if section and NEXT_SECTION.match(line) and not has_url:
                if line.strip().endswith(":") or line.strip("*# ").isupper():
                    section = 0
            section = max(0, section - 1)
            cue = bool(CUE.search(line))
            names, own_address = self._addresses(line, own, cue or section)
            if not (cue or section or own_address):
                continue
            if SOCIAL.search(line) and not names and not cue:
                continue
            text = URL.sub(" ", line)
            names |= self._names(text, section or own_address)
            names = {n for n in names if n not in own and not (len(own) >= 5 and own in n)}
            codes = {m[1].lower() for m in CODE.finditer(line)}
            if not names:
                if out and (section or codes):
                    out[-1].codes.update(codes)
                    out[-1].blurb.update(self.blurb(text))
                continue
            known = next((s for s in out if s.names & names), None)
            if known:
                known.names.update(names)
                known.codes.update(codes)
                known.blurb.update(self.blurb(text))
            else:
                out.append(Sponsor(names, codes, self.blurb(text)))
        return out

    @staticmethod
    def _addresses(line, own, expected):
        """Sites in the line; an address ending in the show's name is a sponsor's anywhere."""
        names, any_own = set(), False
        for m in URL.finditer(line):
            site = [x for x in m[1].lower().split(".")[:-1] if x not in SUBDOMAINS]
            if not site or set(site) & NOT_A_SPONSOR or line[: m.start()].endswith("@"):
                continue
            name = squash(site[-1])
            if len(name) < 4 or name in own or own in name:
                continue
            page = squash((m[2] or "").split("/")[0].split("?")[0])
            is_own = len(page) >= 3 and (page in own or (len(page) >= 5 and page[:5] in own))
            any_own |= is_own
            if expected or is_own:
                names.add(name)
        return names, any_own

    def _names(self, text, in_list):
        names = set()
        for pattern in (NAMED_AFTER, NAMED_BEFORE) + ((NAMED_FIRST,) if in_list else ()):
            for m in pattern.finditer(text):
                name, raw = name_of(m[1]), m[1].strip()
                if pattern is NAMED_FIRST and " " not in raw:
                    if self.rank.get(raw.lower(), 99999) < 6000 or name in HEADINGS:
                        continue
                if 4 <= len(name) <= 24 and not name.isdigit() and name not in FILLER:
                    names.add(name)
        return names

    def marks(self, words, notes, show):
        """Per word 0 nothing, 1 hint, 2 a sponsor's name, address or code, 3 between; clusters."""
        out, clusters = [0] * len(words), []
        words = [squash(w) for w in words]
        count = collections.Counter(words)
        for sponsor in self.sponsors(notes, show):
            for group in grouped(sorted(traces(words, count, sponsor))):
                kinds = collections.Counter(t[2][0] for t in group)
                hints = len({t[2] for t in group if t[2][0] == "b"})
                score = (
                    2 * min(kinds["n"], 3) + 3 * min(kinds["u"], 2)
                    + 2 * min(kinds["c"], 1) + min(hints, 6)
                )
                named = kinds["n"] + kinds["u"]
                while named and group[0][2][0] == "b" and group[1][0] - group[0][1] > 45:
                    group = group[1:]
                strong = named + kinds["c"] > 0 and score >= 4
                for first, last, kind in group:
                    for i in range(first, last + 1):
                        out[i] = max(out[i], 2 if strong and kind[0] != "b" else 1)
                if strong:
                    start, end = group[0][0], max(t[1] for t in group) + 1
                    for i in range(start, end):
                        if out[i] != 2:
                            out[i] = 3
                    clusters.append(Cluster(start, end, score, kinds["u"] + kinds["c"]))
        return out, clusters


def allowed(length):
    return 0 if length < 6 else 1 if length < 8 else 2 if length < 12 else 3


def distance(a, b, limit):
    """Edit distance, or limit + 1 when it is larger."""
    if abs(len(a) - len(b)) > limit:
        return limit + 1
    row = list(range(len(b) + 1))
    for i, x in enumerate(a):
        new = [i + 1]
        for j, y in enumerate(b):
            new.append(min(row[j + 1] + 1, new[j] + 1, row[j] + (x != y)))
        if min(new) > limit:
            return limit + 1
        row = new
    return row[-1]


def sounds_like(name, heard):
    limit = allowed(len(name))
    return name[0] == heard[0] and distance(name, heard, limit) <= limit


def traces(words, count, sponsor):
    """(first word, last word, kind): n name, u address, c code, b:word a word of the blurb."""
    out = []
    for i, word in enumerate(words):
        if not word:
            continue
        heard = ""
        for last in range(i, min(i + JOIN, len(words))):
            heard += words[last]
            if len(heard) > 26:
                break
            if len(heard) >= 4 and any(sounds_like(n, heard) for n in sponsor.names):
                address = last + 1 < len(words) and words[last + 1] == "dot"
                out.append((i, last, "u" if address else "n"))
                break
        if word in sponsor.codes and i and "code" in words[max(0, i - 3) : i]:
            out.append((i, i, "c"))
        if word in sponsor.blurb and count[word] <= 6:
            out.append((i, i, "b:" + word))
    return out


def grouped(found):
    groups, reached = [], 0
    for trace in found:
        if groups and trace[0] - reached <= GAP:
            groups[-1].append(trace)
        else:
            groups.append([trace])
            reached = 0
        reached = max(reached, trace[1])
    return groups
