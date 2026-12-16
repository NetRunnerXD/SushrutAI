"""Convert the generated Android clinical data files (apps/android/.../clinical/data/*Data.kt) to TypeScript.

The Kotlin files are themselves generated from services/api by apps/android/tools/gen_clinical_kotlin.py, and contain
only literals: strings, numbers, booleans, null, listOf / setOf / mapOf / emptyList / emptyMap, `a to b` pairs,
Rx("…", flag) and data-class constructors with named arguments. This parses that subset and writes the same values as
TypeScript, so the web engine runs on exactly the data the phone runs on.

    python apps/web/tools/kt_data_to_ts.py
"""
from __future__ import annotations

import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SRC = ROOT / "apps/android/domain/clinical/src/main/kotlin/ai/sushrut/clinical/data"
OUT = ROOT / "apps/web/lib/engine/clinical/data"
FILES = ["ClassificationData", "ConversationData", "ExtractData", "InvestigationData", "PromptData", "RoutingData",
         "SafetyData", "SpecialistData", "TemporalData", "VitalsData"]

TOKEN = re.compile(r'\s+|//[^\n]*|"(?:\\.|[^"\\])*"|-?\d+(?:\.\d+)?(?:[eE]-?\d+)?|[A-Za-z_][A-Za-z0-9_]*|[(),=<>:?{}.]')


def tokens(src: str) -> list[str]:
    out, i = [], 0
    while i < len(src):
        m = TOKEN.match(src, i)
        if not m:
            raise SyntaxError(f"bad char {src[i]!r} at {i}: {src[i-40:i+40]!r}")
        t = m.group(0)
        i = m.end()
        if t.strip() and not t.startswith("//"):
            out.append(t)
    return out


def kstring(tok: str) -> str:
    body = tok[1:-1]
    out, i = [], 0
    while i < len(body):
        c = body[i]
        if c == "\\":
            n = body[i + 1]
            out.append({"n": "\n", "r": "\r", "t": "\t", "\\": "\\", '"': '"', "$": "$", "'": "'"}.get(n, "\\" + n))
            i += 2
        else:
            out.append(c)
            i += 1
    return "".join(out)


class P:
    def __init__(self, toks: list[str]):
        self.t, self.i = toks, 0

    def peek(self, k: int = 0) -> str | None:
        return self.t[self.i + k] if self.i + k < len(self.t) else None

    def take(self, want: str | None = None) -> str:
        tok = self.t[self.i]
        if want is not None and tok != want:
            raise SyntaxError(f"want {want!r} got {tok!r} near {self.t[self.i-8:self.i+8]}")
        self.i += 1
        return tok

    def value(self):
        tok = self.take()
        if tok.startswith('"'):
            v = ("str", kstring(tok))
        elif re.fullmatch(r"-?\d+(?:\.\d+)?(?:[eE]-?\d+)?", tok):
            v = ("num", float(tok) if any(c in tok for c in ".eE") else int(tok))
        elif tok in ("true", "false"):
            v = ("bool", tok == "true")
        elif tok == "null":
            v = ("null", None)
        elif re.fullmatch(r"[A-Za-z_]\w*", tok) and self.peek() == "(":
            v = self.call(tok)
        else:
            raise SyntaxError(f"unexpected {tok!r} near {self.t[self.i-8:self.i+8]}")
        if self.peek() == "to":
            self.take()
            v = ("pair", v, self.value())
        return v

    def call(self, name: str):
        self.take("(")
        args: list = []
        named: dict = {}
        while self.peek() != ")":
            if re.fullmatch(r"[A-Za-z_]\w*", self.peek() or "") and self.peek(1) == "=":
                k = self.take()
                self.take("=")
                named[k] = self.value()
            else:
                args.append(self.value())
            if self.peek() == ",":
                self.take()
        self.take(")")
        if name in ("listOf", "emptyList"):
            return ("list", args)
        if name in ("setOf", "emptySet"):
            return ("set", args)
        if name in ("mapOf", "emptyMap"):
            return ("map", args)
        if name == "Rx":
            return ("rx", args[0][1], bool(args[1][1]) if len(args) > 1 else False)
        if args:
            raise SyntaxError(f"positional constructor {name} not supported")
        return ("obj", name, named)


