"""Medical-image read by the Gemini vision model (app/llm/gemini_vision.py): what kind of image it is, a plain
description, and each finding with the model's confidence and a box around where it is.

One call replaces the two MedGemma calls (image type, then description). What is shown is decided here, not by
the model: a finding is shown only at or above SHOW_AT, calibrated on labelled films (eval/xray_gemini_eval.py):
normal chest films and non-fractured bones must stay quiet, abnormal ones must be found. On chest films the
dedicated screening model (screen.py) is a second opinion: when it flags the same kind of finding the band is
"likely", otherwise "possible".
The boxes are approximate: no public set used here has doctors' boxes to check them against.
"""
from __future__ import annotations

import base64
import io
import re

from PIL import Image, ImageDraw, ImageFont

from app.llm import gemini_vision as gv

MODALITIES = ["chest_xray", "other_xray", "ct", "mri", "ultrasound", "skin", "eye_fundus", "ecg", "lab_report",
              "prescription", "document", "photo", "other"]
# Calibrated 2026-12-06 on 40 films per class (eval/xray_gemini_eval.py, xray_screen_combo_eval.py; prompt v2):
#   chest: >= 90 alone, or >= 70 when the screening model flags the same kind -> false alarms 2.5% of normal
#          films, pneumonia found on 77.5% (v1 prompt at 60: 7.5% / 62.5%).
#   bone:  >= 90 -> false alarms 5.1%, fractures found on 36.8%. Most fractures are missed at any cutoff: the
#          app says so when nothing is found.
# Other modalities are not measured; they use the same strict cutoff. Findings below it are not shown at all.
SHOW_AT = {"chest_xray": 90, "other_xray": 90}
DEFAULT_SHOW_AT = 90
SCREEN_SHOW_AT = 70  # with the screening model's agreement
LIKELY_AT = 95  # "likely" on its own only at this level; below it, "likely" needs the screening model too

SYSTEM = ("You are a careful radiology assistant for a patient app in India. Report only what is visible on this "
          "image. Most films are normal: when nothing is clearly abnormal, say so and return no findings. Never "
          "report a device, line or tube that is not plainly present. Never give a definitive diagnosis.")
PROMPT = """Look at this medical image.
modality: one of chest_xray, other_xray, ct, mri, ultrasound, skin, eye_fundus, ecg, lab_report, prescription,
document, photo, other. body_part and view (e.g. "chest", "PA"; "left wrist", "lateral").
image_quality: good, limited (rotated, under/over-exposed, cropped) or poor.
findings: each clearly visible abnormality, most important first (at most 6). For each:
- label: the radiology term (e.g. "right lower zone consolidation", "left pleural effusion", "distal radius fracture",
  "cardiomegaly", "pneumothorax")
- category: one of lung_opacity, effusion, cardiomegaly, pneumothorax, edema, nodule_mass, fracture, dislocation,
  device, other
- plain: the same in simple words a patient understands, without frightening language
- location: where it is on the patient's body (patient's left/right; the film's left is the patient's right)
- confidence: 0-100, how sure you are that this finding is truly present (50 = coin flip). Be strict.
- box_2d: [ymin, xmin, ymax, xmax] around the finding, normalised to 0-1000 on this image
- urgent: true only for findings that need same-day care (e.g. large pneumothorax, displaced fracture)
summary: 2-4 short sentences in {lang} for the patient: what kind of image it is, what looks normal, what may
need a doctor's attention. No diagnosis, no medicines. {question}"""
SCHEMA = {
    "type": "OBJECT",
    "properties": {
        "modality": {"type": "STRING", "enum": MODALITIES},
        "body_part": {"type": "STRING"}, "view": {"type": "STRING"},
        "image_quality": {"type": "STRING", "enum": ["good", "limited", "poor"]},
        "findings": {"type": "ARRAY", "items": {"type": "OBJECT", "properties": {
            "label": {"type": "STRING"},
            "category": {"type": "STRING", "enum": ["lung_opacity", "effusion", "cardiomegaly", "pneumothorax", "edema",
                                                    "nodule_mass", "fracture", "dislocation", "device", "other"]},
            "plain": {"type": "STRING"}, "location": {"type": "STRING"},
            "confidence": {"type": "INTEGER"},
            "box_2d": {"type": "ARRAY", "items": {"type": "INTEGER"}},
            "urgent": {"type": "BOOLEAN"}},
            "required": ["label", "category", "plain", "location", "confidence", "box_2d", "urgent"],
            "propertyOrdering": ["label", "category", "plain", "location", "confidence", "box_2d", "urgent"]}},
        "summary": {"type": "STRING"},
    },
    "required": ["modality", "image_quality", "findings", "summary"],
    "propertyOrdering": ["modality", "body_part", "view", "image_quality", "findings", "summary"],
}
# v2: the model writes a short systematic review before it lists findings (a field ordered before "findings", so
# it is generated first), and sees the film at a higher resolution. Compared with v1 in eval/xray_gemini_eval.py.
SYSTEM_V2 = ("You are a careful radiology assistant for a patient app in India. Report only what is visible on this "
             "image. Normal films are common, but subtle findings (a faint lung patch, a thin fracture line) are easy "
             "to miss: look systematically before you decide. Never give a definitive diagnosis.")
