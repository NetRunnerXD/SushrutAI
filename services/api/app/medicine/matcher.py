"""Three-band medicine matcher: a name read off a prescription -> Accept, Confirm or Unknown.

The reader (Gemini or the local model) offers one or more spellings for each medicine line; this module checks
them against the drug master and decides how sure we are. It never changes what the doctor wrote: the line keeps
its text as written, and a product is linked without asking only in the Accept band.

  1. Normalise   lower-case; split off the form word (Tab, Cap, Syp), the strength (650 mg, 60K, 500/125) and
                 brand suffixes (D, DSR, LS, MR, SR, XL, CV, Forte, Plus). The suffix is kept: Pan and Pan-D are
                 different products.
  2. Candidates  from every reading, by shared letter trigrams of the name and of its "handwriting skeleton"
                 (rn->m, cl->d, u/v, a/o, n/h, l/1/i folded together), plus every entry with the same sound key.
  3. Re-rank     name similarity (plain and skeleton edit distance, sound key), suffix match, whether the written
                 strength exists for that product, form match.
  4. Decide      Accept: high score, clear margin over the next different product, strength not contradicted.
                 Confirm: plausible candidates, show the top 3. Unknown: keep the text as written and flag it.

Pure Python with no dependencies, so apps/android/.../MedicineMatcher.kt is a line-for-line port and both are
checked against the same golden cases (apps/android/domain/clinical/src/test/resources/golden/med_match.jsonl).
The catalogue is a list of `Entry`; Jan Aushadhi (and any licensed brand list) today, SNOMED CT India Drug
Extension later through another loader that builds the same entries.
"""
from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass, field

VERSION = "match-1.0"

# ---------------------------------------------------------------- thresholds (set on eval/med_match_eval.py)
ACCEPT_SCORE = 92.0      # top candidate's score
ACCEPT_MARGIN = 6.0      # ahead of the best candidate that is a different product
ACCEPT_NAME_SIM = 0.88   # the name itself must be close, whatever the bonuses
CONFIRM_SCORE = 68.0     # below this nothing is offered: Unknown
MAX_CHOICES = 3

# ---------------------------------------------------------------- vocabulary
FORM_WORDS: dict[str, str] = {
    "tab": "TAB", "tabs": "TAB", "tablet": "TAB", "tablets": "TAB", "t": "TAB",
    "cap": "CAP", "caps": "CAP", "capsule": "CAP", "capsules": "CAP", "c": "CAP",
    "syp": "SYP", "syr": "SYP", "syrup": "SYP", "susp": "SUSP", "suspension": "SUSP",
    "inj": "INJ", "injection": "INJ", "infusion": "INJ",
    "drop": "DROPS", "drops": "DROPS", "gtt": "DROPS",
    "oint": "OINT", "ointment": "OINT", "cream": "CREAM", "crm": "CREAM", "gel": "GEL", "lotion": "LOTION",
    "sachet": "SACHET", "powder": "POWDER", "granules": "GRANULES", "inhaler": "INHALER", "rotacap": "ROTACAP",
    "rotacaps": "ROTACAP", "respule": "RESPULE", "respules": "RESPULE", "solution": "SOL", "spray": "SPRAY",
}
# forms a prescription line may say for the same product ("Tab" for a capsule is a common slip; liquids alike)
_FORM_FAMILY = {"TAB": "solid", "CAP": "solid", "SYP": "liquid", "SUSP": "liquid", "SOL": "liquid", "DROPS": "drops",
                "OINT": "topical", "CREAM": "topical", "GEL": "topical", "LOTION": "topical", "INJ": "inj",
                "SACHET": "powder", "POWDER": "powder", "GRANULES": "powder", "INHALER": "inhaled",
                "ROTACAP": "inhaled", "RESPULE": "inhaled", "SPRAY": "spray",
                # codes the catalogue ingest uses (app/medicine/parse.py FORMS)
                "DRY_SYP": "liquid", "EYE_DROPS": "drops", "EAR_DROPS": "drops", "EYE_OINT": "topical",
                "NASAL_SPRAY": "spray"}
# words in catalogue names that are not part of the medicine's name
NOISE = {"ip", "bp", "usp", "and", "with", "of", "for", "oral", "film", "coated", "uncoated", "each", "contains",
         "w", "v", "ml", "mg", "mcg", "gm", "g", "iu", "the", "eye", "ear", "nasal", "dispersible", "chewable",
         "gastro", "resistant", "sustained", "extended", "prolonged", "controlled", "modified", "release",
         "delayed", "enteric", "orally", "disintegrating", "mouth", "dissolving", "dry", "new", "sugar", "free"}
