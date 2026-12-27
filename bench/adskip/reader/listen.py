"""The phone's recogniser (sherpa-onnx, zipformer trained on GigaSpeech) on parts of a file."""

import subprocess

import numpy as np
import sherpa_onnx

RATE = 16000
LONGEST = 28  # seconds heard at a time


def recogniser(folder):
    parts = {n: str(folder / f"{n}-epoch-30-avg-1.int8.onnx") for n in ("encoder", "decoder", "joiner")}
    return sherpa_onnx.OfflineRecognizer.from_transducer(
        **parts, tokens=str(folder / "tokens.txt"), num_threads=1
    )


def samples(path, start, seconds):
    raw = subprocess.run(
        ["ffmpeg", "-v", "error", "-threads", "1", "-ss", f"{start:.3f}", "-t", f"{seconds:.3f}",
         "-i", path, "-map", "0:a:0", "-ac", "1", "-ar", str(RATE), "-f", "s16le", "-"],
        capture_output=True, check=True,
    ).stdout
    return np.frombuffer(raw, np.int16).astype(np.float32) / 32768


def words(rec, path, start, end):
    """[[word, start, end]] of a part of the episode; long parts are cut where it is quietest."""
    x, out, at = samples(path, start, end - start), [], 0
    while at < len(x) - RATE // 10:
        stop = min(len(x), at + LONGEST * RATE)
        if stop < len(x):
            tail = x[stop - 6 * RATE : stop]
            power = np.cumsum(np.r_[0, tail * tail])
            quiet = (power[4800:] - power[:-4800])[::160]
            stop += -6 * RATE + 2400 + int(quiet.argmin()) * 160
        stream = rec.create_stream()
        stream.accept_waveform(RATE, x[at:stop])
        rec.decode_stream(stream)
        first = len(out)
        for token, t in zip(stream.result.tokens, stream.result.timestamps):
            t = start + at / RATE + t
            if token.startswith((" ", "\u2581")) or len(out) == first:
                out.append([token.strip(" \u2581").lower(), round(t, 2), 0])
            else:
                out[-1][0] += token.lower()
            out[-1][2] = round(t + 0.12, 2)
        at = stop
    return [w for w in out if w[0]]