PROMPT_V2 = """Look at this medical image.
modality: one of chest_xray, other_xray, ct, mri, ultrasound, skin, eye_fundus, ecg, lab_report, prescription,
document, photo, other. body_part and view (e.g. "chest", "PA"; "left wrist", "lateral").
image_quality: good, limited (rotated, under/over-exposed, cropped) or poor.
review: before listing findings, check systematically in under 80 words.
- Chest film: each lung zone (upper, middle, lower; right and left) for patchy or hazy opacity, air bronchograms
  or loss of a heart or diaphragm border; costophrenic angles; heart size; pleura for a lung edge.
- Bone or joint film: trace the outer edge (cortex) of every bone shown for a break, step, bulge or buckle; look
  for a dark or bright line across the bone, angulation, joint alignment and soft-tissue swelling.
findings: each abnormality you see after this review, most important first (at most 6). Lines, tubes, leads and
other devices are not findings: leave them out. For each:
- label: the radiology term (e.g. "right lower zone consolidation", "left pleural effusion", "distal radius fracture")
- category: one of lung_opacity, effusion, cardiomegaly, pneumothorax, edema, nodule_mass, fracture, dislocation,
  device, other
- plain: the same in simple words a patient understands, without frightening language
- location: where it is on the patient's body (patient's left/right; the film's left is the patient's right)
- confidence: 0-100, how sure you are that this finding is truly present (50 = coin flip)
- box_2d: [ymin, xmin, ymax, xmax] tightly around the finding, normalised to 0-1000 on this image
- urgent: true only for findings that need same-day care (e.g. large pneumothorax, displaced fracture)
summary: 2-4 short sentences in {lang} for the patient: what kind of image it is, what looks normal, what may
need a doctor's attention. If you report no fracture on a bone film, say none was clearly seen and that small breaks
can be missed on an X-ray; never say the bone is definitely not broken. No diagnosis, no medicines. {question}"""
SCHEMA_V2 = {**SCHEMA, "properties": {**SCHEMA["properties"], "review": {"type": "STRING"}},
             "propertyOrdering": ["modality", "body_part", "view", "image_quality", "review", "findings", "summary"]}
VERSIONS = {"v1": (SYSTEM, PROMPT, SCHEMA, 1536), "v2": (SYSTEM_V2, PROMPT_V2, SCHEMA_V2, 2048)}
VERSION = "v2"  # the one the app uses: v2 found more pneumonia at fewer false alarms (eval/reports/xray_gemini_v2.json)

# screening-model key (chest_xray.py) -> the categories it can confirm
SCREEN_CONFIRMS = {"Lung": {"lung_opacity", "edema"}, "Effusion": {"effusion"}, "Cardiomegaly": {"cardiomegaly"},
                   "Edema": {"edema"}, "Pneumothorax": {"pneumothorax"}}
_BOTH_LUNGS = re.compile(r"\b(both|bilateral|bilaterally|diffuse)\b", re.I)


def screen_agrees(f: dict, flags: set[str]) -> bool:
    """Whether the screening model's flags back this reader finding. Fluid in the lungs (edema) shows as haze across
    both lungs, which the reader often files as lung_opacity, so an Edema flag also backs a lung_opacity finding in
    both lungs; a one-sided haze stays unconfirmed (eval/reports/xray_screen_combo_v2.json: confirming one-sided
    haze added a false alarm on normal films and caught no more pneumonia)."""
    cat = f.get("category")
    if any(cat in SCREEN_CONFIRMS.get(k, ()) for k in flags):
        return True
    return cat == "lung_opacity" and "Edema" in flags and bool(_BOTH_LUNGS.search(str(f.get("location") or "")))


async def read(img: Image.Image, lang: str = "English", question: str = "",
               version: str | None = None, *, told_scan: bool = False) -> tuple[dict, str, int]:
    """`told_scan`: the person said this is an X-ray or scan, so a film with writing on it is not taken for a paper."""
    system, prompt, schema, side = VERSIONS[version or VERSION]
    q = f"The patient asks: {question.strip()} — answer it in the summary if the image allows." if question.strip() else ""
    if told_scan:
        q = ("The person uploaded this as an X-ray, scan or medical photo. Choose lab_report, prescription or document only "
             "when it is plainly a page of text with no medical image on it. " + q).strip()
    raw, model, ms = await gv.read_json(prompt.format(lang=lang, question=q), gv.image_b64(img, max_side=side), schema,
                                        system=system, max_tokens=3072)
    return (raw if isinstance(raw, dict) else {}), model, ms


