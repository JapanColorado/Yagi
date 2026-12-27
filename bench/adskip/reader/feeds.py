"""Reads podcast feeds, and the ads that publishers mark in show notes, chapter files and ID3 tags."""

import html
import json
import re
import struct
import time

import requests

BROWSER = {"User-Agent": "Mozilla/5.0 (Linux; Android 16)"}
TIME = re.compile(r"(?<![\d:.$])(?:(\d{1,2}):)?(\d{1,3}):(\d{2})(?:\.\d+)?(?![\d:])")
Episode = dict

START = r"^[^\w\[(]*(?:\d+[.)] )?"
NUMBER = r"(?: ?#?\d+)?"
SPONSOR_TITLES = (
    # "Sponsors", "Our sponsor break 2"
    START + r"(?:our |today'?s |the |episode |show |quick |paid )?sponsors?"
    r"(?: ?(?:break|messages?|spots?|reads?|segment|ads?|time|shout-?outs?|acknowledge?ments?|"
    r"section|promo|block|mentions?|plug|interlude|slot))?" + NUMBER + r"(?: ends?)?$",
    # "Sponsor: Acme", "Sponsored by Acme"
    START + r"(?:our |today'?s |this week'?s |episode |show |paid |title |presenting )?"
    r"sponsor(?:s|ed(?: by| message| segment| content)?|ship)?"
    r"(?: ?(?:break|messages?|spots?|reads?|segment|ads?|shout-?outs?|plug))?" + NUMBER
    + r" ?(?:[:\-\u2013\u2014|(\[\u00b7\u2022]|by |from |is |are |via )\s*\S",
    # "Ad", "[Midroll]", "Commercial break"
    START + r"[\[(]?(?:ads?|ad[- ]?(?:breaks?|reads?|spots?|segments?|rolls?|time)|adverts?|"
    r"advertisements?|advertising break|advert break|commercial breaks?|commercials?|promos?|"
    r"promo break|mid-?rolls?|pre-?rolls?|post-?rolls?|mid-?roll ads?|pre-?roll ads?)[\])]?"
    + NUMBER + r"$",
    # "Ad: Acme", "Promo for Acme"
    START + r"(?:ads?|ad[- ]?(?:breaks?|reads?|spots?)|adverts?|advertisements?|promos?|"
    r"mid-?rolls?|pre-?rolls?|commercial break) ?(?:[:\-\u2013\u2014|(\[]|for |by |from )\s*\S",
    START + r"(?:this (?:episode|show|podcast|week) (?:is |was )?)?"
    r"(?:brought to you by|sponsored by|supported by|presented by)\b",
    START + r"(?:thanks|thank you|thx) to (?:our|today'?s|this week'?s) (?:partners?|sponsors?)",
    START + r"(?:a |quick |an )?(?:short |quick )?(?:word|messages?) from "
    r"(?:our|the|today'?s|this week'?s|a) (?:\w+ )?(?:sponsors?|partners?|advertisers?)",
)
SPONSOR_TITLES = [re.compile(p, re.I) for p in SPONSOR_TITLES]
WITH_SUBJECT = (1, 3)  # of these the subject may still say that it is a topic of the show
TOPIC = re.compile(r"\b(?:q&a|topic|news|and (?:intro|welcome|show))\b", re.I)
BRAND_AD = re.compile(  # "Acme ad"
    r"^(?:[\w'&.!+-]+ ){1,4}(?:\(.*\) )?[\[(]?(?:ads?|ad[- ]?(?:reads?|spots?)|advertisement|"
    r"sponsor(?:ship)?|sponsor (?:message|break|read|spot|segment|ad)|promo)[\])]?$",
    re.I,
)
NOT_BRAND_AD = re.compile(
    r"^(?:the|a|an|why|how|what|when|using|making|creating|running|writing|first|is|are|my|his|"
    r"her|their|new|bad|best|worst|old|viral|getting|finding|no|fake|to|from|on|in)\b.* "
    r"(?:ads?|promos?|advertisement|sponsor(?:ship)?)$|"
    r"\b(?:thank you|welcome|intro\w*|closing|outro|q&a|recap|wrap|news|comments|patreon|"
    r"subscribe|become|looking for|state|co-?sponsor\w*|legislat\w*|bill|NA|trailer|giveaway|"
    r"contest|poster|movie|(?:tv|holiday|ai|political|print|social|paid|video|commercial|podcast|"
    r"campaign|christmas|podcasts?) ads?$)\b|\bvs\b|\?|"
    r"\b(?:isn.t|aren.t|not|your|you|i|we|with|about|and|in|of|on|that|problem|suggested)\b",
    re.I,
)
ABOUT_ADS = re.compile(
    r"\b(?:ad hoc|ad lib\w*|advertis(?:ing|ers?) (?:on|in|is|industry|business|market|model|"
    r"strategy|agency|campaigns?|platform|revenue|spend)|super ?bowl|political ads?|"
    r"facebook ads?|google ads?|meta ads?|tv ads?|attack ads?|ads? (?:tech|agency|revenue|spend|"
    r"buyers?|industry|load|free)|before (?:our|the) sponsors?|become a sponsor|"
    r"commercials? (?:real|space|flight|air|crew|property|loan))\b",
    re.I,
)
YEAR_AD = re.compile(r"\W*AD\W+\d|.*\b\d+ AD\b")


