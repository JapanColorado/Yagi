# Ad auto-skip: how the detector was tuned

This records the measurements behind ad skipping, so that the next change is measured the same way
instead of tuned by ear. Everything below ran on the JVM against real episodes unless it says otherwise.

What the app does now, and where it was measured:

| Step | Code | Used for | Measured in |
|---|---|---|---|
| Joins in the MP3 file | `SpliceAdDetector` | downloads and streams | "Shows nobody had used", "Seams in a stream" |
| Ad chapters | `ChapterAdMatcher` | downloads and streams | with the seams |
| The words, read on the phone | `AdReader` | English, when the first two are not enough | "The reader on the phone", "Listening only when needed" |
| The words, read by Claude | `ClaudeAdClient` | with the user's key, in the same cases | "Results at medium sensitivity" |
| Phrases, and the music under ads | `TranscriptAdHeuristic`, `AdDetector` | when the words cannot be transcribed or the reader does not know the language | the sections up to "The 2026-12 bench" |

The document is in the order the work was done: the first half is about the music detector, which was all
there was at first and is now the last resort.

## Ground truth

Sponsor chapters. Several networks publish chapter lists in which every ad break is a chapter
titled `Sponsor: <name>` (Podcasting 2.0 `<podcast:chapters>` JSON, or ID3 chapters in the MP3).
Those timestamps are the labels. Episodes used, all fetched from the public feeds on 2026-09-18:

| show | episode | labelled breaks | ad style |
|---|---|---|---|
| The Changelog | 684, 685 | 3 + 3 | host-read over a music bed |
| Changelog & Friends | 130 | 3 | host-read over a music bed |
| Go Time | 339 | 3 | host-read over a music bed |
| JS Party | 349 | 3 | host-read over a music bed, one very quiet bed |
| Ship It | 134 | 3 | host-read over a music bed |
| Practical AI | (Transistor id 66185604) | 2 | host-read over a music bed, no bass |
| Accidental Tech Podcast | 709 | 3 | host-read, **no bed at all** |

23 labelled breaks, 3257 s, over 12.6 hours of audio. Six further episodes without sponsor
chapters (Upgrade 637, Linux Unplugged 683/684, Syntax 1039, Mac Power Users 866, Talk Python 563)
were used only to eyeball false positives. Show intros under two minutes and chapters titled
outro/ending/closing/wrapping up are scored as *neutral*: theme music is indistinguishable from a
produced spot, and skipping it is not a mistake most listeners would mind.

## Harness

1. `ffmpeg -i episode.mp3 -ac 1 -ar 16000 -f f32le -` piped into a tiny `main` that feeds the
   real `AudioFeatureExtractor` and writes one `FeatureFrame` per line (a *frames* cache).
2. A bench `main` loads the frames, runs the real `AdDetector` with `Config` knobs taken from
   `-D` system properties, and reports, at the three sensitivity thresholds the app uses
   (0.45 high, 0.60 medium, 0.75 low): breaks hit, share of ad time covered, false segments,
   non-ad minutes that would be skipped, and *overrun*, the seconds a detected segment extends
   past its labelled break into content.
3. Compile with plain `javac` against the module sources plus the androidx annotation jar; no
   Gradle, no Android. A full pass over 14 episodes takes about two seconds once frames are cached.

## What the measurements showed

**Loudness, crest factor and flatness do not separate ads.** On the labelled data they flip sign
from show to show: Changelog ads are 0.6 to 1.0 dB-z *quieter* than the show, with a *higher*
crest factor and *higher* flatness (the bed fills in the spectrum); Friends 130 is the other way
round. Scoring on them found 3 of 23 breaks at medium sensitivity.

**"Different from the episode median" is the wrong question.** On interview shows the guest's
voice sits as far from the median as any ad, and one Changelog guest's boomy microphone gave
non-ad minutes more sustained bass than the ads had.

**The music bed is what is consistent.** Speech pauses several times a second. Taking, for each
FFT bin, the 10th percentile of power across the thirty sub-windows of a one-second window gives
the *spectral floor*: what is still playing when the voice stops. Two absolute readings of it
separate ads regardless of the voices, the microphones or the mastering:

- `floorDb`, the floor relative to the window mean. Plain speech in a quiet room: -35 dB and
  below. Speech over a bed: -30 to -20 dB. Wall-to-wall music: near 0 dB.
