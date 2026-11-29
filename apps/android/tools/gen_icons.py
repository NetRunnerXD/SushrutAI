#!/usr/bin/env python3
"""Every Sushrut AI icon from ONE source image.

    python3 tools/gen_icons.py                       # regenerate from brand/sushrut-mark.png (the committed source)
    python3 tools/gen_icons.py ~/Downloads/logo.png  # swap in a new logo: becomes brand/sushrut-mark.png, then all icons

An input without transparency (a logo on a flat background) is cut out first with tools/cutout_logo.py (background
flood-filled to transparent, watermark corner cleared with --clear-corner br). Writes, under app/src/main/res:
  mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher_foreground.png  adaptive foreground: 108 dp canvas, mark inside the 66 dp safe circle
  mipmap-*/ic_launcher_monochrome.png                     themed-icon silhouette from the alpha (leaves and light gaps cut out)
  mipmap-*/ic_launcher.png, ic_launcher_round.png         legacy square/round icons (48 dp) on the P1 background
  drawable-*/splash_mark.png                              Android 12 splash icon (inside the 192 dp splash circle)
  drawable-*/brand_mark.png                               in-app header mark (sharpened for small sizes)
and brand/play-icon-512.png (Play Store), brand/icon-preview-*.png. The adaptive background is
drawable/ic_launcher_background.xml (P1 surface #F7F9F8 with a faint aqua wash).
"""
import argparse, os, shutil, subprocess, sys, tempfile
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app/src/main/res")
SOURCE = os.path.join(ROOT, "brand/sushrut-mark.png")
DENS = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
BG_TOP, BG_BOTTOM, WASH = (255, 255, 255), (238, 245, 244), (92, 184, 186)   # P1 surface, sunk, aqua orb light

ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
ap.add_argument("src", nargs="?", default=SOURCE)
ap.add_argument("--clear-corner", default="br", help="watermark corner to wipe when cutting out (br/bl/tr/tl, 'none')")
ap.add_argument("--safe", type=float, default=1.04, help="fraction of the 66 dp safe circle the mark may reach")
a = ap.parse_args()


def has_alpha(im):
    return im.mode in ("RGBA", "LA") and np.array(im.getchannel("A")).min() < 250


src = Image.open(a.src)
if not has_alpha(src.convert("RGBA")):
    tmp = os.path.join(tempfile.mkdtemp(), "cut.png")
    cmd = [sys.executable, os.path.join(ROOT, "tools/cutout_logo.py"), a.src, tmp]
    if a.clear_corner != "none": cmd += ["--clear-corner", a.clear_corner]
    subprocess.run(cmd, check=True)
    src = Image.open(tmp)
mark = src.convert("RGBA")
if os.path.abspath(a.src) != SOURCE:
    os.makedirs(os.path.dirname(SOURCE), exist_ok=True); mark.save(SOURCE, optimize=True)
    print("source saved:", os.path.relpath(SOURCE, ROOT))
bbox = mark.getchannel("A").point(lambda v: 255 if v > 12 else 0).getbbox()
mark = mark.crop(bbox)
al = np.array(mark.getchannel("A")).astype(np.float32) / 255
h, w = al.shape
ys, xs = np.nonzero(al > 0.05)
# Farthest opaque pixel from the centre (in source px): fits the mark to a circle, not its box (a cross's corners are empty)
reach = np.sqrt(((xs - w / 2) ** 2 + (ys - h / 2) ** 2).max())