def ts(v, ind: int = 1) -> str:
    pad = "  " * ind
    kind = v[0]
    if kind == "str":
        return json.dumps(v[1], ensure_ascii=False)
    if kind == "num":
        return repr(v[1]) if isinstance(v[1], float) else str(v[1])
    if kind == "bool":
        return "true" if v[1] else "false"
    if kind == "null":
        return "null"
    if kind == "rx":
        return f"rx({json.dumps(v[1], ensure_ascii=False)}, {'true' if v[2] else 'false'})"
    if kind == "pair":
        return f"[{ts(v[1], ind + 1)}, {ts(v[2], ind + 1)}]"
    if kind in ("list", "set"):
        if not v[1]:
            return "[]" if kind == "list" else "new Set<never>()"
        items = ",\n".join(f"{pad}  {ts(x, ind + 1)}" for x in v[1])
        arr = f"[\n{items},\n{pad}]"
        return arr if kind == "list" else f"new Set({arr})"
    if kind == "map":
        if not v[1]:
            return "new Map()"
        items = ",\n".join(f"{pad}  {ts(x, ind + 1)}" for x in v[1])
        return f"new Map([\n{items},\n{pad}])"
    if kind == "obj":
        fields = ",\n".join(f"{pad}  {k}: {ts(x, ind + 1)}" for k, x in v[2].items())
        return f"{{\n{fields},\n{pad}}}"
    raise TypeError(kind)


TYPE_MAP = [
    (r"\bList<", "Array<"), (r"\bSet<", "Set<"), (r"\bMap<", "Map<"), (r"\bPair<((?:[^<>,]|<[^<>]*>)+), ((?:[^<>,]|<[^<>]*>)+)>", r"[\1, \2]"),
    (r"\bString\b", "string"), (r"\bInt\b", "number"), (r"\bDouble\b", "number"), (r"\bBoolean\b", "boolean"),
    (r"\?", " | null"),
]


def tstype(kt: str) -> str:
    out = kt
    for _ in range(4):  # nested Pair<List<…>, …>
        for a, b in TYPE_MAP:
            out = re.sub(a, b, out)
    return out


def convert(name: str) -> None:
    src = (SRC / f"{name}.kt").read_text(encoding="utf-8")
    body = src[src.index(f"object {name}"):]
    decl = re.compile(r"\n    (?:const )?val (\w+)(?:: ([^=\n]+?))? = ")
    marks = list(decl.finditer(body))
    used: set[str] = set()
    lines = [f"// GENERATED by apps/web/tools/kt_data_to_ts.py from apps/android/.../data/{name}.kt — do not edit by hand.",
             "/* eslint-disable */"]
    out_vals = []
    for k, m in enumerate(marks):
        end = marks[k + 1].start() if k + 1 < len(marks) else body.rindex("}")
        p = P(tokens(body[m.end():end]))
        v = p.value()
        if p.i != len(p.t):
            raise SyntaxError(f"{name}.{m.group(1)}: trailing {p.t[p.i:p.i+5]}")
        ktype = m.group(2)
        types = set(re.findall(r"\b([A-Z]\w+)\b", ktype or "")) - {"List", "Set", "Map", "Pair", "String", "Int", "Double", "Boolean"}
        used |= types
        ann = f": {tstype(ktype.strip())}" if ktype else ""
        out_vals.append(f"export const {m.group(1)}{ann} = {ts(v)};")
    imports = sorted(used - {"Rx"})
    head = ["import { rx, type Rx } from '../rx.ts';"]
    if imports:
        head.append(f"import type {{ {', '.join(imports)} }} from './model.ts';")
    text = "\n".join(lines + head + [""] + ["\n\n".join(out_vals)]) + "\n"
    if "rx(" not in text.split("\n", 4)[-1] and "Rx" not in text.split("\n", 4)[-1]:
        text = text.replace("import { rx, type Rx } from '../rx.ts';\n", "")
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / f"{name[0].lower()}{name[1:]}.ts").write_text(text, encoding="utf-8")
    print(f"{name}: {len(marks)} values")


if __name__ == "__main__":
    for f in FILES:
        convert(f)