- `floorFlatness`, the spectral flatness of the floor between 50 Hz and 3 kHz. Room noise: 0.15
  and up. A bed: well under 0.1 (sustained harmonics).

Either alone fails somewhere (Ship It's room has a quiet tonal hum; JS Party's hosts have a loud
noise-like floor). Their product, each through a saturating ramp, gave a region-level AUC of 0.91
against 60-second non-ad windows; the false alarms left were outro themes.

**Duration is the best second cue.** With per-frame scores smoothed over 10 s and cut with
hysteresis, true breaks produced runs of 65 to 370 s while stings, transitions, laughs and hummy
rooms produced runs of 13 to 68 s (AUC 0.97). The confidence prior therefore weights duration at
0.30 with the plateau starting at 60 s.

**The median beats the mean.** Runs where the bed score flickers on and off (mean 0.4 to 0.48)
were the bulk of the false positives at medium sensitivity; real beds hold a median of 0.5 to 1.0.
Evidence is the run's median bed score.

**Edges must be pulled inward.** A 10 s moving average crosses its thresholds while most of the
window is still outside the bed, so hysteresis edges sit up to 5 s too far out; walking inward
from each edge on a 1.5 s average fixed a 766 s total overrun.

## Result with the shipped defaults

(Before the filled-floor cue below. With it, which is what ships, medium sensitivity gives 19/23
breaks, 9 false segments and 12.7 non-ad minutes; that is the audio baseline in the transcript
section at the end.)

| sensitivity | threshold | breaks hit | ad time covered | false segments | non-ad time skipped |
|---|---|---|---|---|---|
| high | 0.45 | 19 / 23 | 71% | 20 | 16.8 min / 12.6 h |
| medium (default) | 0.60 | 19 / 23 | 68% | 5 | 8.9 min / 12.6 h |
| low | 0.75 | 17 / 23 | 63% | 2 | 6.7 min / 12.6 h |

Overrun into content around the detected breaks: 175 s in total, about 8 s per break. The four
misses are the three ATP breaks (no bed; the detector cannot see them, and it flags nothing else
in that episode either at medium) and the JS Party WorkOS spot, whose bed is quieter than the
level ramp admits. Most of the remaining false segments at medium are outro music that the
chapter files did not label. Partial coverage on some breaks (Changelog's Buildkite spots, for
example) is a bed that drops out mid-ad; the skipper then jumps the first part and the rest plays.

## Produced (dynamically inserted) spots

Distractible "Would You Rather (Part 2)" (Megaphone, 2026-09-19 fetch) was transcribed offline
with vosk to label its spots, since it has no chapters: a 34 s carrier spot at 0:00 and a 30 s
Purina spot at 75:27. Both are mastered spots with drums under the voice: their floor is high
(-15 to -22 dB) but noise-like (flatness 0.2 to 0.5), which the tonal-bed gate rejects. A second
per-frame cue, the *filled floor* (level alone, from -21 dB, saturating at -15 dB, no flatness
condition), catches both; non-ad audio with a floor that high is almost only theme music, plus
JS Party's heavily compressed hosts. Cost on the labelled set at medium sensitivity: false
segments 5 to 9, non-ad minutes 8.9 to 12.7. The pre-roll still only reaches 0.55 (high
sensitivity), because the run merges with the show's own intro bed and a light bed under the
first minute of chat, which dilutes its median. That episode also produces four false runs of
ordinary chat at 0.56 to 0.69, so this show is a good regression case for any further change.

## Re-running it

The harness lives outside the repository (it hard-codes local paths and needs ffmpeg and the
downloaded episodes), but it is small: `Extract` (stdin PCM to frames), `Frames` (loader),
`Bench` (scoring) and `Series` (print bed score over a time range). Recreate it from this
description, keep the sponsor-chapter episodes as ground truth, and treat the table above as the
baseline any change has to beat on both the hit count at 0.60 and the non-ad minutes.

## Transcripts and Claude

The audio detector cannot hear a host read without a bed (ATP), and theme music is its main false
positive. Both are easy to tell apart in words. So the episode's published transcript
(`<podcast:transcript>`, timed formats only) is also read for ads, in one of two ways:

- **On the phone** (`TranscriptAdHeuristic`): phrase scoring. Each strong call to action (a web
  address with a path, an offer code, "terms apply") and each sponsor transition ("brought to
  you by", "after this message from") anchors a read; the read reaches back and forward through
  lines that name the advertiser (names come from the web addresses it gives) and ends at a "back
  to the show" right after the last call. A "Sponsor" speaker tag (Transistor's VTT has them) is an
  ad outright. Reads that point at the show itself become `SELF_PROMO`.
- **By Claude Haiku 5.5** (`ClaudeAdPrompt`, `ClaudeAdClient`), only with the user's own Anthropic
  API key. One Messages API call per transcript with structured output: for each ad, the line it
  starts and ends on plus its first and last few words, which place the edge inside long cues.
  `certain` gives 0.9, `likely` 0.65, `self_promotion` a `SELF_PROMO` segment.

`TranscriptAdFusion` then weighs the audio against the reading: a transcript ad keeps its own
(word) edges and is boosted when the audio agrees; an audio detection inside the transcript's span
(plus 30 s of theme music either side) that no transcript ad supports is multiplied by 0.3 after
Claude (below every threshold) and by 0.85 after the phone's reading; audio outside the span (an
ad stitched in after the transcript was made) is left alone. Merge ranking is MANUAL > CHAPTER >
TRANSCRIPT > DETECTED > SELF_PROMO.

### Data