# brand suffixes: a different suffix is a different product
# (any single letter after the name is a suffix too: Pan D, Telma H, Vitamin E)
SUFFIXES = {"dsr", "ls", "mr", "sr", "pr", "dr", "ec", "odt", "xl", "xr", "cr", "er", "cv", "forte", "plus", "ds", "od", "lc", "mf", "am",
            "gp", "sp", "kid", "kids", "junior", "jr", "duo", "trio", "max", "xt", "nt", "fx", "ez", "ct", "dt", "md",
            "hs", "pg", "gm"}
# handwriting confusions, applied to both sides before comparing (multi-letter first)
_SKEL_MULTI = [("rn", "m"), ("in", "m"), ("cl", "d"), ("vv", "w"), ("ii", "u"), ("nn", "m"), ("ph", "f"), ("ck", "k")]
_SKEL_CHAR = str.maketrans({"v": "u", "o": "a", "h": "n", "1": "l", "i": "l", "j": "l", "0": "a", "5": "s",
                            "8": "b", "e": "c", "q": "g", "z": "s", "k": "c"})

_STRENGTH = re.compile(
    r"(?<![a-z0-9])(\d+(?:\.\d+)?)\s*(k|mg|mcg|ug|µg|gm|g|iu|units?|%)?(?:\s*/\s*(\d+(?:\.\d+)?)\s*(mg|mcg|g|ml)?)?"
    r"(?![a-z0-9])", re.I)


def _ascii(s: str) -> str:
    return unicodedata.normalize("NFKD", s).encode("ascii", "ignore").decode()


@dataclass(frozen=True)
class Parts:
    """A medicine name taken apart. `core` is what is compared; the rest only re-ranks."""
    core: str                       # "pan", "paracetamol", "amoxycillin potassium clavulanate"
    suffix: tuple[str, ...] = ()    # ("d",), ("dsr",), ()
    strengths: tuple[float, ...] = ()   # in mg (or IU), e.g. (650.0,), (500.0, 125.0), (60000.0,)
    form: str = ""                  # TAB, CAP, SYP …


def _to_mg(value: float, unit: str) -> float:
    u = (unit or "").lower()
    if u in ("g", "gm"):
        return value * 1000
    if u in ("mcg", "ug", "µg"):
        return value / 1000
    if u == "k":
        return value * 1000
    return value


def parse_strengths(text: str) -> tuple[float, ...]:
    out: list[float] = []
    for m in _STRENGTH.finditer(text.lower()):
        a, ua, b, ub = m.group(1), m.group(2) or "", m.group(3), m.group(4) or ""
        if ua.lower() == "ml":
            continue
        out.append(round(_to_mg(float(a), ua), 4))
        if b and ub.lower() != "ml":                     # "500/125", "500 mg/125 mg"; not "250 mg/5 ml"
            out.append(round(_to_mg(float(b), ub or ua), 4))
    return tuple(dict.fromkeys(out))


def fold_digits(t: str) -> str:
    """'65O' -> '650', '5OO mg' -> '500 mg', 'l0' -> '10': letters read in place of digits inside a number."""
    return re.sub(r"(?<![a-z])(?=[0-9ol]*[0-9])[0-9ol]+(?![a-z])",
                  lambda m: m.group(0).replace("o", "0").replace("l", "1"), t)


# release types catalogues spell out; on a prescription they are the suffix (SR, MR, DR, MD, DT)
_RELEASE = [
    (re.compile(r"\b(sustained|extended|prolonged|controlled)[ -]release\b"), " sr "),
    (re.compile(r"\bmodified[ -]release\b"), " mr "),
    (re.compile(r"\b(gastro[ -]?resistant|enteric[ -]coated|delayed[ -]release)\b"), " dr "),
    (re.compile(r"\b(orally disintegrating|mouth dissolving)\b"), " md "),
    (re.compile(r"\bdispersible\b"), " dt "),
]


