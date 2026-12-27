"""Generate Nexus VR Desktop MSI icon, WiX UI bitmaps, and RTF license."""

from __future__ import annotations

import argparse
from pathlib import Path
from PIL import Image, ImageDraw


def _find_logo_bbox(img: Image.Image, threshold: int = 18) -> tuple[int, int, int, int]:
    """Return bounding box around non-black foreground pixels with small padding."""
    gray = img.convert("L")
    bw = gray.point(lambda p: 255 if p > threshold else 0)
    bbox = bw.getbbox()
    if bbox is None:
        return (0, 0, img.width, img.height)
    x0, y0, x1, y1 = bbox
    pad_x = max(12, int((x1 - x0) * 0.04))
    pad_y = max(12, int((y1 - y0) * 0.04))
    return (
        max(0, x0 - pad_x),
        max(0, y0 - pad_y),
        min(img.width, x1 + pad_x),
        min(img.height, y1 + pad_y),
    )


def _crop_square_logo(logo_path: Path, size: int = 512) -> Image.Image:
    """Create a square dark-themed emblem tile from the Nexus VR logo."""
    src = Image.open(logo_path).convert("RGBA")
    # Focus on the top ~72% (the bright 'NVR' + swoop) before fading reflection so small icon sizes stay crisp
    upper = src.crop((0, 0, src.width, int(src.height * 0.78)))
    bbox = _find_logo_bbox(upper, threshold=24)
    cropped = upper.crop(bbox)

    tile = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    margin = int(size * 0.08)
    max_w = size - 2 * margin
    max_h = size - 2 * margin
    ratio = min(max_w / cropped.width, max_h / cropped.height)
    new_w = max(1, int(round(cropped.width * ratio)))
    new_h = max(1, int(round(cropped.height * ratio)))
    resized = cropped.resize((new_w, new_h), Image.Resampling.LANCZOS)

    # Fade near-black JPEG background pixels smoothly into transparent overlay
    px = resized.load()
    for y in range(new_h):
        for x in range(new_w):
            r, g, b, _ = px[x, y]
            lum = max(r, g, b)
            alpha = 255 if lum >= 26 else int(max(0.0, (lum - 6) / 20.0) * 255)
            px[x, y] = (r, g, b, alpha)

    # Crisp dark rounded icon badge with transparent outer corners
    draw = ImageDraw.Draw(tile)
    radius = int(size * 0.20)
    pad = max(2, size // 64)
    draw.rounded_rectangle(
        (pad, pad, size - 1 - pad, size - 1 - pad),
        radius=radius,
        fill=(3, 5, 10, 255),
        outline=(56, 189, 248, 220),
        width=max(2, size // 42),
    )

    paste_x = (size - new_w) // 2
    paste_y = (size - new_h) // 2
    tile.alpha_composite(resized, (paste_x, paste_y))
    return tile


def _build_wix_banner(logo_path: Path, out_bmp: Path) -> None:
    """Create 493x58 24-bit BMP banner: crisp white text zone on left, dark NVR badge on right."""
    w, h = 493, 58
    canvas = Image.new("RGB", (w, h), (255, 255, 255))
    draw = ImageDraw.Draw(canvas)

    # Dark branded strip on the right (~126 px) leaving left 367 px clean white for WiX black title text
    split_x = 367
    draw.rectangle((split_x, 0, w, h), fill=(7, 11, 19))
    draw.line((0, h - 2, w, h - 2), fill=(14, 165, 233), width=2)
    draw.line((split_x, 0, split_x, h - 2), fill=(30, 41, 59), width=1)

    badge_rgba = _crop_square_logo(logo_path, size=128).resize((44, 44), Image.Resampling.LANCZOS)
    canvas_rgba = canvas.convert("RGBA")
    canvas_rgba.alpha_composite(
        badge_rgba,
        (split_x + (w - split_x - 44) // 2, (h - 2 - 44) // 2),
    )
    canvas_rgba.convert("RGB").save(out_bmp, format="BMP")


def _build_wix_dialog(logo_path: Path, out_bmp: Path) -> None:
    """Create 493x312 24-bit BMP dialog: dark left hero sidebar (164px), clean white right text area."""
    w, h = 493, 312
    canvas = Image.new("RGB", (w, h), (255, 255, 255))
    draw = ImageDraw.Draw(canvas)

    panel_w = 164
    draw.rectangle((0, 0, panel_w, h), fill=(7, 11, 19))
    # Vertical cyan accent seam
    draw.line((panel_w - 2, 0, panel_w - 2, h), fill=(14, 165, 233), width=2)

    src = Image.open(logo_path).convert("RGB")
    bbox = _find_logo_bbox(src, threshold=14)
    cropped = src.crop(bbox)
    target_w = panel_w - 24
    ratio = target_w / cropped.width
    target_h = int(round(cropped.height * ratio))
    emblem = cropped.resize((target_w, target_h), Image.Resampling.LANCZOS)
    canvas.paste(emblem, ((panel_w - 2 - target_w) // 2, (h - target_h) // 2 - 12))

    # Subtle accent stripes at bottom of dark panel
    draw.rectangle((16, h - 28, panel_w - 18, h - 26), fill=(43, 141, 255))
    canvas.save(out_bmp, format="BMP")


def _escape_rtf_text(text: str) -> str:
    """Escape RTF control characters and non-ASCII code points safely."""
    out: list[str] = []
    for ch in text:
        if ch in ("\\", "{", "}"):
            out.append("\\" + ch)
        elif ord(ch) < 128:
            out.append(ch)
        else:
            code = ord(ch)
            if code > 32767:
                code -= 65536
            out.append(f"\\u{code}?")
    return "".join(out)


def _build_license_rtf(license_txt_path: Path, out_rtf: Path) -> None:
    """Convert plain-text MIT LICENSE into clean RTF for WiX UI LicenseAgreementDlg."""
    lines = license_txt_path.read_text(encoding="utf-8").splitlines()
    escaped_lines = [_escape_rtf_text(line) + r"\par" for line in lines]

    rtf = (
        r"{\rtf1\ansi\ansicpg1252\deff0\nouicompat"
        r"{\fonttbl{\f0\fnil\fcharset0 Segoe UI;}}"
        r"\viewkind4\uc1\pard\sa120\sl252\slmult1\f0\fs18 "
        + "\n".join(escaped_lines)
        + "\n}"
    )
    out_rtf.write_text(rtf, encoding="ascii")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--logo", required=True, type=Path)
    parser.add_argument("--license", required=True, type=Path)
    parser.add_argument("--out-dir", required=True, type=Path)
    parser.add_argument("--save-preview", action="store_true")
    args = parser.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)

    icon_tile = _crop_square_logo(args.logo, size=512)
    icon_sizes = [(256, 256), (128, 128), (64, 64), (48, 48), (32, 32), (24, 24), (16, 16)]
    icon_tile.save(args.out_dir / "NexusVR.ico", format="ICO", sizes=icon_sizes)
    if args.save_preview:
        icon_tile.save(args.out_dir / "NexusVR_preview.png", format="PNG")

    _build_wix_banner(args.logo, args.out_dir / "WixUIBanner.bmp")
    _build_wix_dialog(args.logo, args.out_dir / "WixUIDialog.bmp")
    _build_license_rtf(args.license, args.out_dir / "License.rtf")


if __name__ == "__main__":
    main()