def fit(size_px, circle_px, sharpen=False):
    """The mark scaled so its farthest pixel sits on a circle of diameter circle_px, centred on a size_px canvas."""
    s = (circle_px / 2) / reach
    m = mark.resize((max(1, round(w * s)), max(1, round(h * s))), Image.LANCZOS)
    if sharpen: m = m.filter(ImageFilter.UnsharpMask(radius=0.8, percent=70, threshold=1))
    c = Image.new("RGBA", (size_px, size_px), (0, 0, 0, 0))
    c.alpha_composite(m, ((size_px - m.size[0]) // 2, (size_px - m.size[1]) // 2))
    return c


def background(size_px):
    y = np.linspace(0, 1, size_px)[:, None, None]
    g = np.array(BG_TOP) * (1 - y) + np.array(BG_BOTTOM) * y
    g = np.broadcast_to(g, (size_px, size_px, 3)).copy()
    yy, xx = np.mgrid[0:size_px, 0:size_px] / size_px
    wash = np.clip(1 - np.hypot(xx - 0.5, yy - 0.42) / 0.55, 0, 1)[..., None] ** 2 * 0.10
    g = g * (1 - wash) + np.array(WASH) * wash
    return Image.fromarray(g.astype(np.uint8), "RGB").convert("RGBA")


def monochrome(size_px, circle_px):
    """Flat silhouette from the alpha with the leaves and the light glass/gap areas cut out, so it reads as cross + leaves."""
    m = fit(size_px, circle_px)
    arr = np.array(m).astype(np.float32)
    r, g, b, A = [arr[..., i] for i in range(4)]
    leaf = (g > r * 1.12) & (g > b * 1.08) & (g > 90)
    light = (r + g + b) / 3 > 240
    hole = Image.fromarray(((leaf | light) * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(size_px / 400))
    keep = A * (1 - np.array(hole).astype(np.float32) / 255)
    out = np.zeros_like(arr); out[..., :3] = 255; out[..., 3] = keep
    return Image.fromarray(out.astype(np.uint8), "RGBA")


def save(img, *parts):
    p = os.path.join(*parts); os.makedirs(os.path.dirname(p), exist_ok=True); img.save(p, optimize=True); return p


for d, k in DENS.items():
    mip = os.path.join(RES, f"mipmap-{d}")
    fg_px = round(108 * k); safe = 66 * k * a.safe
    save(fit(fg_px, safe), mip, "ic_launcher_foreground.png")
    save(monochrome(fg_px, safe * 0.96), mip, "ic_launcher_monochrome.png")
    # Legacy 48 dp icons: the adaptive look pre-composited (square with rounded corners, and round)
    L = round(48 * k); big = L * 4
    full = background(big); full.alpha_composite(fit(big, big * 0.80 * a.safe))
    sq_mask = Image.new("L", (big, big), 0); ImageDraw.Draw(sq_mask).rounded_rectangle([big * .04, big * .04, big * .96, big * .96], big * .2, fill=255)
    rd_mask = Image.new("L", (big, big), 0); ImageDraw.Draw(rd_mask).ellipse([big * .04, big * .04, big * .96, big * .96], fill=255)
    for name, mask in (("ic_launcher.png", sq_mask), ("ic_launcher_round.png", rd_mask)):
        o = Image.new("RGBA", (big, big), (0, 0, 0, 0)); o.paste(full, (0, 0), mask)
        o = o.resize((L, L), Image.LANCZOS)
        if L <= 96: o = o.filter(ImageFilter.UnsharpMask(radius=0.6, percent=55, threshold=1))
        save(o, mip, name)
    draw = os.path.join(RES, f"drawable-{d}")
    # Splash: the icon canvas is 240 dp (no background), only the centre 160 dp circle is shown
    save(fit(round(240 * k), 150 * k), draw, "splash_mark.png")
    # Notification small icon: the white silhouette at 24 dp
    save(monochrome(round(24 * k), 24 * k * 1.02), draw, "ic_stat_sushrut.png")
    # Header mark: 48 dp, sharpened where it is small
    save(fit(round(48 * k), 48 * k, sharpen=k <= 2), draw, "brand_mark.png")

play = background(512); play.alpha_composite(fit(512, 512 * 0.78)); save(play.convert("RGB"), ROOT, "brand", "play-icon-512.png")
# Remove the old vector foreground/monochrome so the PNG layers are used
for old in ("drawable/ic_launcher_foreground.xml", "drawable/ic_launcher_monochrome.xml"):
    p = os.path.join(RES, old)
    if os.path.exists(p): os.remove(p); print("removed", old)
print("icons written from", os.path.relpath(a.src, ROOT) if a.src.startswith(ROOT) else a.src)