1. **The 2026-09 episodes, transcribed with vosk** (`vosk-model-small-en-us-0.15`, word timestamps,
   one cue per utterance). Only Practical AI's feed transcript is usable for these shows (the
   Changelog's HTML transcripts have no times and leave the sponsor reads out), so vosk stands in
   for the machine transcripts hosts publish. It is much worse than those: no punctuation, numbers
   spelt out, brand names garbled. That makes it a conservative test, and it was held out: nothing
   was tuned on it. The labels were then *adjudicated*: the "negative" episodes (Syntax, MPU, Talk
   Python, Upgrade, LINUX Unplugged, Distractible) turned out to carry sponsor reads nobody had
   labelled, which counted against the transcript methods as false positives. Every unmatched
   candidate of every method was read in the transcript and labelled ad or neutral (own
   membership/book pitches, charity drives, outro credits), and the transcripts were searched for
   reads no method found (Upgrade's Fitbod read). LINUX Unplugged's "Intro" chapter is a Scribe
   pre-roll. That gives 37 breaks over 15 episodes.
2. **Real feed transcripts with sponsor chapters**: 17 episodes from Practical AI, Build Your SaaS,
   THE Bitcoin Podcast, School of Podcasting and Buzzcast (timed VTT/SRT as served), 21 breaks.
   Two chapters were corrected against the text (a Framer chapter that ran 114 s past the read, a
   ProfitWell chapter that ended 14 s early). Practical AI tags its reads `<v Sponsor>`, so it was
   scored with speaker tags stripped as well as with them. The heuristic was tuned on this set.
   Buzzsprout's inserted ads are not in its transcripts; those episodes were left out.

### Results at the three thresholds (breaks hit, false segments, non-ad minutes skipped)

Adjudicated vosk set, 37 breaks, 15 episodes:

| method | 0.45 | 0.60 (default) | 0.75 |
|---|---|---|---|
| audio only | 22, 39, 31.8 min | 21, 13, 14.7 min | 19, 1, 8.7 min |
| audio + phone reading | 30, 28, 25.3 min | 26, 4, 10.6 min | 18, 0, 4.3 min |
| audio + Claude | 37, 2, 5.0 min | **37, 2, 5.0 min** | 36, 0, 0.4 min |

Original labels (23 breaks): audio 19 / 9 / 12.7 min at 0.60; audio + Claude 23 / 3 / 2.3 min;
the overrun into content around the breaks drops from 174 s to 11 s.

Real feed transcripts, speaker tags stripped, 21 breaks:

| method | 0.45 | 0.60 (default) | 0.75 |
|---|---|---|---|
| audio only | 14, 36, 29.0 min | 12, 30, 23.9 min | 11, 15, 15.7 min |
| phone reading alone | 17, 15, 14.0 min | 17, 10, 11.0 min | 8, 10, 10.2 min |
| audio + phone reading | 20, 42, 35.0 min | 19, 21, 22.2 min | 14, 15, 17.8 min |
| audio + Claude | 20, 12, 4.4 min | **20, 12, 4.4 min** | 20, 8, 2.2 min |

With the published speaker tags the phone reading alone gets 19 of 21. Claude's one miss is the
School of Podcasting episode whose transcript has a gap where the ad is. Most of its "false"
segments on this set are real but unlabelled: Practical AI's outro credit ("thanks to our
partner Prediction Guard, predictionguard.com") and Build Your SaaS pre-rolls that have no
chapter.

### Choices the measurements made

- **Effort `medium`** (Haiku's default) over `low`: on the vosk set 25/25 against 24/25 with
  fewer "likely" guesses on garbled text; equal on real transcripts.
- **Cost**: 15k input and 1k output tokens for a 45-minute episode, 45k and 2k for two hours, so
  about a third of a US cent per hour of audio at Haiku 5.5 prices; a reply takes 5 to 10 s.
- **Unsupported-audio factor**: 0.3 after Claude (any higher only added false segments), 0.85
  after the phone's reading (0.75 lost breaks on the vosk set, 0.95 kept more false segments).
- **The phone reading needs a decent transcript.** On vosk text it finds 13 of 37 alone, against
  17 of 21 on real machine transcripts; its value is in fusion, where it removes most of the audio
  detector's false segments.
- A transcript whose last words end more than 15 s after the audio, or more than 4 minutes before
  it, is not read (`TranscriptLines.fitsEpisode`): its times belong to another cut of the file.
  Ads stitched in after transcription (Buzzsprout, Megaphone) still shift everything after them,
  and nothing here detects that.

### Re-running it

`TxBench` extends the audio bench: a manifest line per episode (truth, frames, transcript, MIME
type, podcast title, website host), knobs as `-D` properties (`-Dc.unsup`, `-Dh.unsup`,
`-Deffort`, `-DstripSpeakers=true`), Claude replies cached per episode and effort so re-scoring is
free, `-Dclaude=true -Dkeyfile=...` to fill the cache. It compiles the module sources plus Gson,
OkHttp, okio, kotlin-stdlib, jsoup, org.json and androidx.annotation with plain `javac`, and
stubs `android.util.Log`.

## The 2026-12 bench: fourteen shows, transcripts made on the phone

The sets above are small, chapter-labelled and mostly host-read tech shows. This bench covers what
a listener actually hears: shows with platform-inserted spots (Megaphone, Omny, Simplecast,
Libsyn), network cross-promotions, comedy with music beds, and shows with no ads at all. It is
in the repository under `bench/adskip/` (its own pixi workspace) and runs the real `core/adskip`
classes on the JVM.

### Data and ground truth

- `fetch.py` downloads ten recent episodes (fewer where the feed is short) from each show:
  Distractible, Pivot, Freakonomics Radio, Planet Money, Odd Lots, Money Stuff, Hard Fork,
  Complex Systems, Clearer Thinking, Conversations with Tyler, Astral Codex Ten (audio),
  LessWrong Curated (audio), Don't Worry About the Vase, Dwarkesh Podcast. 2026-12 fetch,
  109 hours of audio. The ads are whatever the hosts inserted for that download.
- `transcribe.py` transcribed every episode with the recogniser the app used then
  (`vosk-model-small-en-us-0.15`, `<id>.vosk.vtt`), so the results below are for the transcripts a
  phone made at the time. The app has since changed its recogniser (see "The recogniser" below), and
  `transcribe.py phone` now writes what it makes today (`<id>.phone.vtt`). `Bench` scores whichever of
  the two exist; the tables below have not been measured again.
- `label.py` has Claude Opus 5.5 (Message Batches API) read each transcript with its show notes
  and mark every ad, self-promotion and neutral stretch (credits, theme music) by line, with a
  certainty. `truth.py` turns that into `truth/<id>.json`. The labels were not adjudicated by
  hand; the misses and false skips of the Claude column were read against the transcripts, and
  the labels held up.
- `score.py` simulates the player rather than counting overlaps: a segment above the threshold is
  skipped from 3 s after its start (the default "Wait before skipping") to 3 s before its end, a break (spots less than 5 s apart) is
  hit when 70 % of its skippable part is skipped, and "lost" is show content (not ad, self-promo
  or neutral) that would be skipped.

### Results at medium sensitivity (0.60)

Breaks hit, then minutes of show content skipped:

| show | episodes | breaks | audio only | audio + phone reading | audio + Claude |
|---|---|---|---|---|---|
| Distractible | 10 | 12 | 2, 39.5 min | 5, 2.6 min | 9, 0.0 min |
| Pivot | 10 | 37 | 28, 9.0 min | 24, 7.1 min | 37, 1.0 min |
| Freakonomics Radio | 10 | 39 | 0, 58.4 min | 0, 5.6 min | 39, 0.0 min |
| Planet Money | 10 | 22 | 7, 10.5 min | 5, 2.3 min | 17, 0.1 min |
| Odd Lots | 10 | 29 | 17, 14.3 min | 6, 7.6 min | 28, 0.5 min |
| Money Stuff | 10 | 29 | 14, 20.3 min | 6, 4.6 min | 29, 1.1 min |
| Hard Fork | 3 | 13 | 1, 4.5 min | 9, 0.7 min | 12, 0.4 min |
| Complex Systems | 10 | 12 | 3, 2.6 min | 6, 0.5 min | 11, 0.0 min |
| Clearer Thinking | 10 | 4 | 0, 20.1 min | 4, 3.6 min | 4, 0.5 min |
| Dwarkesh Podcast | 10 | 18 | 4, 4.5 min | 6, 0.7 min | 14, 0.6 min |
| Conversations with Tyler | 10 | 0 | 0, 0.6 min | 0, 0.4 min | 0, 0.0 min |
| Astral Codex Ten | 10 | 0 | 0, 3.8 min | 0, 1.8 min | 0, 0.0 min |
| LessWrong Curated | 5 | 0 | 0, 0.0 min | 0, 0.0 min | 0, 0.0 min |
| Don't Worry About the Vase | 5 | 1 | 1, 2.1 min | 0, 0.2 min | 0, 0.0 min |
| **all** | 123 | 216 | 77, 190.1 min | 71, 37.8 min | **200, 4.2 min** |

The thresholds barely matter once Claude has read the transcript (200 breaks at 0.45, 0.60 and
0.75; 4.2, 4.2 and 3.7 minutes lost); without Claude they trade lost content for missed breaks
(phone reading: 72, 71 and 53 breaks; 40.8, 37.8 and 31.8 minutes).

What is left after Claude: short inserted spots that Haiku does not mark on a given run (it is not
deterministic; the same episode can come back with or without a 20 s spot), a Venmo read that
Distractible weaves into a bit, and 4 s "support for NPR comes from" lead-ins whose spots are not
in the download. The phone's own reading finds about a third of the breaks: it needs calls to
action that survive Vosk ("dot com slash", "promo code"), and inserted UK spots for British Gas or
Direct Line have none it can read.

### Choices the measurements made

- **Transcribe on the phone even when a transcript is published.** On Odd Lots and Money Stuff
  (Omny) the published transcript is of the show as recorded: the inserted spots are not in it, and
  every time after the first insertion is late by its length. Claude reading it hit 9 of 46 breaks;
  reading the phone's transcript of the same downloads hit 48 of 50. `AdAnalysisWorker` therefore
  uses the generated transcript for every downloaded English episode it listens to (since then only
  those that need it, see "Listening only when needed") and reads the published one only for streams
  and when listening fails.
- **The audio detector cannot be trusted alone on these shows.** It skipped 190 minutes of content
  in 109 hours, mostly Distractible's music-backed bits and Freakonomics' scored segments.
  After the phone's reading, unsupported music under talk with no ad vocabulary (`AdTalk`: at
  least 2 ad words, and 1.5 a minute) is multiplied by 0.4 instead of 0.85. On the first 30 hours
  the factor alone took the lost content from 41.9 to 13.2 minutes at the same breaks; on the first
  50 hours the rate took it from 49.1 to 25.3 minutes for one break fewer (2.5 a minute: 15.5
  minutes but 7 breaks fewer; 4 a minute: 10.4 minutes, 16 fewer).
- **A sponsor opener reaches up to 4 minutes** (`TranscriptAdHeuristic`, `maxLeadMs`) to its call
  to action when it is the read's only anchor: Distractible's hosts banter between "this episode
  is sponsored by" and the offer.
- **Show notes go to Claude** (at most 2500 characters, head and tail): 83 → 85 breaks and less
  lost content on the first 42 hours; they name the sponsors, which helps with garbled brand names.
- **Prompt paragraph on cross-promotions and short inserted spots** (promos for other podcasts
  have no transition and end with "wherever you get your podcasts"; inserted spots are 15 to 60 s
  in another voice): 112 → 116 of 126 breaks, mostly Planet Money's NPR promos, at 0.6 minutes more
  lost content. A variant that only described pre-rolls was no better than the original.
- **Haiku, not Sonnet.** Sonnet 5.5 on Pivot, Odd Lots, Money Stuff and Distractible hit the same
  58 of 66 breaks with 0.4 instead of 0.8 minutes lost, at several times the price.
- Tried and dropped: widening a transcript ad to the edges of a supporting audio detection within
  10 or 20 s (one more break, three to six times the lost content); raising the unsupported-audio
  factor after Claude when the words sound like an ad (0.8: 13.9 minutes lost for one break);
  marking passages repeated across episodes as ads (finds inserted spots, but also every show's
  intro and network ident).
- **Two readings, every ad either finds** (`ClaudeAdClient.READS`). Haiku's answers vary from
  call to call (the prompt variants above moved by ±2 breaks between runs of the same prompt), so
  each transcript is read twice and both readings go into the fusion: 194 → 200 of 216 breaks for
  3.2 → 4.2 minutes of content over the 109 hours.
- **Cost**: per reading about 28k input and 1.8k output tokens an hour of audio (show notes
  included), so about 0.4 US cents, and 0.75 cents an hour for the two readings at Haiku 5.5's
  $0.10 / $0.50 per million tokens. Vosk on the bench laptop runs at about real time per thread;
  the x86_64 emulator, sharing the CPU with the bench, needed 15 minutes for a 31-minute episode
  with two analyses running at once.

### The recogniser

The transcripts above were made with Vosk. The app now uses sherpa-onnx with an English zipformer
transducer trained on GigaSpeech (`sherpa-onnx-zipformer-gigaspeech-2023-12-12`, int8). Four clips of
150 s (Pivot, Dwarkesh, Money Stuff, Distractible), one thread on an x86-64 server; word errors are
counted against the text of a far larger recogniser (a 650 MB transducer), not against a human's:

| recogniser | CPU for 600 s of audio | word errors |
|---|---|---|
| Vosk small English 0.15 | 70.5 s | 30.2 % |
| zipformer GigaSpeech int8 | 23.3 s | 10.3 % |

It hears a piece at a time and gives no utterances, so `SpeechPieces` cuts the audio (at most 28 s, in
the middle of the quietest 0.3 s of the last 6 s) and `RecognizedSpeech` makes the cues (a pause of
1.2 s ends one, from 6 s on a pause of 0.3 s, and none is longer than 12 s; Vosk's were up to 20 s).
Memory on the same server, for a whole Python process whose allocator gives large blocks back at once:
at most 380 MB with one recogniser and 710 MB with three, with onnxruntime's memory arena off (590 and
1200 MB with it on). Speed and memory on a phone have not been measured.

### The reader on the phone

`AdReader` reads the words of a transcript with a small neural network and needs no key and no
network. `AdCombination` puts its finds together with ad chapters and the seams of `SpliceAdDetector`.

- **Network**: Google's BERT-mini (`bert_uncased_L-4_H-256_A-4`, Apache-2.0; 4 layers, 256 wide),
  fine-tuned to score each word for being in an ad, starting one, or following one. Besides the words
  it sees the pause before each and where the talk is about a sponsor the show notes name
  (`ReaderNotes`). `core/src/main/assets/adreader/model.bin` is 14.6 MB (word embeddings 8 bits, the
  rest 16) and `vocab.txt` 0.2 MB.
- **Training labels** come from publishers (chapters and time lists that say "Sponsor", sponsors in show
  notes) and from the files (stretches between encoder seams). Labels with no trace of an ad in their
  words were set to unknown. Nothing labelled by Claude and nothing from SponsorBlock was used. The
  episodes and transcripts were public but carry no licence for reuse, and are not in the repository.
  `bench/adskip/reader/` has the scripts and describes the steps.
- **More shows helped most.** The first shipped model had seen seams of 39 shows, the present one those of
  302 more; it was trained from BERT-mini anew, which found more than going on from the first model (203
  against 192 breaks, one run of each). A quarter of the shows was kept out of the training for choosing models and settings: the most
  breaks found for at most 2.7 s of show lost per hour. There, the reader alone:

  | labelled by | first model | present model |
  |---|---|---|
  | seams (256 breaks, 18 h of excerpts) | 111 | 169 |
  | publishers, published transcript (99 breaks, 70 h) | 22 | 29 |
  | publishers, phone's transcript (15 breaks, 3.5 h of excerpts) | 4 | 5 |
  | **all** | 137 at 2.16 s/h, 9 false finds | **203 at 1.88 s/h, 9 false finds** |

- **On the development set** (88 episodes of the fourteen shows above, 88.7 hours, 238 breaks, labelled
  by Claude), together with seams and chapters, which alone find 208 at 0.3 s/h: 228 breaks at 2.4 s/h
  and 6 false finds (first model: 221 at 1.7 s/h and 5). No setting was chosen on these shows, but they
  did decide which ideas were worth following, so expect less on other shows.
- **What it misses**: host reads that sound like the interview around them (marks set by publishers are
  mostly of these, see the table), brand spots that sell nothing, trailers for other podcasts. **What it
  takes for ads by mistake**: scripted comedy intros, promotions of the network.
- **Overruling a seam** (`AdCombination`). Among 809 pieces between seams from the training shows, 16 held a
  minute or more of show: recaps, readings, a second recording, ads encoded together with minutes of
  talk. A piece with 70 s of show or more therefore gives way to what the reader finds in it, and a first
  piece that `SpliceAdDetector` itself doubts ("may open the show") is dropped when nothing in it reads like
  an ad. Real ads that the reader does not recognise are nearly always shorter. On 248 pieces of the
  shows kept out of the training this took off 5. One was wholly an ad (a trailer for another podcast) and
  two held ads next to the show's opening, which the reader did not find either; so 1 to 3 of 248 (0.4 to
  1.2 %) cost an ad. On the development set it took off none.
