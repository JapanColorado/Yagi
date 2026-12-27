# Training the ad reader

This makes `core/src/main/assets/adreader/model.bin`, the network `AdReader` finds ads in transcripts
with. What it scores and how its settings were chosen is in `docs/AD_SKIP_TUNING.md`.

Besides this repository it needs `ffmpeg`, JDK 17 or later, and Python with
`torch numpy requests sherpa-onnx`. Two downloads:

- BERT-mini, `google/bert_uncased_L-4_H-256_A-4` on Hugging Face (`config.json`, `pytorch_model.bin`,
  `vocab.txt`; Apache-2.0), here in `bert-mini/`
- the speech model that the app uses, `k2-fsa/sherpa-onnx-zipformer-gigaspeech-2023-12-12` (the
  `*-epoch-30-avg-1.int8.onnx` files and `tokens.txt`; Apache-2.0), here in `speech/`

```sh
./build.sh                                                       # the app's seam detector for harvest.py
python harvest.py inserted shows.json work --model speech        # also with --part 0/3, 1/3, 2/3 at once
python harvest.py marked shows.json work --model speech
python harvest.py text shows.json work
python labels.py work --vocab bert-mini/vocab.txt                # work/set.pkl
python train.py work reader.pt --base bert-mini                  # or --init an earlier checkpoint
python tune.py work reader.pt                                    # settings for AdReader.Config
python pieces.py work reader.pt                                  # settings for AdCombination
python export.py reader.pt ../../../core/src/main/assets/adreader/model.bin
python fixture.py reader.pt --vocab bert-mini/vocab.txt          # scores for AdReaderModelTest
```

The settings go into `AdReader.Config` and into `decode.Settings`, before `fixture.py`.

The model in the app was made in two rounds. The first, trained on seams of 39 shows, read those of 302
new ones (`labels.py work --vocab bert-mini/vocab.txt --doubt first.pt`), and the second was trained on
everything from `--base` with `--steps 1900 --seed 5`. The numbers will not come out exactly the same:
feeds move on, and the audio of an episode changes with every download.

`shows.json` is a list of `{"name", "feed"}`. Leave out every show the detector is tested on: the
fourteen of `../fetch.py` and any other test set.

## Where the labels come from

Never from a language model, from the test episodes, or from other people's skip data:

- `inserted`: seams that `SpliceAdDetector` finds in the MP3, at a confidence of 0.9 or more
- `marked` and `text`: chapters, chapter files and time lists whose title says "sponsor" or "ad"
  (`feeds.is_ad_title`), with the phone's transcript or the published one
- sponsors named in the show notes, where the transcript talks about them at length (`notes.py`)

`labels.py` drops a label when nothing in the words or the notes speaks for an ad, and counts words that
sound like an ad outside all labels as unknown.

The episodes and transcripts are other people's work, published without a licence to reuse them. They
are not part of the repository; keep it that way.

## What has to stay the same as in the app

`spoken.py` and `SpokenWords`, `notes.py` and `ReaderNotes`, `model.Pieces` and `WordPieces`,
`decode.py` and `AdReader.decode`, `model.PAUSES` and `AdReader.PAUSES`. `AdReaderModelTest` compares the
scores of an invented episode.