def is_ad_title(title):
    """True for chapter titles that mark an ad and nothing else."""
    title = title.strip()
    if len(title) > 160 or ABOUT_ADS.search(title) or YEAR_AD.match(title):
        return False
    for i, pattern in enumerate(SPONSOR_TITLES):
        if pattern.search(title):
            return not (i in WITH_SUBJECT and TOPIC.search(title))
    return bool(BRAND_AD.search(title)) and not NOT_BRAND_AD.search(title)


def plain(notes):
    notes = re.sub(r"(?i)<\s*(?:br|/p|/li|/div|/h\d|/tr)\s*/?>", "\n", notes)
    notes = html.unescape(html.unescape(re.sub(r"<[^>]+>", "", notes)))
    return notes.replace("\xa0", " ").replace("\u200b", "")


def seconds(m):
    return int(m[1] or 0) * 3600 + int(m[2]) * 60 + int(m[3])


def trimmed(text):
    return text.strip(" \t\r-\u2013\u2014:|\u2022*.()[]")


def time_list(notes):
    """[(start, title, end or None)] of the time list in show notes, [] when there is none."""
    out = []
    for line in plain(notes).split("\n"):
        times = list(TIME.finditer(line))
        if not times:
            continue
        before = trimmed(line[: times[0].start()])
        after = trimmed(line[times[-1].end() :])
        if len(times) == 1 and before and not after:
            out.append((seconds(times[0]), before, None))
        elif len(times) == 2 and not trimmed(line[times[0].end() : times[1].start()]):
            out.append((seconds(times[0]), after or before, seconds(times[1])))
        else:
            ends = [m.start() for m in times[1:]] + [len(line)]
            for m, end in zip(times, ends):
                out.append((seconds(m), trimmed(line[m.end() : end]), None))
    in_order = sum(b[0] >= a[0] for a, b in zip(out, out[1:]))
    if len(out) < 3 or in_order < 0.9 * (len(out) - 1):
        return []
    return sorted(out, key=lambda c: c[0])


def fetch(url, limit):
    """The first bytes of a file, at most about limit."""
    data = b""
    with requests.get(url, headers=BROWSER, timeout=30, stream=True) as r:
        r.raise_for_status()
        for chunk in r.iter_content(1 << 16):
            data += chunk
            if len(data) >= limit:
                break
    return data


def download(url, path, limit, patience=150):
    size, begun = 0, time.time()
    with requests.get(url, headers=BROWSER, timeout=30, stream=True) as r:
        r.raise_for_status()
        with open(path, "wb") as f:
            for chunk in r.iter_content(1 << 20):
                f.write(chunk)
                size += len(chunk)
                if size > limit or time.time() - begun > patience:
                    raise ValueError("too big or too slow")