- **The music-bed detector is left out** of every episode the reader read. Added to the first model's result
  (221 breaks) at the default sensitivity, it finds one more break (222) and loses 89 minutes of show instead of 2.5
  (discounted by 0.85 as next to the phrase method: 75 minutes; by 0.7: 50). It still runs, and counts,
  where there are no words the reader can read: another language, no transcript and no speech model, or
  a recogniser that heard nothing.
- **Speed**: about 6 s of CPU per hour of audio on one core of an x86-64 server in plain Java, and about
  three times that without vector instructions. Not measured on a phone. Time a build that is not
  debuggable: checked with Android 11's `dex2oat` for x86-64, `ReaderNet.addRows` becomes vector
  instructions in an ordinary compile and stays scalar with `--debuggable`, so a plain debug APK reads
  slower than the released app.

### Shows nobody had used

Everything above was chosen or looked at while building. Two checks were made on other shows with the
finished system (seams, chapters and the reader), without changing it afterwards. Claude agents labelled
and judged them from transcripts, show notes and chapters.

| 40 episodes of 15 shows, 37.1 h, 111 breaks | Breaks skipped | Show lost |
|---|---|---|
| Before (phrase method and music-bed detector, Vosk) | 28 (25 %) | 26.0 s/h |
| Seams and chapters alone | 100 (90 %) | 3.7 s/h |
| **Seams, chapters and reader** | **107 (96 %; 90 % range over shows 93 to 99)** | 0.4 s/h |

