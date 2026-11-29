# Brand assets: one source, every icon

`sushrut-mark.png` is the **only** icon source: Sounak's original logo (cross, leaves, network nodes), cut out of
its off-white background with the corner watermark removed. Everything else is generated from it.

## Swap in a new logo (one command)

```bash
cd apps/android
python3 tools/gen_icons.py /path/to/new-logo.png      # PNG, ideally >= 1024 px, square-ish
```

* A PNG **with transparency** is used as-is. A PNG on a **flat background** is cut out first
  (`tools/cutout_logo.py`: edge flood fill with tolerance + feathered alpha; light areas inside the mark stay;
  `--clear-corner br` wipes a watermark in the bottom-right corner, `--clear-corner none` to skip).
* The image is saved as `brand/sushrut-mark.png`, then all outputs are regenerated. Rebuild the app afterwards.
* `python3 tools/gen_icons.py` with no argument just regenerates from the committed source.
* Needs Python 3 with Pillow, NumPy and SciPy.

## What it writes (app/src/main/res)

| Output | Use |
| --- | --- |
| `mipmap-*/ic_launcher_foreground.png` | adaptive icon foreground: 108 dp canvas, mark fitted to the 66 dp safe circle |
| `mipmap-*/ic_launcher_monochrome.png` | Android 13 themed icon (silhouette from the alpha; leaves and light gaps cut out) |
| `mipmap-*/ic_launcher.png`, `ic_launcher_round.png` | legacy 48 dp square/round icons |
| `drawable-*/splash_mark.png` (+ `drawable/splash_icon.xml`) | Android 12+ SplashScreen icon (240 dp canvas, mark inside the visible 160 dp circle) |
| `drawable-*/brand_mark.png` | in-app header / onboarding mark (sharpened at small sizes) |
| `drawable-*/ic_stat_sushrut.png` | notification small icon |
| `brand/play-icon-512.png` | Play Store icon |

The adaptive background is `drawable/ic_launcher_background.xml` (Original Logo surface #F7F9F8 with a faint
aqua wash); edit `BG_TOP`, `BG_BOTTOM`, `WASH` in `gen_icons.py` to change the legacy/Play background to match.
