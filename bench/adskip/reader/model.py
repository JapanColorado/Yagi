"""The network (BERT-mini with a pause and a sponsor mark per word), its tokeniser and its input."""

import json
import re
import unicodedata

import numpy as np
import torch
from torch import nn

import weights

PAUSES = (0.2, 0.5, 1.0, 2.0)
AD, START, END = 0, 1, 2


class Pieces:
    """Uncased WordPiece for single words; WordPieces.java does the same in the app."""

    def __init__(self, vocab):
        with open(vocab, encoding="utf-8") as f:
            self.ids = {line.rstrip("\n"): i for i, line in enumerate(f)}
        self.cache = {}

    def word(self, word):
        if word not in self.cache:
            plain = "".join(
                c
                for c in unicodedata.normalize("NFD", word.lower())
                if unicodedata.category(c) != "Mn"
            )
            self.cache[word] = [
                i for t in re.findall(r"[a-z0-9]+|[^\sa-z0-9]", plain) for i in self._split(t)
            ]
        return self.cache[word]

    def _split(self, token):
        out, at = [], 0
        while at < len(token):
            for end in range(len(token), at, -1):
                piece = ("##" if at else "") + token[at:end]
                if piece in self.ids:
                    out.append(self.ids[piece])
                    at = end
                    break
            else:
                return [self.ids["[UNK]"]]
        return out


def pause_classes(words):
    """1 to 5 per word: how long the pause before it is."""
    out = np.zeros(len(words), np.int8)
    previous = None
    for i, (_, start, end) in enumerate(words):
        pause = 0 if previous is None else round(start - previous, 3)
        out[i] = 1 + sum(pause >= limit for limit in PAUSES)
        previous = end
    return out


class Block(nn.Module):
    def __init__(self, width, heads, inner, dropout):
        super().__init__()
        self.heads = heads
        self.q, self.k, self.v, self.o = (nn.Linear(width, width) for _ in range(4))
        self.n1 = nn.LayerNorm(width, eps=1e-12)
        self.f1, self.f2 = nn.Linear(width, inner), nn.Linear(inner, width)
        self.n2 = nn.LayerNorm(width, eps=1e-12)
        self.dropout = nn.Dropout(dropout)

    def forward(self, x, mask):
        b, t, d = x.shape
        q, k, v = (
            f(x).view(b, t, self.heads, d // self.heads).transpose(1, 2)
            for f in (self.q, self.k, self.v)
        )
        a = nn.functional.scaled_dot_product_attention(
            q, k, v, attn_mask=mask, dropout_p=self.dropout.p if self.training else 0.0
        )
        x = self.n1(x + self.dropout(self.o(a.transpose(1, 2).reshape(b, t, d))))
        return self.n2(x + self.dropout(self.f2(nn.functional.gelu(self.f1(x)))))


class Tagger(nn.Module):
    """Three scores per token: inside an ad, first word of one, first word after one."""

    PAUSE_CLASSES = 6
    MARKS = 5

    def __init__(self, e, d, h, ff, L, dr=0.1):
        super().__init__()
        self.cfg = {"e": e, "d": d, "h": h, "ff": ff, "L": L}
        self.we = nn.Embedding(30522, e)
        self.pe = nn.Embedding(512, e)
        self.te = nn.Embedding(2, e)
        self.ge = nn.Embedding(self.PAUSE_CLASSES, e)
        self.fe = nn.Embedding(self.MARKS, e)
        self.n = nn.LayerNorm(e, eps=1e-12)
        self.b = nn.ModuleList(Block(d, h, ff, dr) for _ in range(L))
        self.dr = nn.Dropout(dr)
        self.head = nn.Linear(d, 3)
        nn.init.zeros_(self.ge.weight)
        nn.init.zeros_(self.fe.weight)
        nn.init.normal_(self.head.weight, std=0.02)
        nn.init.zeros_(self.head.bias)

    def forward(self, ids, pause, mark, mask):
        x = self.we(ids) + self.pe.weight[: ids.shape[1]] + self.te.weight[0]
        x = self.dr(self.n(x + self.ge(pause) + self.fe(mark)))
        for block in self.b:
            x = block(x, mask[:, None, None, :])
        return self.head(x)


def pretrained(folder, dropout=0.1):
    """The untrained tagger around Google's weights (config.json and pytorch_model.bin)."""
    with open(folder / "config.json") as f:
        c = json.load(f)
    source = {
        k.removeprefix("bert.").replace("gamma", "weight").replace("beta", "bias"): v
        for k, v in weights.read(folder / "pytorch_model.bin").items()
    }
    m = Tagger(
        c["hidden_size"], c["hidden_size"], c["num_attention_heads"],
        c["intermediate_size"], c["num_hidden_layers"], dropout,
    )
    names = {
        "we.weight": "embeddings.word_embeddings.weight",
        "pe.weight": "embeddings.position_embeddings.weight",
        "te.weight": "embeddings.token_type_embeddings.weight",
        "n.weight": "embeddings.LayerNorm.weight",
        "n.bias": "embeddings.LayerNorm.bias",
    }
    layer = {
        "q": "attention.self.query", "k": "attention.self.key", "v": "attention.self.value",
        "o": "attention.output.dense", "n1": "attention.output.LayerNorm",
        "f1": "intermediate.dense", "f2": "output.dense", "n2": "output.LayerNorm",
    }
    for i in range(c["num_hidden_layers"]):
        for short, long in layer.items():
            for part in ("weight", "bias"):
                names[f"b.{i}.{short}.{part}"] = f"encoder.layer.{i}.{long}.{part}"
    missing = m.load_state_dict({a: source[b] for a, b in names.items()}, strict=False)
    assert all(k.startswith(("ge", "fe", "head")) for k in missing.missing_keys)
    return m


def load(path):
    saved = torch.load(path, weights_only=True)
    m = Tagger(**saved["cfg"], dr=0)
    m.load_state_dict(saved["sd"])
    return m.eval()