31 of the 33 host-read breaks were skipped. The 0.4 s/h is too good: the seams alone had been scored on
these shows before, their one bad skip was a show's own opening, and the rule that now drops such openings
was finished after that was known. Without the rule it is 4.1 s/h; the breaks stay the same.

So show lost was measured again on one episode each of 70 chart shows (65.5 h) that had not been used for
anything, by judging every skip blind: **2.2 s/h** (90 % range over shows 0.7 to 4.0), 2.5 without the two
rules that overrule seams. 7 of 105 skips cost more than 5 s of show, the worst 57 s, and all seven came
from the reader: openings, sign-offs, hosts talking about their own show. Another 2.6 s/h was the show
promoting itself, which the reader does not tell from an ad and so skips whatever "Skip the show's own
promotions" says. Two skips were hard to call (a sponsor praised in mid-conversation, a publisher's news
bulletin); if both were show, the loss would be 4.0 s/h. Chapters are barely tested by either check. Both
sets are used up: further tuning needs new shows.

### Listening only when needed

Transcribing costs minutes of work per episode. Seams and chapters cost a tenth of a second, and where
they find something the reader adds little. Tried on the 88 development episodes and the 40 above
(125.8 h, 349 breaks); the rule was chosen on these same episodes, so take the differences between the
rows, not the values:

