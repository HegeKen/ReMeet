#!/usr/bin/env python3
"""Regenerate the ReMeet launcher icons from docs/ic_launcher_source.png.

The source is a 1536 x 1536 rounded-square icon with a blue gradient and white
artwork.  The previous Android resources stretched that artwork horizontally
and left it ~10dp off-centre inside the adaptive-icon canvas.  This script
rebuilds every density from the template without changing the composition:

* legacy ic_launcher / ic_launcher_round: the whole template, scaled down;
* adaptive background: a full-bleed continuation of the template gradient;
* adaptive foreground: the template artwork, scaled as a whole (not squashed)
  so the template's 1536 square maps to the 72dp visible viewport, centred.
  The artwork's horizontal centroid then sits on the 108dp canvas centre
  (exactly as it does in the template).

Usage (needs Pillow + numpy):
    python3 scripts/generate_android_icons.py
"""

from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "docs" / "ic_launcher_source.png"
RES = ROOT / "androidApp" / "src" / "main" / "res"

DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}
LEGACY_DP = 48
ADAPTIVE_DP = 108
VIEWPORT_DP = 72
RESAMPLE = Image.Resampling.LANCZOS

# Template square (1536px) -> central 72dp of the 108dp adaptive canvas.
VIEWPORT_SCALE = VIEWPORT_DP / 108


def design(x, y, size, degree=3):
    """Polynomial basis for fitting the smooth blue background gradient."""
    cols = []
    for i in range(degree + 1):
        for j in range(degree + 1 - i):
            cols.append((x / size) ** i * (y / size) ** j)
    return np.stack(cols, axis=1)


def fit_background(rgb, alpha_chan):
    """Fit a low-order polynomial to the blue pixels of the template.

    White artwork and its anti-aliased edge are excluded (and eroded away) so
    the fit describes only the gradient that the artwork sits on.
    """
    h, w = rgb.shape[:2]
    valid = (
        (rgb[..., 2] > 200)
        & (rgb[..., 0] < 120)
        & (rgb[..., 1] > 90)
        & (rgb[..., 1] < 225)
        & (alpha_chan == 255)
    )
    # Erode to keep bright anti-aliased edge pixels out of the sample.
    valid = np.asarray(
        Image.fromarray((valid * 255).astype("uint8")).filter(ImageFilter.MinFilter(31))
    ) > 0

    ys, xs = np.where(valid)
    rng = np.random.default_rng(42)
    sel = rng.choice(len(ys), size=min(len(ys), 60000), replace=False)
    xs, ys = xs[sel], ys[sel]
    x = design(xs, ys, w)
    coef, *_ = np.linalg.lstsq(x, rgb[ys, xs].astype(np.float64), rcond=None)

    pred = x @ coef
    err = np.sqrt(((pred - rgb[ys, xs]) ** 2).mean(axis=0))
    print(f"background gradient fit RMSE (R,G,B): {err.round(2).tolist()}")

    return coef


def background_at(coef, size, out_size=None, offset=None, viewport=None):
    """Evaluate the fitted gradient for an adaptive-icon background canvas.

    The template square maps to the central 72dp viewport; the outer 18dp is a
    continuation of the same gradient so the background is full-bleed for any
    launcher mask.  `size` is the template reference (1536), `out_size` the
    resource side in px.
    """
    if out_size is None:
        out_size = size
    if offset is None:
        offset = out_size * (1 - VIEWPORT_SCALE) / 2
    if viewport is None:
        viewport = out_size * VIEWPORT_SCALE
    yy, xx = np.mgrid[0:out_size, 0:out_size]
    # Pixel-centre mapping into the template's pixel-index coordinates.
    sx = (xx + 0.5 - offset) / viewport * size - 0.5
    sy = (yy + 0.5 - offset) / viewport * size - 0.5
    feats = design(sx.ravel(), sy.ravel(), size)
    bg = (feats @ coef).reshape(out_size, out_size, 3)
    return Image.fromarray(np.uint8(np.clip(np.round(bg), 0, 255)))


def make_foreground_alpha(template, rgb, alpha_chan, coef):
    """Soft alpha matte of the white artwork against the fitted gradient.

    The red channel cleanly separates white (>= 250) from the blue background
    (R ~ 55-70), so it doubles as an anti-aliased coverage estimate.  Interior
    detail (fold shading, blue keylines) is therefore preserved as alpha rather
    than being flattened to a hard mask.
    """
    h, w = rgb.shape[:2]
    yy, xx = np.mgrid[0:h, 0:w]
    x = design(xx.ravel(), yy.ravel(), w)
    bg_red = (x @ coef[:, 0]).reshape(h, w)
    del x, xx, yy
    alpha = np.clip((rgb[..., 0].astype(np.float64) - bg_red) / np.clip(250.0 - bg_red, 1, None), 0, 1)
    # Clip to the template's rounded-square silhouette first: the tile's
    # anti-aliased rim can otherwise leak in as a faint white outline.
    alpha *= alpha_chan.astype(np.float64) / 255.0
    # Suppress tiny gradient/noise deviations; keep anti-aliased edges soft.
    alpha = np.clip((alpha - 0.03) / 0.97, 0, 1)
    # Keep only anti-aliased edges next to real artwork; this drops isolated
    # gradient-noise specks without hardening the silhouette.
    support = np.asarray(
        Image.fromarray((alpha > 0.5).astype("uint8") * 255).filter(ImageFilter.MaxFilter(5))
    ) > 0
    alpha[~support] = 0
    return Image.fromarray(np.uint8(np.round(alpha * 255)))


def main():
    template = Image.open(SOURCE).convert("RGBA")
    if template.size != (1536, 1536):
        raise SystemExit(f"unexpected template size: {template.size}")
    rgb = np.asarray(template)[..., :3]
    alpha_chan = np.asarray(template)[..., 3]

    coef = fit_background(rgb, alpha_chan)
    fg_alpha = make_foreground_alpha(template, rgb, alpha_chan, coef)

    for bucket, scale in DENSITIES.items():
        out_dir = RES / f"mipmap-{bucket}"
        out_dir.mkdir(parents=True, exist_ok=True)

        # Legacy launcher + round fallback (whole template, including its corners).
        legacy = template.resize((round(LEGACY_DP * scale),) * 2, RESAMPLE)
        legacy.save(out_dir / "ic_launcher.png", optimize=True)
        legacy.save(out_dir / "ic_launcher_round.png", optimize=True)

        # Adaptive layers: 108dp canvas.
        canvas = round(ADAPTIVE_DP * scale)
        viewport = round(VIEWPORT_DP * scale)
        offset = (canvas - viewport) // 2

        bg = background_at(coef, template.width, canvas, offset, viewport)
        bg.save(out_dir / "ic_launcher_background.png", optimize=True)

        alpha_small = fg_alpha.resize((viewport, viewport), RESAMPLE)
        fg = Image.new("RGBA", (canvas, canvas), (255, 255, 255, 0))
        fg.paste(Image.merge("RGBA", [Image.new("L", alpha_small.size, 255)] * 3 + [alpha_small]), (offset, offset))
        fg.save(out_dir / "ic_launcher_foreground.png", optimize=True)

        print(f"mipmap-{bucket}: legacy {legacy.width}px, adaptive {canvas}px")


if __name__ == "__main__":
    main()
