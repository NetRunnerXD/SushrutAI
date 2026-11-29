#!/usr/bin/env python3
"""Cuts the Sushrut AI logo out of its flat off-white background (one-time prep for gen_icons.py).

Flood-fills the background from the image edges (pixels within TOL of the sampled corner colour that are connected to
the border), feathers the edge with a soft alpha ramp and removes the background tint from the semi-transparent edge
pixels, so light pixels *inside* the cross stay opaque. Optionally clears a corner watermark. Trims to the mark with a
small margin and writes a square RGBA PNG.

    python3 tools/cutout_logo.py in.png out.png [--clear-corner br] [--tol 42]
"""
import argparse
import numpy as np
from PIL import Image
from scipy import ndimage

ap = argparse.ArgumentParser()
ap.add_argument("src"); ap.add_argument("dst")
ap.add_argument("--tol", type=float, default=42, help="colour distance (sum |dRGB|) still counted as background")
ap.add_argument("--soft", type=float, default=10, help="distance below which background is fully transparent")
ap.add_argument("--seal", type=float, default=0.018, help="radius (fraction of size) that seals gaps into the mark")
ap.add_argument("--clear-corner", choices=["br", "bl", "tr", "tl"], help="wipe a watermark in this corner (outside the mark)")
a = ap.parse_args()

im = np.array(Image.open(a.src).convert("RGBA")).astype(np.float32)
h, w = im.shape[:2]
rgb = im[..., :3]
corners = np.concatenate([rgb[:8, :8].reshape(-1, 3), rgb[:8, -8:].reshape(-1, 3), rgb[-8:, :8].reshape(-1, 3), rgb[-8:, -8:].reshape(-1, 3)])
bg = np.median(corners, axis=0)
d = np.abs(rgb - bg).sum(-1)

if a.clear_corner:
    # The watermark sits in empty background: treat a corner box as background before the flood fill
    s = int(min(h, w) * 0.075)
    ys = slice(h - s, h) if a.clear_corner[0] == "b" else slice(0, s)
    xs = slice(w - s, w) if a.clear_corner[1] == "r" else slice(0, s)
    d[ys, xs] = 0

cand = d < a.tol
# Light areas *inside* the mark (the glass, the S-shaped gap between the leaves) open to the outside through narrow
# mouths. Close the mark's shape with a disc to find those mouths ("bridges"), block the flood there, then give back
# the bits of the closing that only rounded the cross's inner corners (they touch no enclosed light area).
fg = ~cand
rad = max(3, int(min(h, w) * a.seal))
yy, xx = np.ogrid[-rad:rad + 1, -rad:rad + 1]
disc = xx * xx + yy * yy <= rad * rad
closed = ndimage.binary_closing(np.pad(fg, rad), structure=disc)[rad:-rad, rad:-rad]
sealed = closed & cand
def edge_flood(mask):
    lab, _ = ndimage.label(mask)
    ids = set(np.unique(np.concatenate([lab[0], lab[-1], lab[:, 0], lab[:, -1]]))) - {0}
    return np.isin(lab, list(ids))
outside = edge_flood(cand & ~sealed)
slab, ns = ndimage.label(sealed)
sizes = ndimage.sum(np.ones_like(slab), slab, index=np.arange(1, ns + 1))
# A corner fillet is a sliver (at most ~0.43 r^2); a sealed gap or glass area is far bigger and stays
small = [i + 1 for i, sz in enumerate(sizes) if sz < 0.6 * rad * rad]
fillet = np.isin(slab, small)
bgmask = outside | fillet
# Grow by one pixel so the anti-aliased rim is feathered too
ring = ndimage.binary_dilation(bgmask, iterations=2) & ~bgmask
alpha = np.ones((h, w), np.float32)
ramp = np.clip((d - a.soft) / (a.tol * 1.6 - a.soft), 0, 1)
alpha[bgmask] = ramp[bgmask]
alpha[ring] = np.minimum(1, np.clip((d[ring] - a.soft) / (a.tol * 1.6 - a.soft), 0, 1) * 1.0 + 0.0)
alpha[ring] = np.maximum(alpha[ring], 0)  # rim keeps its true coverage
alpha = ndimage.gaussian_filter(alpha, 0.6)
alpha[~(bgmask | ring)] = 1.0  # everything enclosed by the mark stays solid
# Decontaminate: remove the background colour mixed into edge pixels
aa = np.clip(alpha, 1e-3, 1)[..., None]
out_rgb = np.clip((rgb - (1 - aa) * bg) / aa, 0, 255)
out = np.dstack([out_rgb, alpha * 255]).astype(np.uint8)
img = Image.fromarray(out, "RGBA")
bbox = img.getchannel("A").point(lambda v: 255 if v > 8 else 0).getbbox()
img = img.crop(bbox)
side = int(max(img.size) * 1.04)
sq = Image.new("RGBA", (side, side), (0, 0, 0, 0))
sq.paste(img, ((side - img.size[0]) // 2, (side - img.size[1]) // 2))
sq.save(a.dst, optimize=True)
print(f"background {bg.round()} -> transparent; mark {img.size}, saved {side}x{side} to {a.dst}")
