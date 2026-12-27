"""Writes the words of a published transcript as the phone's recogniser would hear them.

"Squarespace.com/atp" becomes "squarespace dot com slash atp" and "20%" "twenty percent".
SpokenWords.java does the same in the app.
"""

import re
import unicodedata
from functools import lru_cache

ONES = (
    "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen "
    "fifteen sixteen seventeen eighteen nineteen"
).split()
TENS = "- - twenty thirty forty fifty sixty seventy eighty ninety".split()
TLD = "com|org|net|io|ai|co|fm|app|dev|tv|me|gov|edu|uk|us|tech|xyz|shop|store|health"
DOT = re.compile(r"(?<=[a-z0-9])\.(?=(?:" + TLD + r")(?![a-z0-9]))")
DOLLARS = re.compile(r"\$(\d[\d,]*(?:\.\d+)?)")
NUMBER = re.compile(r"\d[\d,]*(?:\.\d+)?")
OTHER = re.compile(r"[^a-z0-9' ]+")


def cardinal(n):
    if n < 20:
        return ONES[n]
    if n < 100:
        return TENS[n // 10] + (" " + ONES[n % 10] if n % 10 else "")
    for size, name in ((1_000_000, "million"), (1_000, "thousand"), (100, "hundred")):
        if n >= size:
            rest = n % size
            return f"{cardinal(n // size)} {name}" + (" " + cardinal(rest) if rest else "")
    return ""


def digits(text):
    return " ".join(ONES[int(c)] for c in text)


def number(match):
    whole, _, fraction = match[0].replace(",", "").partition(".")
    if len(whole) > 9:
        return f" {digits(whole)} "
    n = int(whole)
    is_year = len(whole) == 4 and "," not in match[0] and not fraction
    if is_year and 1100 <= n < 2100 and n % 1000 >= 10:
        low = n % 100
        tail = "hundred" if low == 0 else "oh " + ONES[low] if low < 10 else cardinal(low)
        out = f"{cardinal(n // 100)} {tail}"
    elif len(whole) > 1 and whole[0] == "0":
        out = digits(whole)
    else:
        out = cardinal(n)
    if fraction:
        out += " point " + digits(fraction)
    return f" {out} "


@lru_cache(maxsize=None)
def spoken(word):
    text = word.lower().replace("\u2019", "'")
    if not text.isascii():
        text = "".join(
            c for c in unicodedata.normalize("NFD", text) if unicodedata.category(c) != "Mn"
        )
    dotted = DOT.sub(" dot ", text)
    if dotted != text:
        dotted = dotted.replace("/", " slash ")
    text = DOLLARS.sub(lambda m: m[1] + " dollars ", dotted)
    text = text.replace("%", " percent ").replace("&", " and ").replace("@", " at ")
    text = OTHER.sub(" ", NUMBER.sub(number, text))
    return tuple(t for t in (t.strip("'") for t in text.split()) if t)


def expand(words):
    """[(word, start, end)] -> the same in spoken words, which share their word's time evenly."""
    out = []
    for word, start, end in words:
        parts = spoken(word)
        for k, part in enumerate(parts):
            step = (end - start) / len(parts)
            out.append((part, round(start + step * k, 3), round(start + step * (k + 1), 3)))
    return out
