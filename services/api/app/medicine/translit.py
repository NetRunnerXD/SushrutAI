"""Medicine names typed or spoken in an Indian script ("পারাসিটামল", "क्रोसिन", "டோலோ") turned into the Latin names the
catalogue uses. The nine Brahmi-derived Unicode blocks share one layout, so one table serves them all. Names are then
compared by sound ("krosin" ~ "crocin"), because no two people spell a medicine the same way. Used only to search: the
person always sees and picks the medicine by its real name."""
from __future__ import annotations

import re

from rapidfuzz import fuzz, process

_BLOCKS = range(0x0900, 0x0D80, 0x80)   # Devanagari, Bengali, Gurmukhi, Gujarati, Odia, Tamil, Telugu, Kannada, Malayalam
_VOWEL = {0x05: "a", 0x06: "a", 0x07: "i", 0x08: "i", 0x09: "u", 0x0A: "u", 0x0B: "ri", 0x0D: "e", 0x0E: "e", 0x0F: "e",
          0x10: "ai", 0x11: "o", 0x12: "o", 0x13: "o", 0x14: "au"}
_SIGN = {0x3E: "a", 0x3F: "i", 0x40: "i", 0x41: "u", 0x42: "u", 0x43: "ri", 0x45: "e", 0x46: "e", 0x47: "e", 0x48: "ai",
         0x49: "o", 0x4A: "o", 0x4B: "o", 0x4C: "au", 0x57: "au"}
_CONS = dict(zip(range(0x15, 0x3A), ["k", "kh", "g", "gh", "n", "ch", "chh", "j", "jh", "n", "t", "th", "d", "dh", "n", "t",
                                     "th", "d", "dh", "n", "n", "p", "ph", "b", "bh", "m", "y", "r", "r", "l", "l", "l",
                                     "v", "sh", "sh", "s", "h"]))
_CONS |= {0x58: "k", 0x59: "kh", 0x5A: "g", 0x5B: "z", 0x5C: "r", 0x5D: "r", 0x5E: "f", 0x5F: "y"}
_VIRAMA, _NUKTA, _ANUSVARA = 0x4D, 0x3C, (0x01, 0x02, 0x70)


def has_indic(text: str) -> bool:
    return any(0x0900 <= ord(c) < 0x0D80 for c in text)


def to_latin(text: str) -> str:
    out: list[str] = []
    bare = False                      # the last letter was a consonant still carrying its built-in "a"
    for ch in text:
        cp = ord(ch)
        if not 0x0900 <= cp < 0x0D80:
            out.append(ch)            # at the end of a word the built-in "a" is silent
            bare = False
            continue
        k = cp % 0x80
        if k in _CONS or cp == 0x09CE or cp in (0x09F0, 0x09F1):
            if bare:
                out.append("a")
            out.append("t" if cp == 0x09CE else "r" if cp == 0x09F0 else "v" if cp == 0x09F1
                       else "s" if cp == 0x0B9A else _CONS[k])   # Tamil has one letter for ch and s; names use it as s
            bare = cp != 0x09CE
        elif k in _SIGN:
            out.append(_SIGN[k])
            bare = False
        elif k == _VIRAMA:
            bare = False
        elif k in _ANUSVARA:
            out.append(("a" if bare else "") + "n")
            bare = False
        elif k in _VOWEL:
            out.append(("a" if bare else "") + _VOWEL[k])
            bare = False
        elif 0x66 <= k <= 0x6F:
            out.append(str(k - 0x66))
            bare = False
    return "".join(out)


def sound(word: str) -> str:
    w = re.sub(r"(?<=[^aeiou])y(?=a)", "", word.lower())   # "pyarasitamol": the y only marks a flat "a"
    for a, b in (("ph", "f"), ("ck", "k"), ("sch", "s"), ("sh", "s"), ("x", "ks"), ("q", "k"), ("z", "j"), ("w", "v"),
                 ("oo", "u"), ("ee", "i"), ("y", "i")):
        w = w.replace(a, b)
    w = re.sub(r"c(?=[ei])", "s", w).replace("ch", "k").replace("c", "k")
    w = re.sub(r"(?<=[bdgjkt])h", "", w)
    return re.sub(r"(.)\1+", r"\1", w).rstrip("e")


def nearest(word: str, vocab: dict[str, str], cutoff: float = 80) -> str | None:
    """The known name that sounds closest. vocab: sound -> name (see sounds())."""
    s = sound(word)
    if len(s) < 4:
        return vocab.get(s)
    hit = process.extractOne(s, vocab.keys(), scorer=fuzz.ratio, score_cutoff=cutoff)
    return vocab[hit[0]] if hit else None


def sounds(names) -> dict[str, str]:
    out: dict[str, str] = {}
    for n in names:
        if len(n) >= 3 and n.isascii():
            out.setdefault(sound(n), n)
    return out