| | Breaks skipped | Show lost | Hours transcribed |
|---|---|---|---|
| Seams and chapters alone | 308 | 1.3 s/h | 0 |
| Listen to everything | 335 | 1.8 s/h | 125.8 |
| Listen when they found nothing | 329 | 1.6 s/h | |
| **Listen when they found nothing, or a doubtful first piece** (`AdCombination.isEnough`) | **334** | **0.8 s/h** | **77.7** |

The user's own bench (`~/.cache/yagi-adbench`, 109.3 h, 216 breaks) agrees. Its audio was read by the
shipped `SpliceAdDetector`; the reader got the *old* Vosk transcripts, with word times spread evenly over
each cue, so its share is a lower limit:

| | Breaks skipped | Show lost | Skips losing over 5 s |
|---|---|---|---|
| Before (Vosk, phrases and music-bed detector) | 71 | 37.8 min | |
| Claude Haiku, two readings | 200 | 4.2 min | |
| Seams alone | 167 | 3.8 min | 19 |
| Seams and reader, everything read | 192 | 6.4 min (3.5) | 14 |
| **Seams and reader, read when needed** | **192** | **6.2 min (3.3)** | 13 |

In brackets: without the pauses of up to 5 s between two spots of a break, which that bench counts as show
when they are not labelled (`score.py` does; the other rows are not corrected). About a quarter of the rest is one
skip in Money Stuff where the transcript has a train company's and a shop's advertisements and the labels
have none. Of the 24 misses, 7 are in Distractible and
5 in Dwarkesh, mostly host reads, and 4 are Planet Money's 4-second spots, too short to skip.