def split_name(text: str, form_hint: str = "") -> Parts:
    """'Tab. Pan-D 40 mg' -> core 'pan', suffix ('d',), strengths (40.0,), form 'TAB'."""
    t = fold_digits(_ascii(text or "").lower())
    strengths = parse_strengths(t)
    t = re.sub(r"\(.*?\)", " ", t)                     # "(Paracetamol)" printed beside a brand: not the name
    t = _STRENGTH.sub(" ", t)
    for pat, code in _RELEASE:
        t = pat.sub(code, t)
    t = re.sub(r"[^a-z0-9 ]+", " ", t)                  # Pan-D -> pan d
    form = ""
    core: list[str] = []
    suffix: list[str] = []
    for i, w in enumerate(t.split()):
        if w in FORM_WORDS and (i == 0 or len(w) > 1):
            form = form or FORM_WORDS[w]
            continue
        if w in NOISE or w.isdigit():
            continue
        if core and (w in SUFFIXES or (len(w) == 1 and w.isalpha())):
            suffix.append(w)
            continue
        core.append(w)
    if not form and form_hint:
        form = FORM_WORDS.get(form_hint.lower().strip(" ."), form_hint.upper() if form_hint.upper() in _FORM_FAMILY else "")
    return Parts(" ".join(core), tuple(suffix), strengths, form)


# ---------------------------------------------------------------- string measures
def levenshtein(a: str, b: str) -> int:
    if a == b:
        return 0
    if len(a) < len(b):
        a, b = b, a
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]


def ratio(a: str, b: str) -> float:
    if not a or not b:
        return 0.0
    return 1.0 - levenshtein(a, b) / max(len(a), len(b))


def skeleton(s: str) -> str:
    s = s.replace(" ", "")
    for x, y in _SKEL_MULTI:
        s = s.replace(x, y)
    s = s.translate(_SKEL_CHAR)
    return re.sub(r"(.)\1+", r"\1", s)


def sound_key(s: str) -> str:
    """A small phonetic key for medicine names (a reduced Metaphone): what the word sounds like, without vowels
    after the first letter, so 'Cefixime', 'Sefiksim' and 'Cefexime' share 'SFKSM'."""
    w = re.sub(r"[^a-z]", "", s.lower())
    if not w:
        return ""
    for x, y in (("ph", "f"), ("gh", "g"), ("ck", "k"), ("sch", "sk"), ("th", "t"), ("qu", "kw"), ("x", "ks"),
                 ("wh", "w"), ("kn", "n"), ("ce", "se"), ("ci", "si"), ("cy", "si"), ("ge", "je"), ("gi", "ji"),
                 ("dg", "j")):
        w = w.replace(x, y)
    w = w.translate(str.maketrans({"c": "k", "q": "k", "z": "s", "v": "f", "y": "i", "w": "u"}))
    head, tail = w[0], re.sub(r"[aeiouh]", "", w[1:])
    key = re.sub(r"(.)\1+", r"\1", (head if head not in "aeiou" else "A") + tail)
    return key.upper()


def name_similarity(a: str, b: str) -> float:
    """0..1 between two name cores, forgiving handwriting confusions and word order."""
    if not a or not b:
        return 0.0
    if a == b:
        return 1.0
    best = max(ratio(a.replace(" ", ""), b.replace(" ", "")), 0.97 * ratio(skeleton(a), skeleton(b)))
    ta, tb = a.split(), b.split()
    if len(ta) > 1 or len(tb) > 1:
        best = max(best, ratio(" ".join(sorted(ta)), " ".join(sorted(tb))))
        # every written word found in the catalogue name ("amoxycillin clav" in a long generic name)
        per = [max(max(ratio(x, y), 0.97 * ratio(skeleton(x), skeleton(y))) for y in tb) for x in ta]
        cover = sum(per) / len(per)
        if len(ta) <= len(tb):
            best = max(best, cover * (0.8 + 0.2 * len(ta) / len(tb)))
    if sound_key(a.split()[0]) == sound_key(b.split()[0]) and len(ta) == len(tb):
        best = max(best, 0.9 * best + 0.1)
    return round(min(best, 1.0), 4)


def _trigrams(s: str) -> set[str]:
    s = f"  {s.replace(' ', '')} "
    return {s[i:i + 3] for i in range(len(s) - 2)}


# ---------------------------------------------------------------- catalogue
@dataclass
class Entry:
    id: str
    name: str                                  # as the catalogue prints it
    generics: tuple[str, ...] = ()             # salts, lower case
    strengths: tuple[float, ...] = ()          # mg / IU, one per ingredient
    form: str = ""
    composition_key: str = ""
    source: str = ""                           # janaushadhi | brand_csv | snomed_in …
    parts: Parts = field(init=False)

    def __post_init__(self) -> None:
        p = split_name(self.name)
        self.parts = Parts(p.core, p.suffix, self.strengths or p.strengths, self.form or p.form)

    @property
    def identity(self) -> tuple:
        """Two entries with the same identity are the same medicine for the person (different pack sizes)."""
        return (self.parts.core, self.parts.suffix, tuple(sorted(self.parts.strengths)), self.parts.form)