def _box(b, w: int, h: int) -> tuple[int, int, int, int] | None:
    """[ymin, xmin, ymax, xmax] 0-1000 -> pixel (left, top, right, bottom), or None if it is not a real box."""
    if not isinstance(b, list) or len(b) != 4 or not all(isinstance(v, (int, float)) for v in b):
        return None
    y0, x0, y1, x1 = (max(0.0, min(1000.0, float(v))) for v in b)
    if y1 - y0 < 8 or x1 - x0 < 8 or (y1 - y0) * (x1 - x0) > 0.95 * 1e6:  # a dot, or the whole image
        return None
    return round(x0 / 1000 * w), round(y0 / 1000 * h), round(x1 / 1000 * w), round(y1 / 1000 * h)


def findings(raw: dict, screening: dict | None = None) -> list[dict]:
    """The findings to show, strongest first: confidence >= the modality's SHOW_AT, or >= SCREEN_SHOW_AT when the
    screening model flags the same kind; with a band and whether it agrees. Devices are not findings."""
    show_at = SHOW_AT.get(raw.get("modality") or "", DEFAULT_SHOW_AT)
    flagged = {f["key"] for f in (screening or {}).get("flagged", [])}
    screened = bool(screening)
    out = []
    for f in raw.get("findings") or []:
        try:
            conf = int(round(float(f.get("confidence", 0))))
        except (TypeError, ValueError):
            continue
        cat = f.get("category") or "other"
        agrees = screen_agrees(f, flagged) if screened and cat in set().union(*SCREEN_CONFIRMS.values()) else None
        if cat == "device" or not (conf >= show_at or (agrees and conf >= SCREEN_SHOW_AT)):
            continue
        band = "likely" if conf >= LIKELY_AT or agrees else "possible"
        if agrees is False and conf < LIKELY_AT:
            band = "possible"
        out.append({"label": str(f.get("label") or "").strip(), "category": cat, "plain": str(f.get("plain") or "").strip(),
                    "location": str(f.get("location") or "").strip(), "confidence": max(0, min(100, conf)),
                    "box_2d": f.get("box_2d"), "urgent": bool(f.get("urgent")), "band": band, "screen_agrees": agrees})
    out.sort(key=lambda x: -x["confidence"])
    return out[:6]


# ---------------------------------------------------------------- the picture: boxes drawn on the film
COLOURS = {"likely": (192, 38, 28), "possible": (217, 140, 30)}  # DESIGN.md status scale (overlay.py)
MAX_SIDE = 900


def _font(px: int):
    for name in ("arialbd.ttf", "DejaVuSans-Bold.ttf", "arial.ttf"):
        try:
            return ImageFont.truetype(name, px)
        except OSError:
            continue
    return ImageFont.load_default()


def render(img: Image.Image, items: list[dict], focus: int | None = None) -> str | None:
    """The film with a numbered box per finding (`focus`: only that one, thicker). -> JPEG data URL, or None when
    no finding has a usable box."""
    base = img.convert("L").convert("RGB")
    s = min(1.0, MAX_SIDE / max(base.size))
    base = base.resize((max(1, round(base.width * s)), max(1, round(base.height * s))), Image.BILINEAR)
    W, H = base.size
    layer = Image.new("RGBA", base.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    lw = max(3, round(min(W, H) / 160))
    font = _font(max(14, round(min(W, H) / 32)))
    drawn = 0
    for i, f in enumerate(items):
        if focus is not None and i != focus:
            continue
        b = _box(f.get("box_2d"), W, H)
        if b is None:
            continue
        rgb = COLOURS.get(f.get("band"), COLOURS["possible"])
        d.rectangle(b, fill=rgb + (38,))
        w = lw + (1 if focus is not None else 0)
        # dashed outline: the box is approximate, not a traced edge
        x0, y0, x1, y1 = b
        dash = max(8, lw * 4)
        for x in range(x0, x1, dash * 2):
            d.line([(x, y0), (min(x + dash, x1), y0)], fill=rgb + (255,), width=w)
            d.line([(x, y1), (min(x + dash, x1), y1)], fill=rgb + (255,), width=w)
        for y in range(y0, y1, dash * 2):
            d.line([(x0, y), (x0, min(y + dash, y1))], fill=rgb + (255,), width=w)
            d.line([(x1, y), (x1, min(y + dash, y1))], fill=rgb + (255,), width=w)
        tag = f"{i + 1}  {f['confidence']}%"
        tb = d.textbbox((0, 0), tag, font=font)
        tw, th = tb[2] - tb[0] + 12, tb[3] - tb[1] + 10
        tx, ty = x0, y0 - th - 2 if y0 - th - 2 >= 0 else y1 + 2
        tx = min(max(0, tx), W - tw)
        ty = min(max(0, ty), H - th)
        d.rounded_rectangle((tx, ty, tx + tw, ty + th), radius=6, fill=rgb + (235,))
        d.text((tx + 6, ty + 4 - tb[1]), tag, font=font, fill=(255, 255, 255, 255))
        drawn += 1
    if not drawn:
        return None
    out = Image.alpha_composite(base.convert("RGBA"), layer).convert("RGB")
    buf = io.BytesIO()
    out.save(buf, format="JPEG", quality=86)
    return "data:image/jpeg;base64," + base64.b64encode(buf.getvalue()).decode()
