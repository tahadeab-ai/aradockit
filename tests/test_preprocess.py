"""Offline unit tests for pure-Pillow receipt preprocessing."""

from __future__ import annotations

import io
from pathlib import Path

from PIL import Image, ImageDraw

from aradockit import extract
from aradockit.preprocess import preprocess_image


def _image_size(data: bytes) -> tuple[int, int]:
    with Image.open(io.BytesIO(data)) as img:
        return img.size


def test_exif_orientation_transpose() -> None:
    img = Image.new("RGB", (200, 100), color=(255, 255, 255))
    exif = Image.Exif()
    exif[274] = 6  # Rotate 90 CW (so transposed size becomes 100x200)
    buf = io.BytesIO()
    img.save(buf, format="JPEG", exif=exif.tobytes())

    out = preprocess_image(buf.getvalue(), trim_margins=False, enhance_contrast=False)
    assert _image_size(out) == (100, 200)


def test_tall_thermal_receipt_downscales_preserving_aspect_ratio() -> None:
    img = Image.new("RGB", (800, 3200), color=(255, 255, 255))
    draw = ImageDraw.Draw(img)
    draw.rectangle((40, 40, 760, 3160), outline=(20, 20, 20), width=6)

    out = preprocess_image(img, max_side=1536, trim_margins=False)
    w, h = _image_size(out)
    assert h == 1536
    assert abs((w / h) - (800 / 3200)) < 0.01


def test_small_image_is_never_upscaled() -> None:
    img = Image.new("RGB", (320, 240), color=(240, 240, 240))
    out = preprocess_image(img, max_side=1536, trim_margins=False)
    assert _image_size(out) == (320, 240)


def test_extract_with_preprocess_enabled_and_disabled(tmp_path: Path) -> None:
    img_path = tmp_path / "receipt.png"
    img = Image.new("RGB", (400, 600), color=(255, 255, 255))
    img.save(img_path, format="PNG")

    res_on = extract(img_path, backend="mock", preprocess=True)
    res_off = extract(img_path, backend="mock", preprocess=False)
    assert res_on.schema_valid is True
    assert res_off.schema_valid is True
    assert res_on.abstain is False
