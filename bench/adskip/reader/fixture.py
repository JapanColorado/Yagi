"""fixture.py MODEL.pt --vocab vocab.txt: rewrites the test data of AdReaderModelTest.

An invented episode with one ad, and the scores the Python model gives its words.
"""

import argparse
from pathlib import Path

import feeds
import model
import tune
from decode import Settings
from labels import Labeller

OUT = Path(__file__).resolve().parents[3] / "core/src/test/resources/adreader"
SHOW = "The Garden Shed Hour"
NOTES = (
    "<p>Nora talks to Tom about slugs, ponds and patience.</p><p><b>Sponsors</b></p>"
    "<p>Bright Kettle: a kettle that boils in under a minute. "
    "Get 20% off at https://brightkettle.com/shed with code SHED</p>"
)
# a line is a speaker's turn; indented lines go on with it
BEFORE = """\
welcome back to the garden shed hour i'm nora and today we are talking about slugs with tom who
    has grown vegetables on the same hill for thirty years so tom tell me how it started
well it started with my grandmother she had a small plot behind the station and every evening we
    would go out with a torch and pick them off the lettuce one by one i must have been six or
    seven and i hated it
and now you do it for a living
i do yes though these days i mostly dig ponds because a pond brings frogs and frogs do the work
    for you the first year you see nothing the second year you see a few and by the third year the
    slugs are somebody else's problem
that is a long time to wait for a lettuce
it is and people don't like to hear it they want something they can put down on a saturday and
    forget about but the soil has its own calendar and you can't argue with it"""
AD = """\
let's take a quick break to thank our sponsor bright kettle you know i drink a lot of tea in the
    shed and for years i had this awful kettle that took ten minutes and then bright kettle sent
    me theirs and honestly it has changed my mornings it boils in under a minute it keeps the
    water hot for two hours and it looks lovely on the shelf right now bright kettle is offering
    our listeners twenty percent off their first order just go to brightkettle dot com slash shed
    and use the code shed at checkout that's brightkettle dot com slash shed for twenty percent
    off"""
AFTER = """\
okay tom so before the break you were telling me about the frogs what happens in winter
in winter they go to the bottom of the pond and they wait and so do i really i mend the fences i
    sharpen the tools and i read about what other people did wrong
what is the thing people get wrong most often
they water in the evening because it feels right it's cool and you are home from work but a wet
    bed at night is a feast so water in the morning and let the surface dry that alone will save
    half of your seedlings
and copper tape does that work
it works a little on a pot it does nothing for a field i tried it one year on forty metres of
    beans and all i got was very expensive beans
i love that thank you tom that was wonderful and thank you all for listening we'll be back next
    week with a story about a very old pear tree"""


def timed(parts):
    """[(word, start, end)] in milliseconds, with pauses between turns and around the ad."""
    out, t = [], 500
    for part in parts:
        for turn in part.replace("\n    ", " ").split("\n"):
            for word in turn.split():
                length = 80 + 45 * len(word)
                out.append((word, t, t + length))
                t += length + (40 if len(word) % 3 else 90)
            t += 700
        t += 900
    return out


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("model", type=Path)
    p.add_argument("--vocab", type=Path, required=True)
    a = p.parse_args()
    words = timed([BEFORE, AD, AFTER])
    seconds = [(w, start / 1000, end / 1000) for w, start, end in words]
    e = Labeller(a.vocab).features(seconds, SHOW, feeds.plain(NOTES))
    scores = tune.scores(model.load(a.model), e)
    # AdReader.score gives the scores with the bonus for the notes' sponsors already added
    scores[:, model.AD] += Settings().sponsor * (e["mark"] >= 2)
    (OUT / "words.tsv").write_text("".join(f"{w}\t{s}\t{e}\n" for w, s, e in words))
    (OUT / "notes.html").write_text(NOTES)
    (OUT / "scores.tsv").write_text("".join("%.4f\t%.4f\t%.4f\n" % tuple(s) for s in scores))


if __name__ == "__main__":
    main()