def tag(item, name):
    m = re.search(rf"<{name}(?:\s[^>]*)?>(.*?)</{name}>", item, re.S)
    if not m:
        return ""
    text = m[1].strip()
    raw = re.match(r"<!\[CDATA\[(.*?)\]\]>", text, re.S)
    return raw[1] if raw else html.unescape(text)


def attribute(element, name):
    m = re.search(rf"{name}=[\"']([^\"']+)", element)
    return html.unescape(m[1]) if m else ""


def read_feed(data):
    """(language, episodes); works on the cut-off start of a long feed too."""
    text = data.decode("utf-8", "replace")
    head = text[: text.find("<item")] if "<item" in text else text[:5000]
    language = re.search(r"<language>\s*(?:<!\[CDATA\[)?([^<\]]+)", head)
    episodes = []
    for item in re.findall(r"<item[ >].*?</item>", text, re.S):
        enclosure = re.search(r"<enclosure\s[^>]*>", item)
        if not enclosure or not attribute(enclosure[0], "url"):
            continue
        if not (attribute(enclosure[0], "type") or "audio").startswith("audio"):
            continue
        duration = 0
        try:
            for part in tag(item, "itunes:duration").split(":"):
                duration = duration * 60 + float(part)
        except ValueError:
            duration = 0
        chapters = re.search(r"<podcast:chapters\s[^>]*>", item)
        notes = (tag(item, n) for n in ("description", "content:encoded", "itunes:summary"))
        episodes.append(Episode(
            title=tag(item, "title"),
            guid=tag(item, "guid") or attribute(enclosure[0], "url"),
            url=attribute(enclosure[0], "url"),
            duration=duration,
            notes=max(notes, key=len),
            chapters=attribute(chapters[0], "url") if chapters else "",
            transcripts=[
                (attribute(t, "type"), attribute(t, "url"))
                for t in re.findall(r"<podcast:transcript\s[^>]*>", item)
            ],
        ))
    return language[1].strip().lower() if language else "", episodes


def chapter_file(data):
    chapters = json.loads(data.decode("utf-8-sig", "replace")).get("chapters", [])
    out = [(float(c.get("startTime", 0)), c.get("title") or "", c.get("endTime")) for c in chapters]
    return sorted(out, key=lambda c: c[0])


def id3_chapters(data):
    """The CHAP frames of an ID3v2 tag."""
    if data[:3] != b"ID3":
        return []

    def syncsafe(b):
        return b[0] << 21 | b[1] << 14 | b[2] << 7 | b[3]

    def frames(b, at, end):
        while at + 10 <= end and b[at : at + 4].strip(b"\0"):
            raw = b[at + 4 : at + 8]
            size = syncsafe(raw) if data[3] == 4 else struct.unpack(">I", raw)[0]
            yield b[at : at + 4], b[at + 10 : at + 10 + size]
            at += 10 + size

    out = []
    encodings = ("latin1", "utf-16", "utf-16-be", "utf-8")
    for name, body in frames(data, 10, min(len(data), 10 + syncsafe(data[6:10]))):
        head = body.find(b"\0") + 1
        if name != b"CHAP" or not head or len(body) < head + 16:
            continue
        start, end = struct.unpack(">II", body[head : head + 8])
        title = ""
        for inner, text in frames(body, head + 16, len(body)):
            if inner == b"TIT2" and text:
                title = text[1:].decode(encodings[min(text[0], 3)], "replace").strip("\0 ")
        out.append((start / 1000, title, end / 1000))
    return sorted(out)


def marked_ads(chapters):
    """[(start, end or None, title)] of the chapters whose title marks an ad."""
    out = []
    for i, (start, title, end) in enumerate(chapters):
        if is_ad_title(title):
            later = next((c[0] for c in chapters[i + 1 :] if c[0] > start), None)
            ends = [e for e in (end, later) if e]
            out.append((start, min(ends) if ends else None, title[:120]))
    return out


def usable(ads):
    """Ads whose length is that of an ad, so that their end is probably right too."""
    return [a for a in ads if a[1] and 8 <= a[1] - a[0] <= 420]