### Seams in a stream

A break in a file that is still arriving can only be judged by what is there. On 57 development episodes
with seams (205 breaks), the detector's answer for the first N minutes of a file was the final one for
a break when this much of the file after its start was known: 1 minute, 28 breaks; 2, 66; 5, 182, with
some show taken for ads; 10, 197, with none. So `detectWhileLoading` reports a break after ten minutes,
or when the file is complete. Run as the app runs it over all 128 episodes, it reported 1 break of 310
that the complete file changed later (from right to wrong). A player that stays 11 minutes behind the
loading skipped the same 202 of 238 and 100 of 111 breaks as with the whole file.

### Re-running it

```sh
cd bench/adskip
pixi run python -I fetch.py                       # episodes, show notes, published transcripts
WORKERS=4 pixi run python -I transcribe.py phone  # DATA/<show>/<id>.phone.vtt (fetches the app's speech model first)
pixi run bash java/build.sh                       # compiles core/adskip + Bench against the module jars
JOPTS=-Dthreads=4 ./pixi-java.sh extract          # features once per episode (needs ffmpeg on PATH)
ANTHROPIC_API_KEY=... pixi run python -I label.py submit; ... label.py collect; pixi run python -I truth.py
ANTHROPIC_API_KEY=... JOPTS="-Dclaude=true" ./pixi-java.sh run   # all methods, Claude replies cached by request
pixi run python -I score.py --by-show --thresholds 0.45,0.6,0.75 --detail
```

Knobs are `-D` properties of `Bench` (`-Dc.unsup`, `-Dh.quiet`, `-Dsystem=<prompt file>`,
`-Dmodel`, `-Dnotes=false`, `-Dtag=<output dir>`); data lives in `~/.cache/yagi-adbench`. Any
change to the fusion factors, `AdTalk`, the heuristic or the prompt has to keep the Claude column
and lower or keep the lost minutes of both columns.