@dataclass
class Candidate:
    entry: Entry
    score: float
    name_sim: float
    reading: str
    why: list[str]

    def as_dict(self) -> dict:
        return {"id": self.entry.id, "name": self.entry.name, "score": self.score, "name_similarity": self.name_sim,
                "generics": list(self.entry.generics), "strengths": list(self.entry.strengths),
                "form": self.entry.form, "composition_key": self.entry.composition_key, "source": self.entry.source,
                "why": self.why}


@dataclass
class MatchResult:
    as_written: str
    band: str                                  # accept | confirm | unknown
    candidates: list[Candidate]
    reason: str = ""

    @property
    def accepted(self) -> Candidate | None:
        return self.candidates[0] if self.band == "accept" and self.candidates else None

    def as_dict(self) -> dict:
        return {"as_written": self.as_written, "band": self.band, "reason": self.reason, "matcher": VERSION,
                "accepted": self.accepted.as_dict() if self.accepted else None,
                "candidates": [c.as_dict() for c in self.candidates]}


class MedicineIndex:
    """In-memory index over catalogue entries. Building it is cheap; rebuild after an ingest."""

    def __init__(self, entries: list[Entry] | None = None) -> None:
        self.entries: list[Entry] = []
        self._tri: dict[str, list[int]] = {}
        self._sound: dict[str, list[int]] = {}
        self._core: dict[str, list[int]] = {}
        if entries:
            self.build(entries)

    def __len__(self) -> int:
        return len(self.entries)

    def build(self, entries: list[Entry]) -> MedicineIndex:
        self.entries = [e for e in entries if e.parts.core]
        self._tri, self._sound, self._core = {}, {}, {}
        for i, e in enumerate(self.entries):
            core = e.parts.core
            self._core.setdefault(core, []).append(i)
            for g in _trigrams(core) | {f"#{x}" for x in _trigrams(skeleton(core))}:
                self._tri.setdefault(g, []).append(i)
            self._sound.setdefault(sound_key(core.split()[0]), []).append(i)
        return self

    def _shortlist(self, core: str, limit: int = 60) -> list[int]:
        counts: dict[int, int] = {}
        grams = _trigrams(core) | {f"#{x}" for x in _trigrams(skeleton(core))}
        for g in grams:
            for i in self._tri.get(g, ()):
                counts[i] = counts.get(i, 0) + 1
        ranked = sorted(counts, key=lambda i: (-counts[i], i))
        out = dict.fromkeys(ranked[:limit])
        for i in self._sound.get(sound_key(core.split()[0]), ())[:200]:
            out.setdefault(i)
        for i in self._core.get(core, ()):
            out.setdefault(i)
        return list(out)

    def score(self, written: Parts, e: Entry, reading: str) -> Candidate:
        sim = name_similarity(written.core, e.parts.core)
        score, why = 100.0 * sim, [f"name {sim:.2f}"]
        ws, es = set(written.suffix), set(e.parts.suffix)
        if ws != es:
            score -= 12.0 if (ws and es) else 8.0
            why.append("different suffix")
        elif ws:
            score += 3.0
            why.append("same suffix")
        if written.strengths and e.parts.strengths:
            total = round(sum(e.parts.strengths), 4)       # "Augmentin 625" is 500 + 125
            have = set(e.parts.strengths) | {round(x * 1000, 4) for x in e.parts.strengths if x < 1}  # "50" for 50 mcg
            if set(written.strengths) <= have or written.strengths == (total,):
                score += 6.0
                why.append("strength exists")
            else:
                score -= 15.0
                why.append("strength differs")
        fw, fe = _FORM_FAMILY.get(written.form), _FORM_FAMILY.get(e.parts.form)
        if fw and fe:
            if fw == fe:
                score += 2.0
            else:
                score -= 10.0
                why.append("form differs")
        return Candidate(e, round(max(0.0, score), 1), sim, reading, why)   # may pass 100 with bonuses

    def match(self, readings: list[str] | str, strength: str = "", form: str = "") -> MatchResult:
        """`readings`: the reader's spellings of one medicine, best first (just one today)."""
        readings = [readings] if isinstance(readings, str) else [r for r in readings if r and r.strip()]
        as_written = readings[0].strip() if readings else ""
        best: dict[int, Candidate] = {}
        written_first: Parts | None = None
        for rank, r in enumerate(readings[:3]):
            p = split_name(f"{r} {strength}", form)
            if not p.strengths and strength:
                p = Parts(p.core, p.suffix, parse_strengths(strength), p.form)
            if written_first is None:
                written_first = p
            if not p.core or len(p.core.replace(" ", "")) < 2:
                continue
            for i in self._shortlist(p.core):
                c = self.score(p, self.entries[i], r)
                c.score = round(c.score - 2.0 * rank, 1)      # later readings are the reader's second guesses
                if i not in best or c.score > best[i].score:
                    best[i] = c
        ranked = sorted(best.values(), key=lambda c: (-c.score, -c.name_sim, c.entry.name))
        # one candidate per medicine (pack sizes of the same product collapse)
        seen, uniq = set(), []
        for c in ranked:
            if c.entry.identity in seen:
                continue
            seen.add(c.entry.identity)
            uniq.append(c)
        if not uniq or uniq[0].score < CONFIRM_SCORE:
            return MatchResult(as_written, "unknown", [], "no catalogue medicine is close to what is written")
        top = uniq[0]
        runner = uniq[1].score if len(uniq) > 1 else 0.0
        strength_bad = "strength differs" in top.why
        suffix_bad = "different suffix" in top.why        # Rantac D is not Rantac, Ondem MD is not Ondem
        form_bad = "form differs" in top.why              # a syrup written, only a tablet in the catalogue
        written_has_strength = bool(written_first and written_first.strengths)
        sibling_strengths = written_first is not None and not written_has_strength and any(
            c.entry.parts.core == top.entry.parts.core and c.entry.parts.suffix == top.entry.parts.suffix
            and c.entry.parts.strengths != top.entry.parts.strengths for c in uniq[1:4])
        if (top.score >= ACCEPT_SCORE and top.score - runner >= ACCEPT_MARGIN and top.name_sim >= ACCEPT_NAME_SIM
                and not strength_bad and not suffix_bad and not form_bad and not sibling_strengths):
            return MatchResult(as_written, "accept", [top], "clear match")
        choices = [c for c in uniq[:MAX_CHOICES] if c.score >= CONFIRM_SCORE - 4]
        reason = ("the written strength is not made for this medicine" if strength_bad else
                  "the closest medicine has a different suffix (such as D, SR or MD)" if suffix_bad else
                  "the closest medicine comes in a different form" if form_bad else
                  "made in more than one strength and none is written" if sibling_strengths else
                  "two or more medicines are close" if top.score - runner < ACCEPT_MARGIN else
                  "close, but not close enough to link without asking")
        return MatchResult(as_written, "confirm", choices, reason)


# ---------------------------------------------------------------- loaders
def entry_from_composition(id: str, name: str, composition: list[dict], form: str = "", composition_key: str = "",
                           source: str = "") -> Entry:
    """From the database's Product fields: composition [{"generic", "strength", "unit"}]."""
    generics, strengths = [], []
    for c in composition or []:
        g = str(c.get("generic") or "").strip().lower()
        if g:
            generics.append(g)
        v = c.get("strength")
        if isinstance(v, (int, float)) and v > 0:
            strengths.append(round(_to_mg(float(v), str(c.get("unit") or "mg")), 4))
    return Entry(id, name, tuple(generics), tuple(strengths), (form or "").upper(), composition_key, source)


def entries_from_tsv(text: str) -> list[Entry]:
    """The shared test catalogue (golden/med_catalogue.tsv): id, name, generic:mg|…, form, source."""
    out = []
    for line in text.splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        id_, name, comp, form, source = (line.split("\t") + [""] * 5)[:5]
        generics, strengths = [], []
        for part in comp.split("|"):
            g, _, mg = part.partition(":")
            if g.strip():
                generics.append(g.strip().lower())
            if mg.strip():
                strengths.append(float(mg))
        key = "+".join(sorted(f"{g}:{s:g}mg" for g, s in zip(generics, strengths))) if strengths else "+".join(sorted(generics))
        out.append(Entry(id_, name, tuple(generics), tuple(strengths), form.strip().upper(), key, source.strip()))
    return out
